package com.example.tallerintegrador.service.repaso;

import com.example.tallerintegrador.agents.EvaluationOrchestratorAgent;
import com.example.tallerintegrador.entidades.postgres.PreguntaBanco;
import com.example.tallerintegrador.repository.PreguntaBancoRepository;
import com.example.tallerintegrador.repository.UserRepository;
import com.example.tallerintegrador.service.ia.PerfilAudiencia;
import com.example.tallerintegrador.service.rag.AlcanceMaterialesService;
import com.example.tallerintegrador.service.spike.ControlDeCalidadReactivos;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.*;
import java.util.function.IntFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * En la corrida C8 el banco de 2.° de secundaria quedó con 23 de 30: el verificador descartaba
 * preguntas y nadie las reponía. Cada celda ahora pide de nuevo las que faltan, hasta tres rondas.
 */
class BancoReposicionTest {

    private PreguntaBancoRepository banco;
    private EvaluationOrchestratorAgent orquestador;
    private BancoCharlaService servicio;
    private final List<PreguntaBanco> guardadas = new ArrayList<>();
    private final MaterialDelCurso.Origen origen = new MaterialDelCurso.Origen(53L, "mongo53", 33L, "Ciencia y Tecnología", 28L, 1L);

    @BeforeEach
    void preparar() {
        banco = mock(PreguntaBancoRepository.class);
        orquestador = mock(EvaluationOrchestratorAgent.class);
        MapaConceptualService mapas = mock(MapaConceptualService.class);
        AlcanceMaterialesService alcance = mock(AlcanceMaterialesService.class);
        MaterialDelCurso delCurso = mock(MaterialDelCurso.class);
        when(mapas.nodosDeSemana(anyLong(), anySet())).thenReturn(List.of());
        when(alcance.ampliarASemana(anyString())).thenReturn("mongo53");
        when(delCurso.audienciaDe(any(), any())).thenReturn(PerfilAudiencia.desdeNombreGrado("2do Año de Secundaria"));
        when(banco.findBySemanaIdAndGradoId(anyLong(), anyLong())).thenReturn(List.of());
        when(banco.save(any())).thenAnswer(i -> { guardadas.add(i.getArgument(0)); return i.getArgument(0); });
        servicio = new BancoCharlaService(banco, orquestador, mapas, alcance, delCurso, mock(TrabajoDeFondo.class),
                mock(UserRepository.class), mock(PlatformTransactionManager.class));
        ReflectionTestUtils.setField(servicio, "porCelda", 6);
    }

    private static Map<String, Object> pregunta(int i) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("enunciado", "¿Pregunta " + i + "?");
        p.put("opciones_o_respuesta", List.of("A) uno", "B) dos", "C) tres", "D) cuatro"));
        p.put("respuesta_correcta", "B) dos");
        p.put("concepto", "Concepto " + i);
        // Lo que entrega el control de calidad cuando el verificador sí revisó la pregunta.
        p.put(ControlDeCalidadReactivos.VERIFICADO, true);
        return p;
    }

    /** El generador devuelve lo que diga la función según cuántas se le pidieron. */
    private void generadorDevuelve(IntFunction<List<Map<String, Object>>> segunPedidas) {
        when(orquestador.generarParaAudiencia(anyString(), anyString(), anyString(), anyString(), anyInt(), any(), anyLong()))
                .thenAnswer(i -> Map.of("preguntas_json", Map.of("preguntas", segunPedidas.apply(i.getArgument(4)))));
    }

    private static List<Map<String, Object>> varias(int n) {
        List<Map<String, Object>> l = new ArrayList<>();
        for (int i = 0; i < n; i++) l.add(pregunta(i));
        return l;
    }

    @Test
    @DisplayName("Si el verificador deja menos de las pedidas, la celda se repone en otra ronda hasta llegar a seis")
    void reponeHastaCompletar() {
        // Siempre quedan cuatro menos de las pedidas (mínimo una). Se piden 9 para 6 → quedan 5;
        // falta 1, se piden 2 → queda 1. Antes de pedir de más (C22) eran tres rondas.
        generadorDevuelve(pedidas -> varias(Math.max(1, pedidas - 4)));

        servicio.completar(origen, 1L);

        int celdas = BancoCharlaService.celdas(false).size();
        assertThat(guardadas).hasSize(6 * celdas);
        verify(orquestador, times(2 * celdas)).generarParaAudiencia(anyString(), anyString(), anyString(), anyString(), anyInt(), any(), anyLong());
    }

    @Test
    @DisplayName("Nunca guarda más de las que faltan y no pide otra ronda si la celda ya está llena")
    void noGuardaDeMas() {
        generadorDevuelve(pedidas -> varias(pedidas + 3));

        servicio.completar(origen, 1L);

        int celdas = BancoCharlaService.celdas(false).size();
        assertThat(guardadas).hasSize(6 * celdas);
        verify(orquestador, times(celdas)).generarParaAudiencia(anyString(), anyString(), anyString(), anyString(), anyInt(), any(), anyLong());
    }

    @Test
    @DisplayName("Lo que el verificador rechazó (lote entero conservado) no entra al banco y se repone")
    void noGuardaLoRechazado() {
        int[] llamada = {0};
        generadorDevuelve(pedidas -> {
            List<Map<String, Object>> l = varias(pedidas);
            if (llamada[0]++ == 0) l.forEach(p -> p.put(ControlDeCalidadReactivos.RECHAZADA_POR_VERIFICADOR, true));
            return l;
        });

        servicio.completar(origen, 1L);

        assertThat(guardadas).hasSize(6 * BancoCharlaService.celdas(false).size());
        assertThat(guardadas).noneMatch(b -> b.getPreguntaJson().contains(ControlDeCalidadReactivos.RECHAZADA_POR_VERIFICADOR));
    }

    @Test
    @DisplayName("Si una celda no logra completarse en las rondas previstas, se detiene: el gasto tiene techo")
    void rondasConTecho() {
        generadorDevuelve(pedidas -> List.of());

        servicio.completar(origen, 1L);

        assertThat(guardadas).isEmpty();
        verify(orquestador, times(BancoCharlaService.RONDAS_POR_CELDA * BancoCharlaService.celdas(false).size()))
                .generarParaAudiencia(anyString(), anyString(), anyString(), anyString(), anyInt(), any(), anyLong());
    }

    @Test
    @DisplayName("Si al rehacer el banco no sale ninguna pregunta nueva, vuelven las anteriores con su aprobación")
    void rehacerSinGeminiNoVaciaElBanco() {
        PreguntaBanco vieja = new PreguntaBanco();
        vieja.setId(7L);
        vieja.setSemanaId(33L);
        vieja.setGradoId(1L);
        vieja.setTipo("OPCION_MULTIPLE");
        vieja.setBloom("Comprender");
        vieja.setPreguntaJson("{\"enunciado\":\"¿Vieja?\"}");
        vieja.setEstado("APROBADA");
        when(banco.findBySemanaIdAndGradoId(33L, 1L)).thenReturn(List.of(vieja));
        generadorDevuelve(pedidas -> List.of());

        servicio.rehacerGrado(origen, 1L);

        verify(banco).delete(vieja);
        assertThat(guardadas).singleElement().satisfies(b -> {
            assertThat(b.getId()).isNull();
            assertThat(b.getEstado()).isEqualTo("APROBADA");
            assertThat(b.getPreguntaJson()).contains("¿Vieja?");
        });
    }

    @Test
    @DisplayName("Si al rehacer sí salen preguntas nuevas, las anteriores no vuelven")
    void rehacerConPreguntasNuevas() {
        PreguntaBanco vieja = new PreguntaBanco();
        vieja.setSemanaId(33L);
        vieja.setGradoId(1L);
        vieja.setTipo("OPCION_MULTIPLE");
        vieja.setBloom("Comprender");
        vieja.setPreguntaJson("{\"enunciado\":\"¿Vieja?\"}");
        when(banco.findBySemanaIdAndGradoId(33L, 1L)).thenReturn(List.of(vieja));
        generadorDevuelve(pedidas -> varias(pedidas));

        servicio.rehacerGrado(origen, 1L);

        assertThat(guardadas).isNotEmpty().noneMatch(b -> b.getPreguntaJson().contains("¿Vieja?"));
    }

    @Test
    @DisplayName("C22: se pide la mitad más de las que faltan, con techo de 9")
    void pideDeMas() {
        assertThat(BancoCharlaService.pedidas(0)).isZero();
        assertThat(BancoCharlaService.pedidas(1)).isEqualTo(2);
        assertThat(BancoCharlaService.pedidas(2)).isEqualTo(3);
        assertThat(BancoCharlaService.pedidas(6)).isEqualTo(9);
        assertThat(BancoCharlaService.pedidas(10)).isEqualTo(9);
    }

    private static PreguntaBanco guardada(long id, String tipo, String bloom, String enunciado) {
        PreguntaBanco b = new PreguntaBanco();
        b.setId(id);
        b.setSemanaId(37L);
        b.setTipo(tipo);
        b.setBloom(bloom);
        b.setEntregas(2);
        b.setPreguntaJson("{\"enunciado\":\"" + enunciado + "\",\"opciones_o_respuesta\":[\"A) uno\",\"B) dos\"],"
                + "\"respuesta_correcta\":\"B) dos\",\"justificacion_pregunta\":\"Porque si\",\"texto_base\":\"Fragmento\",\"concepto\":\"Tema\"}");
        return b;
    }

    @Test
    @DisplayName("El docente ve el banco de la charla ordenado por tipo y nivel, sin los tipos apagados")
    void bancoParaElDocente() {
        com.example.tallerintegrador.service.util.TiposDePregunta.fijarDeteccionErrores(false);
        when(banco.findBySemanaId(37L)).thenReturn(List.of(
                guardada(1, "VERDADERO_FALSO", "Comprender", "vf"),
                guardada(2, "DETECCION_ERRORES", "Analizar", "de"),
                guardada(3, "OPCION_MULTIPLE", "Aplicar", "om aplicar"),
                guardada(4, "OPCION_MULTIPLE", "Comprender", "om comprender")));

        List<Map<String, Object>> lista = servicio.paraDocente(37L);

        assertThat(lista).extracting(m -> m.get("enunciado")).containsExactly("om comprender", "om aplicar", "vf");
        Map<String, Object> primera = lista.get(0);
        assertThat(primera.get("respuesta")).isEqualTo("B) dos");
        assertThat(primera.get("textoBase")).isEqualTo("Fragmento");
        assertThat(primera.get("justificacion")).isEqualTo("Porque si");
        assertThat(primera.get("opciones")).isEqualTo(List.of("A) uno", "B) dos"));
        assertThat(primera.get("entregas")).isEqualTo(2);
    }
}
