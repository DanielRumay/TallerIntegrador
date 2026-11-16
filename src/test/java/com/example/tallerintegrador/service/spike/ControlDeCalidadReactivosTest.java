package com.example.tallerintegrador.service.spike;

import com.example.tallerintegrador.agents.preguntas.ComiteDePreguntasService;
import com.example.tallerintegrador.agents.preguntas.CorrectorEstiloAgent;
import com.example.tallerintegrador.agents.preguntas.ReactivoReescrito;
import com.example.tallerintegrador.agents.preguntas.VerificadorDeLote;
import com.example.tallerintegrador.service.ia.PerfilAudiencia;
import com.example.tallerintegrador.service.metricas.MetricasEstandarizadasService;
import dev.langchain4j.service.Result;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * El control de calidad decide qué reactivo llega al alumno: aprueba, repara o descarta. Estas
 * pruebas fijan las tres decisiones y, sobre todo, la que más riesgo tiene: que NO se repare un
 * reactivo rechazado por contenido, porque pulir la redacción de una pregunta cuya respuesta
 * está mal es maquillarla.
 */
class ControlDeCalidadReactivosTest {

    @org.junit.jupiter.api.Test
    void recuperaLasTildesQueElMaterialSiEscribe() {
        var tildes = ControlDeCalidadReactivos.tildesDelMaterial("La oración y su núcleo. El término año. Termino la tarea y el término.");
        assertThat(ControlDeCalidadReactivos.conTildes("Oracion con nucleo en el año", tildes)).isEqualTo("Oración con núcleo en el año");
        assertThat(ControlDeCalidadReactivos.conTildes("el termino", tildes)).isEqualTo("el termino");
    }

    private ComiteDePreguntasService comite;
    private CorrectorEstiloAgent corrector;
    private com.example.tallerintegrador.agents.preguntas.VerificadorDeLote verificador;
    private ControlDeCalidadReactivos control;

    @BeforeEach
    void setUp() {
        comite = mock(ComiteDePreguntasService.class);
        corrector = mock(CorrectorEstiloAgent.class);
        verificador = mock(com.example.tallerintegrador.agents.preguntas.VerificadorDeLote.class);
        control = new ControlDeCalidadReactivos(comite, corrector, new MetricasEstandarizadasService(), verificador);
        ReflectionTestUtils.setField(control, "comiteHabilitado", true);
        ReflectionTestUtils.setField(control, "maxLote", 10);
        ReflectionTestUtils.setField(control, "correctorHabilitado", true);
        ReflectionTestUtils.setField(control, "umbralLegibilidad", 0.0); // desactiva el disparo por legibilidad
        ReflectionTestUtils.setField(control, "margenGeneracion", 3);
    }

    private Map<String, Object> reactivo(String enunciado) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enunciado", enunciado);
        m.put("opciones_o_respuesta", List.of("A) El sustantivo", "B) El verbo"));
        m.put("respuesta_correcta", "A) El sustantivo");
        return m;
    }

    private ComiteDePreguntasService.Dictamen aprobado(int puntuacion) {
        return new ComiteDePreguntasService.Dictamen(true, List.of(), "",
                Map.of("contenido", puntuacion, "pedagogico", puntuacion, "forma", puntuacion));
    }

    private ComiteDePreguntasService.Dictamen rechazadoPorForma() {
        return new ComiteDePreguntasService.Dictamen(false, List.of("Alternativas de largo desigual"),
                "Empareja la longitud de las alternativas",
                Map.of("contenido", 5, "pedagogico", 4, "forma", 2));
    }

    private ComiteDePreguntasService.Dictamen rechazadoPorContenido() {
        return new ComiteDePreguntasService.Dictamen(false, List.of("La respuesta marcada no es correcta"),
                "Regenera la pregunta", Map.of("contenido", 1, "pedagogico", 4, "forma", 5));
    }

    private void corrigeCon(String enunciado, List<String> opciones) {
        when(corrector.corregir(anyString())).thenReturn(
                Result.<ReactivoReescrito>builder()
                        .content(new ReactivoReescrito(enunciado, opciones, "se emparejaron las alternativas"))
                        .build());
    }

    @Test
    @DisplayName("Con el comité apagado no se llama a nadie y pasan todas")
    void comiteApagado() {
        ReflectionTestUtils.setField(control, "comiteHabilitado", false);
        List<Object> preguntas = new ArrayList<>(List.of(reactivo("¿Cuál es el núcleo del sujeto?")));

        var resumen = control.aplicar(preguntas, "OPCION_MULTIPLE", "material", "Comprender");

        assertThat(preguntas).hasSize(1);
        assertThat(resumen.aprobados()).isEqualTo(1);
        verify(comite, never()).revisarLote(any(), anyString(), anyString(), any(), any());
    }

    @Test
    @DisplayName("Un reactivo rechazado solo por forma se repara y se conserva")
    void reparaLoQueSoloFallaEnForma() {
        List<Object> preguntas = new ArrayList<>(List.of(reactivo("¿Cuál de las alternativas es el núcleo del sujeto?")));
        when(comite.revisarLote(any(), any(), any(), any(), any())).thenReturn(List.of(rechazadoPorForma()));
        corrigeCon("¿Cuál es el núcleo del sujeto en la oración?", List.of("A) El sustantivo", "B) El verbo"));

        var resumen = control.aplicar(preguntas, "OPCION_MULTIPLE", "material", "Comprender");

        assertThat(preguntas).hasSize(1);
        assertThat(resumen.corregidos()).isEqualTo(1);
        assertThat(resumen.descartados()).isZero();
        Map<?, ?> corregido = (Map<?, ?>) preguntas.get(0);
        assertThat(corregido.get("enunciado")).isEqualTo("¿Cuál es el núcleo del sujeto en la oración?");
        assertThat(corregido.get("correccion_estilo")).isEqualTo("se emparejaron las alternativas");
    }

    @Test
    @DisplayName("Un reactivo rechazado por contenido se descarta sin pasar por el corrector")
    void noMaquillaLoQueFallaEnContenido() {
        List<Object> preguntas = new ArrayList<>(List.of(reactivo("¿Cuál es el núcleo del sujeto?")));
        when(comite.revisarLote(any(), any(), any(), any(), any())).thenReturn(List.of(rechazadoPorContenido()));

        var resumen = control.aplicar(preguntas, "OPCION_MULTIPLE", "material", "Comprender");

        assertThat(preguntas).isEmpty();
        assertThat(resumen.descartados()).isEqualTo(1);
        verify(corrector, never()).corregir(anyString());
    }

    @Test
    @DisplayName("Si la corrección altera el significado, se descarta el reactivo igual")
    void correccionInvalidaNoSalvaElReactivo() {
        List<Object> preguntas = new ArrayList<>(List.of(reactivo("El sujeto no siempre va al inicio de la oración.")));
        when(comite.revisarLote(any(), any(), any(), any(), any())).thenReturn(List.of(rechazadoPorForma()));
        // El corrector quita la negación: cambia el valor de verdad del reactivo.
        corrigeCon("El sujeto siempre va al inicio de la oración.", List.of("A) El sustantivo", "B) El verbo"));

        var resumen = control.aplicar(preguntas, "OPCION_MULTIPLE", "material", "Comprender");

        assertThat(preguntas).isEmpty();
        assertThat(resumen.corregidos()).isZero();
        assertThat(resumen.descartados()).isEqualTo(1);
    }

    @Test
    @DisplayName("Las aprobadas se ordenan de mejor a peor puntuación del comité")
    void ordenaPorPuntuacion() {
        List<Object> preguntas = new ArrayList<>(List.of(
                reactivo("Pregunta floja sobre el sujeto de la oración simple."),
                reactivo("Pregunta buena sobre el sujeto de la oración simple.")));
        when(comite.revisarLote(any(), any(), any(), any(), any())).thenReturn(List.of(aprobado(3), aprobado(5)));

        control.aplicar(preguntas, "OPCION_MULTIPLE", "material", "Comprender");

        Map<?, ?> primera = (Map<?, ?>) preguntas.get(0);
        assertThat(String.valueOf(primera.get("enunciado"))).contains("buena");
    }

    @Test
    @DisplayName("Si el comité falla entero, las preguntas siguen su camino sin revisar")
    void comiteCaidoNoDejaAlAlumnoSinEvaluacion() {
        List<Object> preguntas = new ArrayList<>(List.of(reactivo("¿Cuál es el núcleo del sujeto?")));
        when(comite.revisarLote(any(), any(), any(), any(), any())).thenThrow(new RuntimeException("sin conexión"));

        var resumen = control.aplicar(preguntas, "OPCION_MULTIPLE", "material", "Comprender");

        assertThat(preguntas).hasSize(1);
        assertThat(resumen.descartados()).isZero();
    }

    @Test
    @DisplayName("Con el comite encendido se piden reactivos de mas para absorber los descartes")
    void pideDeMasCuandoElComiteFiltra() {
        assertThat(control.cantidadAGenerar(5)).isEqualTo(8);
    }

    @Test
    @DisplayName("El margen nunca supera el tamano maximo de lote que el comite puede revisar")
    void elMargenRespetaElMaximoDeLote() {
        assertThat(control.cantidadAGenerar(9)).isEqualTo(10);
    }

    @Test
    @DisplayName("Con el comite apagado no se pide nada de mas: nadie va a descartar")
    void sinComiteNoHayMargen() {
        ReflectionTestUtils.setField(control, "comiteHabilitado", false);
        assertThat(control.cantidadAGenerar(5)).isEqualTo(5);
    }

    @Test
    @DisplayName("Sin comite pero con corrector, las que estan bajo el umbral se reescriben y NINGUNA se descarta")
    void correctorSoloNoDescartaNada() {
        ReflectionTestUtils.setField(control, "comiteHabilitado", false);
        ReflectionTestUtils.setField(control, "umbralLegibilidad", 200.0);
        List<Object> preguntas = new ArrayList<>(List.of(
                reactivo("Cual es el nucleo del sujeto en la oracion simple?"),
                reactivo("Que funcion cumple el sujeto dentro de la oracion?")));
        corrigeCon("¿Cual es el nucleo del sujeto en la oracion simple?",
                List.of("A) El sustantivo", "B) El verbo"));

        var resumen = control.aplicar(preguntas, "OPCION_MULTIPLE", "material", "Comprender");

        assertThat(preguntas).hasSize(2);
        assertThat(resumen.descartados()).isZero();
        assertThat(resumen.corregidos()).isPositive();
        verify(comite, never()).revisarLote(any(), anyString(), anyString(), any(), any());
    }

    @Test
    @DisplayName("Sin comite, una reescritura invalida deja el reactivo original en pie")
    void correctorSoloConservaSiLaReescrituraNoPasa() {
        ReflectionTestUtils.setField(control, "comiteHabilitado", false);
        ReflectionTestUtils.setField(control, "umbralLegibilidad", 200.0);
        List<Object> preguntas = new ArrayList<>(List.of(
                reactivo("El sujeto no siempre va al inicio de la oracion.")));
        // El corrector quita la negacion: la guarda debe rechazarlo.
        corrigeCon("El sujeto siempre va al inicio de la oracion.", List.of("A) El sustantivo", "B) El verbo"));

        var resumen = control.aplicar(preguntas, "OPCION_MULTIPLE", "material", "Comprender");

        assertThat(preguntas).hasSize(1);
        assertThat(resumen.corregidos()).isZero();
        assertThat(resumen.descartados()).isZero();
        Map<?, ?> intacto = (Map<?, ?>) preguntas.get(0);
        assertThat(String.valueOf(intacto.get("enunciado"))).contains("no siempre");
    }

    private void verificadorResponde(VerificadorDeLote.VerificacionDeReactivo... v) {
        ReflectionTestUtils.setField(control, "comiteHabilitado", false);
        ReflectionTestUtils.setField(control, "verificadorHabilitado", true);
        when(verificador.verificar(anyString())).thenReturn(
                Result.<VerificadorDeLote.VerificacionDeLote>builder().content(new VerificadorDeLote.VerificacionDeLote(List.of(v))).build());
    }

    @Test
    @DisplayName("Sin comite, una pregunta legible no gasta una llamada al corrector")
    void loLegibleNoSeCorrige() {
        ReflectionTestUtils.setField(control, "comiteHabilitado", false);
        List<Object> preguntas = new ArrayList<>(List.of(reactivo("¿Cuál es el núcleo del sujeto?")));

        var resumen = control.aplicar(preguntas, "OPCION_MULTIPLE", "material", "Comprender");

        assertThat(resumen.corregidos()).isZero();
        verify(corrector, never()).corregir(anyString());
    }

    @Test
    @DisplayName("El verificador descarta la pregunta cuya respuesta no se sostiene y registra el nivel estimado")
    void descartaLoQueNoSeSostiene() {
        verificadorResponde(new VerificadorDeLote.VerificacionDeReactivo(1, true, "cita", "Analizar"),
                new VerificadorDeLote.VerificacionDeReactivo(2, false, "contradice", "Recordar"));
        List<Object> preguntas = new ArrayList<>(List.of(reactivo("Primera pregunta del lote"), reactivo("Segunda pregunta del lote")));

        var resumen = control.aplicar(preguntas, "OPCION_MULTIPLE", "material", "Analizar");

        assertThat(resumen.descartados()).isEqualTo(1);
        assertThat(preguntas).hasSize(1);
        assertThat(((Map<?, ?>) preguntas.get(0)).get("nivel_bloom_estimado")).isEqualTo("Analizar");
    }

    @Test
    @DisplayName("Si el verificador rechaza todo el lote, se conserva")
    void noDejaAlAlumnoSinEvaluacion() {
        verificadorResponde(new VerificadorDeLote.VerificacionDeReactivo(1, false, "x", "Recordar"));
        List<Object> preguntas = new ArrayList<>(List.of(reactivo("Unica pregunta del lote")));

        assertThat(control.aplicar(preguntas, "OPCION_MULTIPLE", "material", "Analizar").descartados()).isZero();
        assertThat(preguntas).hasSize(1);
    }

    @Test
    @DisplayName("Si el verificador falla, el lote se entrega")
    void verificadorCaido() {
        ReflectionTestUtils.setField(control, "comiteHabilitado", false);
        ReflectionTestUtils.setField(control, "verificadorHabilitado", true);
        when(verificador.verificar(anyString())).thenThrow(new RuntimeException("sin servicio"));
        List<Object> preguntas = new ArrayList<>(List.of(reactivo("Unica pregunta del lote")));

        control.aplicar(preguntas, "OPCION_MULTIPLE", "material", "Analizar");

        assertThat(preguntas).hasSize(1);
    }

    @Test
    @DisplayName("Si la revision pasa el tope, el alumno recibe el lote sin esperar y nada lo toca despues")
    void respetaElTope() throws Exception {
        ReflectionTestUtils.setField(control, "comiteHabilitado", false);
        ReflectionTestUtils.setField(control, "verificadorHabilitado", true);
        ReflectionTestUtils.setField(control, "umbralLegibilidad", 200.0);
        ReflectionTestUtils.setField(control, "topeRevisionMs", 100L);
        when(verificador.verificar(anyString())).thenAnswer(i -> {
            Thread.sleep(1200);
            throw new RuntimeException("demasiado tarde");
        });
        when(corrector.corregir(anyString())).thenAnswer(i -> {
            Thread.sleep(500);
            return Result.<ReactivoReescrito>builder()
                    .content(new ReactivoReescrito("Cual es el nucleo del sujeto reescrito?", List.of("A) El sustantivo", "B) El verbo"), "cambio"))
                    .build();
        });
        List<Object> preguntas = new ArrayList<>(List.of(reactivo("Cual es el nucleo del sujeto?")));

        long inicio = System.currentTimeMillis();
        var resumen = control.aplicar(preguntas, "OPCION_MULTIPLE", "material", "Comprender");
        long espera = System.currentTimeMillis() - inicio;
        Thread.sleep(800); // da tiempo a que la correccion tardia intente escribir

        assertThat(espera).isLessThan(450);
        assertThat(resumen.descartados()).isZero();
        assertThat(((Map<?, ?>) preguntas.get(0)).get("enunciado")).isEqualTo("Cual es el nucleo del sujeto?");
    }

    @Test
    @DisplayName("Con verificador se pide margen para reponer lo descartado")
    void margenDelVerificador() {
        ReflectionTestUtils.setField(control, "comiteHabilitado", false);
        ReflectionTestUtils.setField(control, "verificadorHabilitado", true);
        ReflectionTestUtils.setField(control, "margenVerificador", 2);

        assertThat(control.cantidadAGenerar(5)).isEqualTo(7);
    }

    private Map<String, Object> conConcepto(String enunciado, String concepto) {
        Map<String, Object> m = reactivo(enunciado);
        m.put("concepto", concepto);
        return m;
    }

    @Test
    @DisplayName("Cinco reactivos sobre cinco subtemas distintos dan cobertura total")
    void coberturaCompleta() {
        List<Object> p = new ArrayList<>(List.of(
                conConcepto("a", "Sujeto"), conConcepto("b", "Predicado"),
                conConcepto("c", "Nucleo nominal"), conConcepto("d", "Modificadores")));
        assertThat(control.coberturaDeConceptos(p)).isEqualTo(1.0);
    }

    @Test
    @DisplayName("El mismo subtema escrito distinto NO cuenta como cobertura nueva")
    void repeticionDisfrazadaSeDetecta() {
        // Acentos y mayusculas no crean un concepto nuevo: es la misma pregunta con otra ropa.
        List<Object> p = new ArrayList<>(List.of(
                conConcepto("a", "Signo lingüístico"), conConcepto("b", "signo linguistico"),
                conConcepto("c", "SIGNO LINGUISTICO"), conConcepto("d", "Predicado")));
        assertThat(control.coberturaDeConceptos(p)).isEqualTo(0.5);
    }

    @Test
    @DisplayName("Una lista vacía no rompe nada")
    void listaVacia() {
        List<Object> preguntas = new ArrayList<>();
        var resumen = control.aplicar(preguntas, "OPCION_MULTIPLE", "material", "Comprender");
        assertThat(resumen.recibidos()).isZero();
    }

    /** Enunciado de muchas silabas por palabra: Szigriszt muy por debajo de 55. */
    private static final String ENUNCIADO_DENSO =
            "Determine la caracterizacion morfosintactica correspondiente a la construccion oracional subordinada.";

    @Test
    @DisplayName("Con el grado conocido manda el umbral de su ciclo: un enunciado denso para 2.° se corrige")
    void umbralDelCicloDisparaLaCorreccion() {
        List<Object> preguntas = new ArrayList<>(List.of(reactivo(ENUNCIADO_DENSO)));
        when(comite.revisarLote(any(), any(), any(), any(), any())).thenReturn(List.of(aprobado(5)));
        corrigeCon("Indica qué clase de oración subordinada es esta y qué función cumple en la oración.", List.of("A) El sustantivo", "B) El verbo"));

        var resumen = control.aplicar(preguntas, "OPCION_MULTIPLE", "material", "Comprender",
                PerfilAudiencia.desdeNombreGrado("2do Año de Secundaria"));

        assertThat(resumen.corregidos()).isEqualTo(1);
        verify(corrector).corregir(contains("2.° de secundaria (13 a 14 años)"));
    }

    @Test
    @DisplayName("Sin grado conocido rige el umbral configurado, como antes")
    void sinGradoRigeElUmbralConfigurado() {
        List<Object> preguntas = new ArrayList<>(List.of(reactivo(ENUNCIADO_DENSO)));
        when(comite.revisarLote(any(), any(), any(), any(), any())).thenReturn(List.of(aprobado(5)));

        var resumen = control.aplicar(preguntas, "OPCION_MULTIPLE", "material", "Comprender",
                PerfilAudiencia.GENERAL);

        assertThat(resumen.corregidos()).isZero();
        verify(corrector, never()).corregir(anyString());
    }

    @Test
    @DisplayName("El comité recibe la audiencia para juzgar la adecuación al grado")
    void elComiteRecibeLaAudiencia() {
        List<Object> preguntas = new ArrayList<>(List.of(reactivo("¿Cuál es el núcleo del sujeto?")));
        when(comite.revisarLote(any(), any(), any(), any(), any())).thenReturn(List.of(aprobado(5)));

        control.aplicar(preguntas, "OPCION_MULTIPLE", "material", "Comprender",
                PerfilAudiencia.desdeNombreGrado("5to Año de Secundaria"));

        verify(comite).revisarLote(any(), any(), any(), contains("ciclo VII"), any());
    }

    // ── Fase 3: resolvedor ciego y redacción por grado ─────────────────────────────

    private Map<String, Object> tacito() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enunciado", "¿Cuál completa la oración con un sujeto tácito? ____ corrieron por el patio.");
        m.put("opciones_o_respuesta", List.of("A) Ellos hoy día", "B) Esos niños hoy", "C) Aquellos alumnos", "D) Los niños saltan"));
        m.put("respuesta_correcta", "C) Aquellos alumnos");
        return m;
    }

    private com.example.tallerintegrador.agents.preguntas.ResolvedorCiego resolvedorQueElige(int... elecciones) {
        var r = mock(com.example.tallerintegrador.agents.preguntas.ResolvedorCiego.class);
        List<com.example.tallerintegrador.agents.preguntas.ResolvedorCiego.Resolucion> lista = new ArrayList<>();
        for (int i = 0; i < elecciones.length; i++) {
            lista.add(new com.example.tallerintegrador.agents.preguntas.ResolvedorCiego.Resolucion(i + 1, elecciones[i], elecciones[i] > 0, "motivo"));
        }
        when(r.resolver(anyString())).thenReturn(Result.<com.example.tallerintegrador.agents.preguntas.ResolvedorCiego.Resoluciones>builder()
                .content(new com.example.tallerintegrador.agents.preguntas.ResolvedorCiego.Resoluciones(lista)).build());
        return r;
    }

    @Test
    @DisplayName("Caso real: el resolvedor ciego descarta la pregunta de sujeto tácito con la clave equivocada")
    void resolvedorDescartaClaveEquivocada() {
        ReflectionTestUtils.setField(control, "comiteHabilitado", false);
        ReflectionTestUtils.setField(control, "resolvedorHabilitado", true);
        // Resolviendo sin la clave, ninguna alternativa es un sujeto tácito.
        ReflectionTestUtils.setField(control, "resolvedor", resolvedorQueElige(0, 1));
        List<Object> preguntas = new ArrayList<>(List.of(tacito(), reactivo("¿Qué palabra nombra a una persona, animal o cosa?")));

        var resumen = control.aplicar(preguntas, "OPCION_MULTIPLE", "material", "Aplicar");

        assertThat(resumen.descartados()).isEqualTo(1);
        assertThat(preguntas).hasSize(1);
        assertThat(String.valueOf(((Map<?, ?>) preguntas.get(0)).get("enunciado"))).contains("persona");
    }

    @Test
    @DisplayName("Si el resolvedor coincide con la clave, la pregunta se queda")
    void resolvedorCoincide() {
        ReflectionTestUtils.setField(control, "comiteHabilitado", false);
        ReflectionTestUtils.setField(control, "resolvedor", resolvedorQueElige(3, 1));
        List<Object> preguntas = new ArrayList<>(List.of(tacito(), reactivo("¿Qué palabra nombra a una persona, animal o cosa?")));

        assertThat(control.aplicar(preguntas, "OPCION_MULTIPLE", "material", "Aplicar").descartados()).isZero();
    }

    @Test
    void ubicaLaClaveConOSinEtiqueta() {
        Map<String, Object> r = tacito();
        assertThat(control.indiceDeLaClave(r, "OPCION_MULTIPLE")).isEqualTo(3);
        r.put("respuesta_correcta", "aquellos alumnos");
        assertThat(control.indiceDeLaClave(r, "OPCION_MULTIPLE")).isEqualTo(3);
        assertThat(control.indiceDeLaClave(r, "ABIERTA")).isZero();
    }

    private com.example.tallerintegrador.agents.preguntas.RedactorPorGrado redactorQueDevuelve(String enunciado, List<String> opciones) {
        var r = mock(com.example.tallerintegrador.agents.preguntas.RedactorPorGrado.class);
        when(r.redactar(anyString())).thenReturn(Result.<com.example.tallerintegrador.agents.preguntas.RedactorPorGrado.Redacciones>builder()
                .content(new com.example.tallerintegrador.agents.preguntas.RedactorPorGrado.Redacciones(List.of(
                        new com.example.tallerintegrador.agents.preguntas.RedactorPorGrado.Redaccion(1, enunciado, opciones, "frases más cortas"))))
                .build());
        return r;
    }

    private Map<String, Object> sustantivo() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enunciado", "¿Cuál de las siguientes categorías gramaticales corresponde a la palabra que designa a las personas, animales u objetos?");
        m.put("opciones_o_respuesta", List.of("A) El sustantivo común", "B) El verbo conjugado"));
        m.put("respuesta_correcta", "A) El sustantivo común");
        return m;
    }

    @Test
    @DisplayName("En dos etapas, el redactor escribe para el grado y la clave sigue a su alternativa")
    void dosEtapasRedactaParaElGrado() {
        ReflectionTestUtils.setField(control, "comiteHabilitado", false);
        ReflectionTestUtils.setField(control, "modoGeneracion", "dos-etapas");
        ReflectionTestUtils.setField(control, "redactor", redactorQueDevuelve(
                "¿Qué clase de palabra sirve para nombrar a las personas, a los animales y a las cosas?",
                List.of("A) El sustantivo común, como mesa", "B) El verbo conjugado, como corre")));
        List<Object> preguntas = new ArrayList<>(List.of(sustantivo()));

        var resumen = control.aplicar(preguntas, "OPCION_MULTIPLE", "material", "Comprender",
                PerfilAudiencia.desdeNombreGrado("3.° de Primaria"));

        Map<?, ?> r = (Map<?, ?>) preguntas.get(0);
        assertThat(resumen.corregidos()).isEqualTo(1);
        assertThat(String.valueOf(r.get("enunciado"))).startsWith("¿Qué clase de palabra");
        assertThat(r.get("respuesta_correcta")).isEqualTo("A) El sustantivo común, como mesa");
        verify(corrector, never()).corregir(anyString());
    }

    @Test
    @DisplayName("En dos etapas, si el redactor reordena las alternativas se conserva la primera etapa")
    void dosEtapasNoAceptaReordenar() {
        ReflectionTestUtils.setField(control, "comiteHabilitado", false);
        ReflectionTestUtils.setField(control, "modoGeneracion", "dos-etapas");
        ReflectionTestUtils.setField(control, "redactor", redactorQueDevuelve(
                "¿Qué clase de palabra sirve para nombrar a las personas, a los animales y a las cosas?",
                List.of("A) El verbo conjugado", "B) El sustantivo común")));
        List<Object> preguntas = new ArrayList<>(List.of(sustantivo()));

        control.aplicar(preguntas, "OPCION_MULTIPLE", "material", "Comprender", PerfilAudiencia.desdeNombreGrado("3.° de Primaria"));

        assertThat(String.valueOf(((Map<?, ?>) preguntas.get(0)).get("enunciado"))).startsWith("¿Cuál de las siguientes");
    }

    @Test
    void reconoceAlternativasEnSuSitio() {
        assertThat(ControlDeCalidadReactivos.mismasPosiciones(
                List.of("A) El sujeto expreso", "B) El predicado verbal"),
                List.of("A) El sujeto que sí se escribe", "B) El predicado con verbo"))).isTrue();
        assertThat(ControlDeCalidadReactivos.mismasPosiciones(
                List.of("A) El sujeto expreso", "B) El predicado verbal"),
                List.of("A) El predicado verbal", "B) El sujeto expreso"))).isFalse();
    }

    @Test
    @DisplayName("Con tiempo de sobra, lo que quedó bajo el umbral recibe una segunda vuelta con la medición, y gana la más legible")
    void segundaVueltaConMedicion() {
        ReflectionTestUtils.setField(control, "comiteHabilitado", false);
        ReflectionTestUtils.setField(control, "modoGeneracion", "dos-etapas");
        var r = mock(com.example.tallerintegrador.agents.preguntas.RedactorPorGrado.class);
        var primera = new com.example.tallerintegrador.agents.preguntas.RedactorPorGrado.Redaccion(1,
                "¿Cuál categoría gramatical corresponde a la palabra que designa a las personas, animales u objetos?",
                List.of("A) El sustantivo común", "B) El verbo conjugado"), "primera");
        var segunda = new com.example.tallerintegrador.agents.preguntas.RedactorPorGrado.Redaccion(1,
                "¿Qué palabra nombra a las personas, los animales y las cosas?",
                List.of("A) El sustantivo común", "B) El verbo conjugado"), "segunda");
        when(r.redactar(anyString()))
                .thenReturn(Result.<com.example.tallerintegrador.agents.preguntas.RedactorPorGrado.Redacciones>builder()
                        .content(new com.example.tallerintegrador.agents.preguntas.RedactorPorGrado.Redacciones(List.of(primera))).build())
                .thenReturn(Result.<com.example.tallerintegrador.agents.preguntas.RedactorPorGrado.Redacciones>builder()
                        .content(new com.example.tallerintegrador.agents.preguntas.RedactorPorGrado.Redacciones(List.of(segunda))).build());
        ReflectionTestUtils.setField(control, "redactor", r);
        List<Object> preguntas = new ArrayList<>(List.of(sustantivo()));

        control.aplicar(preguntas, "OPCION_MULTIPLE", "material", "Comprender", PerfilAudiencia.desdeNombreGrado("3.° de Primaria"), 30_000);

        verify(r, org.mockito.Mockito.times(2)).redactar(anyString());
        verify(r).redactar(contains("REVISIÓN"));
        assertThat(String.valueOf(((Map<?, ?>) preguntas.get(0)).get("enunciado"))).isEqualTo("¿Qué palabra nombra a las personas, los animales y las cosas?");
    }
}
