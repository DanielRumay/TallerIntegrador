package com.example.tallerintegrador.service.repaso;

import com.example.tallerintegrador.agents.repaso.RedactorHojaRepaso;
import com.example.tallerintegrador.agents.repaso.VerificadorHojaRepaso;
import com.example.tallerintegrador.entidades.postgres.HojaRepaso;
import com.example.tallerintegrador.repository.GradoRepository;
import com.example.tallerintegrador.repository.HojaRepasoRepository;
import com.example.tallerintegrador.repository.MaterialRepository;
import com.example.tallerintegrador.repository.MatriculaRepository;
import com.example.tallerintegrador.service.academico.ArchivoService;
import com.example.tallerintegrador.service.academico.CuracionTemasService;
import com.example.tallerintegrador.service.ia.MarcoCneb;
import com.example.tallerintegrador.service.ia.PerfilAudiencia;
import com.example.tallerintegrador.service.metricas.MetricasEstandarizadasService;
import com.example.tallerintegrador.service.rag.RagRetrieverService;
import dev.langchain4j.service.Result;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.*;

class HojaRepasoServiceTest {

    private RedactorHojaRepaso redactor;
    private VerificadorHojaRepaso verificador;
    private ArchivoService archivos;
    private CuracionTemasService curacion;
    private RagRetrieverService rag;
    private HojaRepasoService servicio;
    private final HojaRepasoService.Origen origen = new HojaRepasoService.Origen(7L, "mongo7", 3L, "Ciencia y Tecnología", 1L, 2L);

    @BeforeEach
    void setUp() {
        redactor = mock(RedactorHojaRepaso.class);
        verificador = mock(VerificadorHojaRepaso.class);
        archivos = mock(ArchivoService.class);
        curacion = mock(CuracionTemasService.class);
        rag = mock(RagRetrieverService.class);
        when(rag.recuperar(anyString(), anyString())).thenReturn(List.of(
                new RagRetrieverService.ChunkRelevante("El núcleo del átomo tiene protones y neutrones.", 0.9, "mongo7", "fisica.pdf", 0)));
        servicio = new HojaRepasoService(mock(HojaRepasoRepository.class), mock(MaterialRepository.class), mock(MaterialDelCurso.class),
                mock(TrabajoDeFondo.class), archivos, curacion, rag, redactor, verificador, new MetricasEstandarizadasService());
        ReflectionTestUtils.setField(servicio, "maxTemas", 2);
    }

    private static RedactorHojaRepaso.Hoja hoja(boolean puente) {
        return new RedactorHojaRepaso.Hoja("El núcleo del átomo", "Todo está hecho de átomos y en su centro hay un núcleo.",
                puente ? List.of("Todo lo que ves está hecho de partes muy pequeñas.", "Esas partes se llaman átomos.") : List.of(),
                List.of("El átomo es muy pequeño.", "En su centro está el núcleo.", "El núcleo tiene protones y neutrones."),
                new RedactorHojaRepaso.Analogia("El núcleo es como la semilla de una palta.", "Un átomo no es sólido como una palta: casi todo es espacio vacío."),
                "Un átomo de helio tiene dos protones.", List.of("No es una bolita sólida: casi todo es espacio vacío."),
                List.of(new RedactorHojaRepaso.Comprobacion("¿Qué hay en el núcleo?", "Protones y neutrones.")), puente);
    }

    private void redactorDevuelve(RedactorHojaRepaso.Hoja h) {
        when(redactor.redactar(anyString())).thenReturn(Result.<RedactorHojaRepaso.Hoja>builder().content(h).build());
    }

    private void verificadorDice(VerificadorHojaRepaso.Revision... r) {
        var lista = java.util.Arrays.stream(r).map(x -> Result.<VerificadorHojaRepaso.Revision>builder().content(x).build()).toList();
        var stub = when(verificador.revisar(anyString())).thenReturn(lista.get(0));
        for (int i = 1; i < lista.size(); i++) stub = stub.thenReturn(lista.get(i));
    }

    private static final VerificadorHojaRepaso.Revision BIEN = new VerificadorHojaRepaso.Revision(true, true, true, true, List.of());
    private static final VerificadorHojaRepaso.Revision MAL = new VerificadorHojaRepaso.Revision(false, true, true, true,
            List.of("\"El núcleo tiene electrones\" contradice el material."));

    @Test
    @DisplayName("Una hoja verificada se publica, y el puente queda marcado si el tema supera el grado")
    void publicaLoVerificado() {
        redactorDevuelve(hoja(true));
        verificadorDice(BIEN);

        HojaRepaso h = servicio.generar(origen, 2L, PerfilAudiencia.desdeNombreGrado("4.° de Primaria"), "Física nuclear", false, List.of());

        assertThat(h.getEstado()).isEqualTo(HojaRepaso.PUBLICADA);
        assertThat(h.getConPuente()).isTrue();
        assertThat(h.getIntentos()).isEqualTo(1);
        assertThat(h.visibleParaAlumno()).isTrue();
        assertThat(h.getContenidoJson()).contains("dondeFalla", "antesDeEmpezar");
    }

    @Test
    @DisplayName("Si falla la verificación se reescribe una vez con los problemas, y si mejora se publica")
    void reescribeConLosProblemas() {
        redactorDevuelve(hoja(false));
        verificadorDice(MAL, BIEN);

        HojaRepaso h = servicio.generar(origen, 2L, PerfilAudiencia.desdeNombreGrado("2.° de Secundaria"), "El átomo", false, List.of());

        assertThat(h.getEstado()).isEqualTo(HojaRepaso.PUBLICADA);
        assertThat(h.getIntentos()).isEqualTo(2);
        verify(redactor).redactar(contains("contradice el material"));
    }

    @Test
    @DisplayName("Lo que no pasa la verificación dos veces queda en borrador para el docente, con las observaciones")
    void loNoVerificadoNoLoVeElAlumno() {
        redactorDevuelve(hoja(false));
        verificadorDice(MAL, MAL);

        HojaRepaso h = servicio.generar(origen, 2L, PerfilAudiencia.GENERAL, "El átomo", false, List.of());

        assertThat(h.getEstado()).isEqualTo(HojaRepaso.BORRADOR);
        assertThat(h.visibleParaAlumno()).isFalse();
        assertThat(h.getObservaciones()).contains("contradice");
    }

    @Test
    @DisplayName("Si el verificador no responde, la hoja no se publica")
    void sinVerificadorNoSePublica() {
        redactorDevuelve(hoja(false));
        when(verificador.revisar(anyString())).thenThrow(new RuntimeException("cuota agotada"));

        assertThat(servicio.generar(origen, 2L, PerfilAudiencia.GENERAL, "El átomo", false, List.of()).getEstado())
                .isEqualTo(HojaRepaso.BORRADOR);
    }

    @Test
    @DisplayName("Los temas que el docente descartó no reciben hoja, y se respeta el máximo por material")
    void temasSinLosDescartados() {
        when(archivos.obtenerSubtemas("mongo7")).thenReturn(List.of("Índice de contenidos", "El átomo", "El núcleo", "La energía"));
        when(curacion.temasOcultosDe(anyList())).thenReturn(Set.of(com.example.tallerintegrador.service.util.NormalizadorConcepto.canonizar("Índice de contenidos")));

        assertThat(servicio.temasDe(origen)).containsExactly("El átomo", "El núcleo");
    }

    @Test
    @DisplayName("El pedido lleva el grado, el marco y solo el material recuperado")
    void pedidoConGradoYMaterial() {
        String p = HojaRepasoService.pedido("MATERIAL X", "Física nuclear", false, List.of(), PerfilAudiencia.desdeNombreGrado("4.° de Primaria"));
        assertThat(p).contains("4.° de primaria", "Física nuclear", "MATERIAL X");
        String g = HojaRepasoService.pedido("M", HojaRepasoService.TEMA_GLOBAL, true, List.of("El átomo", "El núcleo"), PerfilAudiencia.GENERAL);
        assertThat(g).contains("RESUMEN GENERAL", "El átomo; El núcleo");
    }
}
