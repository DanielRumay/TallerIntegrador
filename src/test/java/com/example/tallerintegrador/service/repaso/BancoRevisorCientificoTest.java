package com.example.tallerintegrador.service.repaso;

import com.example.tallerintegrador.agents.preguntas.RevisorCientifico;
import com.example.tallerintegrador.service.analitica.PlanDeCharla;
import dev.langchain4j.service.Result;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.*;

/** C15 a C19: el resolvedor dejó pasar dos alternativas correctas y claves con física falsa. */
class BancoRevisorCientificoTest {

    private static Map<String, Object> om(String enunciado, String clave, String... opciones) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("tipo_pregunta", PlanDeCharla.OM);
        p.put("enunciado", enunciado);
        p.put("opciones_o_respuesta", List.of(opciones));
        p.put("respuesta_correcta", clave);
        return p;
    }

    @Test
    @DisplayName("Aprueba solo si la única correcta es la clave y no hay nada que corregir")
    void apruebaSoloLaClaveUnica() {
        assertThat(new RevisorCientifico.Revision(List.of(2), true, "").aprueba(2)).isTrue();
        assertThat(new RevisorCientifico.Revision(List.of(2), true, null).aprueba(2)).isTrue();
        assertThat(new RevisorCientifico.Revision(List.of(1, 2), false, "dos correctas").aprueba(2)).isFalse();
        assertThat(new RevisorCientifico.Revision(List.of(), false, "ninguna").aprueba(2)).isFalse();
        assertThat(new RevisorCientifico.Revision(List.of(1), true, "").aprueba(2)).isFalse();
        // C19 1529: marcó la clave como correcta pero anotó que la física de la pregunta es falsa.
        assertThat(new RevisorCientifico.Revision(List.of(1), true, "la cera no frena la conducción a lo largo del metal").aprueba(1)).isFalse();
    }

    @Test
    @DisplayName("El revisor ve texto base, enunciado y alternativas numeradas, nunca la clave")
    void elRevisorNoVeLaClave() {
        Map<String, Object> p = om("¿Qué varilla conduce mejor?", "B) Aluminio", "A) Madera", "B) Aluminio");
        p.put("texto_base", "Sebastián usa varillas de madera y aluminio.");

        String texto = BancoCharlaService.comoParaProfesor(p);

        assertThat(texto).contains("TEXTO BASE: Sebastián", "ENUNCIADO: ¿Qué varilla", "1. Madera", "2. Aluminio");
        assertThat(texto).doesNotContain("B)", "respuesta", "clave");
    }

    @Test
    @DisplayName("Se descartan las que el revisor no aprueba o no responde; las de otro tipo pasan sin revisar")
    void descartaLoQueNoAprueba() {
        RevisorCientifico revisor = mock(RevisorCientifico.class);
        when(revisor.revisar(contains("buena"))).thenReturn(resultado(new RevisorCientifico.Revision(List.of(1), true, "")));
        when(revisor.revisar(contains("dos correctas"))).thenReturn(resultado(new RevisorCientifico.Revision(List.of(1, 2), false, "la 2 también")));
        when(revisor.revisar(contains("muda"))).thenThrow(new RuntimeException("503"));
        BancoCharlaService servicio = new BancoCharlaService(null, null, null, null, null, null, null, null);
        ReflectionTestUtils.setField(servicio, "revisorCientifico", revisor);

        Map<String, Object> buena = om("Pregunta buena", "A) Sí", "A) Sí", "B) No");
        Map<String, Object> doble = om("Pregunta con dos correctas", "A) Sí", "A) Sí", "B) También");
        Map<String, Object> muda = om("Pregunta muda", "A) Sí", "A) Sí", "B) No");
        Map<String, Object> vf = new LinkedHashMap<>(Map.of("tipo_pregunta", PlanDeCharla.VF, "enunciado", "El metal conduce.",
                "opciones_o_respuesta", List.of("Verdadero", "Falso"), "respuesta_correcta", "Verdadero"));

        assertThat(servicio.revisadasPorProfesor(List.of(buena, doble, muda, vf))).containsExactly(buena, vf);
        verify(revisor, never()).revisar(contains("El metal conduce"));
        verify(revisor, times(2)).revisar(contains("muda")); // un reintento
        verifyNoMoreInteractions(ignoreStubs(revisor));
    }

    @Test
    @DisplayName("C23: la segunda opinión salva la pregunta solo si refuta la objeción; si la confirma, se descarta")
    void segundaOpinion() {
        RevisorCientifico revisor = mock(RevisorCientifico.class);
        // Primera revisión: rechaza las dos. Segunda (lleva la objeción): refuta la de la canica, confirma la otra.
        when(revisor.revisar(contains("canica"))).thenAnswer(i -> ((String) i.getArgument(0)).contains("OBSERVACIÓN")
                ? resultado(new RevisorCientifico.Revision(List.of(1), true, ""))
                : resultado(new RevisorCientifico.Revision(List.of(), false, "la caída de la canica no es lo que se mide")));
        when(revisor.revisar(contains("registros"))).thenReturn(resultado(new RevisorCientifico.Revision(List.of(), false, "la tabla tiene 7")));
        BancoCharlaService servicio = new BancoCharlaService(null, null, null, null, null, null, null, null);
        ReflectionTestUtils.setField(servicio, "revisorCientifico", revisor);

        Map<String, Object> canica = om("¿Qué indica la caída de la canica?", "A) El calor llegó al extremo", "A) El calor llegó al extremo", "B) Nada");
        Map<String, Object> registros = om("¿Cuántos registros hay?", "B) 6", "A) 5", "B) 6");

        assertThat(servicio.revisadasPorProfesor(List.of(canica, registros))).containsExactly(canica);
        verify(revisor, times(2)).revisar(contains("canica"));
        verify(revisor, times(2)).revisar(contains("registros"));
    }

    @Test
    @DisplayName("C22: detección de errores se revisa con las correcciones aplicadas")
    void deteccionDeErroresCorregida() {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("tipo_pregunta", PlanDeCharla.DE);
        p.put("enunciado", "El vidrio conduce el calor más lento que el aluminio debido a sus electrones fijos y por radiación.");
        p.put("opciones_o_respuesta", List.of("electrones fijos", "radiación"));
        p.put("respuesta_correcta", "electrones libres | conducción");

        assertThat(BancoCharlaService.corregida(p))
                .isEqualTo("El vidrio conduce el calor más lento que el aluminio debido a sus electrones libres y por conducción.");
        p.put("opciones_o_respuesta", List.of("electrones fijos", "no aparece"));
        assertThat(BancoCharlaService.corregida(p)).isNull();
        p.put("opciones_o_respuesta", List.of("electrones fijos"));
        assertThat(BancoCharlaService.corregida(p)).isNull(); // dos correcciones para un error

        // La oración corregida queda falsa: el revisor dice que no (alternativa 2) y se descarta.
        p.put("opciones_o_respuesta", List.of("electrones fijos", "radiación"));
        RevisorCientifico revisor = mock(RevisorCientifico.class);
        when(revisor.revisar(contains("dice algo FALSO"))).thenReturn(resultado(new RevisorCientifico.Revision(List.of(2), true, "el vidrio no tiene electrones libres")));
        BancoCharlaService servicio = new BancoCharlaService(null, null, null, null, null, null, null, null);
        ReflectionTestUtils.setField(servicio, "revisorCientifico", revisor);
        assertThat(servicio.revisadasPorProfesor(List.of(p))).isEmpty();
    }

    @Test
    @DisplayName("Retroalimentación: los motivos de la ronda llegan al generador sin repetirse; sin descartes, nada")
    void indicacionesParaElGenerador() {
        assertThat(BancoCharlaService.indicacionesDe(List.of())).isEmpty();
        String s = BancoCharlaService.indicacionesDe(List.of("forma: absoluto 'nunca'", "forma: absoluto 'nunca'", "remisión: según el texto"));
        assertThat(s).contains("RETROALIMENTACIÓN", "- forma: absoluto 'nunca'", "- remisión: según el texto");
        assertThat(s.split("absoluto 'nunca'", -1)).hasSize(2);
    }

    @Test
    @DisplayName("C25: errores y correcciones mezclados en la lista se separan antes de corregir")
    void separaErroresMezclados() {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("tipo_pregunta", PlanDeCharla.DE);
        p.put("enunciado", "El calentamiento es el incremento de la temperatura de los océanos, producto del uso controlado de sustancias nocivas.");
        p.put("opciones_o_respuesta", List.of("océanos | controlado", "atmósfera | indiscriminado"));
        p.put("respuesta_correcta", "atmósfera | indiscriminado");

        assertThat(BancoCharlaService.corregida(p))
                .isEqualTo("El calentamiento es el incremento de la temperatura de los atmósfera, producto del uso indiscriminado de sustancias nocivas.");
        assertThat(p.get("opciones_o_respuesta")).isEqualTo(List.of("océanos", "controlado"));

        // Si no cuadran (tres errores, dos correcciones), no se toca y la pregunta se descarta.
        Map<String, Object> q = new LinkedHashMap<>(p);
        q.put("opciones_o_respuesta", List.of("a | b | c", "x | y"));
        assertThat(BancoCharlaService.corregida(q)).isNull();
    }

    @Test
    @DisplayName("El papel del revisor depende del área del material")
    void papelPorArea() {
        assertThat(BancoCharlaService.papelDelArea("Comunicación")).contains("Comunicación", "SOLO con lo que dice el texto");
        assertThat(BancoCharlaService.papelDelArea("Ciencia y Tecnología")).contains("Ciencia y Tecnología");
        assertThat(BancoCharlaService.papelDelArea("MATEMÁTICA")).contains("Matemática");
        assertThat(BancoCharlaService.papelDelArea("Personal Social")).contains("Ciencias Sociales");
        assertThat(BancoCharlaService.papelDelArea(null)).contains("área de la ficha");
    }

    private static Result<RevisorCientifico.Revision> resultado(RevisorCientifico.Revision r) {
        return Result.<RevisorCientifico.Revision>builder().content(r).tokenUsage(new dev.langchain4j.model.output.TokenUsage(1, 1)).build();
    }
}
