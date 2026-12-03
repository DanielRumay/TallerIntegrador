package com.example.tallerintegrador.agents;

import com.example.tallerintegrador.entidades.postgres.Usuario;
import com.example.tallerintegrador.entidades.postgres.EventoMetricaIA;
import com.example.tallerintegrador.entidades.postgres.TipoEventoIA;
import com.example.tallerintegrador.service.rag.PreguntaDedupService;
import com.example.tallerintegrador.service.metricas.TelemetriaIAService;
import com.example.tallerintegrador.service.ia.GeminiService;
import com.example.tallerintegrador.service.ia.PromptTemplateService;
import com.example.tallerintegrador.service.ia.AudienciaService;
import com.example.tallerintegrador.service.ia.PerfilAudiencia;
import com.example.tallerintegrador.service.util.EnunciadoGuard;
import com.example.tallerintegrador.service.util.JsonParsingUtils;
import com.example.tallerintegrador.service.rag.RagRetrieverService;
import com.example.tallerintegrador.service.rag.RagRetrieverService.ChunkRelevante;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;

/**
 * EvaluationOrchestratorAgent — Patrón Orchestrator-Worker
 *
 * Coordina el flujo completo de generación de evaluación con RAG:
 *  1. Worker RAGRetriever   → recupera chunks relevantes de Qdrant
 *  2. Worker ContextSelector → LLM selecciona los mejores chunks
 *  3. Worker QuestionGenerator → genera preguntas con Structured Output
 *  4. Worker AgentJudge     → evalúa respuestas de alumnos (fase 2)
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EvaluationOrchestratorAgent {

    private final RagRetrieverService ragRetrieverService;
    private final ContextSelectorAgent   contextSelectorAgent;
    private final GeminiService geminiService;
    private final AgentJudgeAgent agentJudgeAgent;
    private final ImagenValidadorAgent imagenValidadorAgent;
    private final PromptTemplateService promptTemplateService;
    private final PreguntaDedupService preguntaDedupService;
    private final TelemetriaIAService     telemetriaIAService;
    private final com.example.tallerintegrador.service.metricas.MetricasEstandarizadasService metricasEstandarizadasService;
    private final com.example.tallerintegrador.service.spike.ControlDeCalidadReactivos controlDeCalidad;
    private final AudienciaService audienciaService;
    // Tolera la coma sobrante al final de una lista u objeto: es el error de JSON más común del modelo.
    static final ObjectMapper LECTOR_TOLERANTE = com.fasterxml.jackson.databind.json.JsonMapper.builder()
            .enable(com.fasterxml.jackson.core.json.JsonReadFeature.ALLOW_TRAILING_COMMA).build();
    private final ObjectMapper           mapper = LECTOR_TOLERANTE;

    // ===========================================================================
    // FASE 1: Generar preguntas (RAG -> Contexto -> StructuredOutput)
    // ===========================================================================

    /**
     * Genera preguntas de evaluación enriquecidas con RAG.
     *
     * @param tema          Ej: "procesos de comunicación y elementos"
     * @param archivoId     ID del archivo en MongoDB/Qdrant (null = busca en todos)
     * @param tipoPregunta  OPCION_MULTIPLE | VERDADERO_FALSO | ABIERTA
     * @param nivelBloom    Recordar | Comprender | Analizar | Evaluar | Crear
     * @param tecnica       FEW_SHOT | CHAIN_OF_THOUGHT | STRUCTURED_OUTPUT
     * @param cantidad      número de preguntas a generar
     */
    public Map<String, Object> generarEvaluacion(
            String tema,
            String archivoId,
            String tipoPregunta,
            String nivelBloom,
            String tecnica,
            int    cantidad) {
        return generarEvaluacion(tema, archivoId, tipoPregunta, nivelBloom, tecnica, cantidad, null);
    }

    public Map<String, Object> generarEvaluacion(
            String tema,
            String archivoId,
            String tipoPregunta,
            String nivelBloom,
            String tecnica,
            int    cantidad,
            String userEmail) {
        return generarEvaluacion(tema, archivoId, tipoPregunta, nivelBloom, tecnica, cantidad, userEmail, 0);
    }

    /** @param vuelta rondas previas del alumno en la semana: cada una lee otra parte del material */
    public Map<String, Object> generarEvaluacion(
            String tema,
            String archivoId,
            String tipoPregunta,
            String nivelBloom,
            String tecnica,
            int    cantidad,
            String userEmail,
            int    vuelta) {
        return generarEvaluacion(tema, archivoId, tipoPregunta, nivelBloom, tecnica, cantidad, userEmail, vuelta, 0L);
    }

    @org.springframework.beans.factory.annotation.Autowired
    @org.springframework.context.annotation.Lazy
    private com.example.tallerintegrador.service.repaso.MapaConceptualService mapasConceptuales;

    /** Aclaraciones de los mapas de uno o varios archivos (ids separados por coma). */
    private String aclaracionesDe(String archivoId) {
        if (archivoId == null || mapasConceptuales == null) return "";
        StringBuilder sb = new StringBuilder();
        for (String id : archivoId.split("[,;\\s]+")) {
            try {
                String a = mapasConceptuales.aclaracionesDeArchivo(id);
                if (!a.isBlank() && sb.indexOf(a) < 0) sb.append(a);
            } catch (Exception e) {
                log.debug("[ORCHESTRATOR] Sin aclaraciones para {}: {}", id, e.getMessage());
            }
        }
        return sb.toString();
    }

    /** @param topeRevisionMs tiempo para el control de calidad; 0 usa el configurado */
    /** Audiencia impuesta por quien llama, en el mismo hilo; ver generarParaAudiencia. */
    private static final ThreadLocal<PerfilAudiencia> AUDIENCIA_FORZADA = new ThreadLocal<>();

    /**
     * Genera para un grado, no para un alumno: lo usa el banco de preguntas que se prepara al subir
     * el material. Sin alumno no hay historial que evitar ni grado que deducir, así que el grado se
     * indica aquí. La audiencia viaja en el hilo para no tocar la firma usada por todo el sistema.
     */
    public Map<String, Object> generarParaAudiencia(String tema, String archivoId, String tipoPregunta, String nivelBloom,
                                                    int cantidad, PerfilAudiencia audiencia, long topeRevisionMs) {
        AUDIENCIA_FORZADA.set(audiencia);
        try {
            return generarEvaluacion(tema, archivoId, tipoPregunta, nivelBloom, "STRUCTURED_OUTPUT", cantidad, null, 0, topeRevisionMs);
        } finally {
            AUDIENCIA_FORZADA.remove();
        }
    }

    /** Indicaciones solo para el generador, en el mismo hilo; ver la variante con indicaciones. */
    private static final ThreadLocal<String> INDICACIONES = new ThreadLocal<>();

    /**
     * Como la anterior, con indicaciones que solo lee el generador: el banco le pasa por qué se
     * descartaron sus preguntas en la ronda anterior. Hasta C23 (02/12/2026) los filtros no le
     * avisaban nada y repetía el mismo error en las cuatro rondas de una celda (en C22, absolutos
     * y "según los conceptos clave" ronda tras ronda).
     */
    public Map<String, Object> generarParaAudiencia(String tema, String archivoId, String tipoPregunta, String nivelBloom,
                                                    int cantidad, PerfilAudiencia audiencia, long topeRevisionMs, String indicaciones) {
        INDICACIONES.set(indicaciones);
        try {
            return generarParaAudiencia(tema, archivoId, tipoPregunta, nivelBloom, cantidad, audiencia, topeRevisionMs);
        } finally {
            INDICACIONES.remove();
        }
    }

    public Map<String, Object> generarEvaluacion(
            String tema,
            String archivoId,
            String tipoPregunta,
            String nivelBloom,
            String tecnica,
            int    cantidad,
            String userEmail,
            int    vuelta,
            long   topeRevisionMs) {

        // Tokens de entrada y salida de cada intento de generación, para medir el costo real.
        int[] consumo = {0, 0};
        long inicio = System.currentTimeMillis();
        log.info("=== ORCHESTRATOR: Generando evaluación — tema='{}', tipo={}, bloom={} ===",
                tema, tipoPregunta, nivelBloom);

        log.info("[ORCHESTRATOR] → Delegando a RAGRetriever");
        List<ChunkRelevante> chunks = vuelta > 0
                ? ragRetrieverService.recuperarVariado(tema, archivoId, vuelta)
                : ragRetrieverService.recuperar(tema, archivoId);

        if (chunks.isEmpty()) {
            log.warn("[ORCHESTRATOR] RAG no encontró chunks relevantes — generando sin contexto");
        }
        log.info("[ORCHESTRATOR] → Delegando a ContextSelector");
        String contextoRAG = contextSelectorAgent.seleccionarContexto(chunks, nivelBloom, tipoPregunta);
        // Si el material se contradice, la decisión tomada al armar el mapa va delante del contexto:
        // la ven el generador, el redactor, el verificador y el resolvedor, y todos siguen la misma.
        String aclaraciones = aclaracionesDe(archivoId);
        if (!aclaraciones.isBlank()) contextoRAG = aclaraciones + contextoRAG;

        log.info("[ORCHESTRATOR] → Delegando a QuestionGenerator (con validación de similitud Qdrant)");

        Usuario usuario = preguntaDedupService.obtenerUsuarioPorEmail(userEmail);
        Long usuarioId = usuario != null ? usuario.getId() : null;
        String dificultad = usuario != null && usuario.getNivelConocimiento() != null ? usuario.getNivelConocimiento().name() : "INTERMEDIO";
        List<String> preguntasEvitar = preguntaDedupService.obtenerPreguntasEvitar(userEmail, archivoId);
        PerfilAudiencia forzada = AUDIENCIA_FORZADA.get();
        PerfilAudiencia audiencia = forzada != null ? forzada : audienciaService.resolver(userEmail, archivoId);

        List<Object> finalPreguntas = new ArrayList<>();
        List<String> avoidList = new ArrayList<>(preguntasEvitar);

        // Enunciados admitidos EN ESTA generación. Se lleva aparte de `avoidList` porque
        // aquella arrastra el histórico del alumno —cincuenta preguntas— y comparar cada
        // candidata contra las cincuenta por embeddings sería caro sin aportar nada: el
        // histórico ya lo cubre la búsqueda en Qdrant. Aquí solo interesan las de este lote,
        // que son las que Qdrant todavía no puede ver.
        List<String> enunciadosDelLote = new ArrayList<>();

        int attempts = 0;
        int targetCantidad = controlDeCalidad.cantidadAGenerar(cantidad);

        Object finalPreguntasObj = null;
        Map<String, Object> baseMap = new LinkedHashMap<>();

        while (finalPreguntas.size() < targetCantidad && attempts < 3) {
            attempts++;
            int needed = targetCantidad - finalPreguntas.size();

            String preguntasJson = generarPreguntasConRAG(contextoRAG, tipoPregunta, nivelBloom, dificultad, tecnica, needed, avoidList, audiencia, consumo);
            Object parsed = parsearPreguntas(preguntasJson);

            if (parsed instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> map = (Map<String, Object>) parsed;
                if (baseMap.isEmpty()) {
                    baseMap.putAll(map);
                }

                Object listObj = map.get("preguntas");
                if (listObj instanceof List) {
                    @SuppressWarnings("unchecked")
                    List<Object> list = (List<Object>) listObj;
                    for (Object p : list) {
                        if (p instanceof Map) {
                            @SuppressWarnings("unchecked")
                            Map<String, Object> pregunta = (Map<String, Object>) p;
                            String enunciado = (String) pregunta.get("enunciado");
                            if (enunciado != null && !enunciado.trim().isEmpty()) {
                                if (finalPreguntas.size() < targetCantidad) {
                                    if (EnunciadoGuard.contieneReferenciaEstructural(enunciado)) {
                                        log.warn("[GUARDIA-ENUNCIADO] Pregunta rechazada por referencia estructural al documento: {}", enunciado);
                                        registrarGuardiaEnunciado(usuarioId, enunciado);
                                    } else if (!avoidList.contains(enunciado)
                                            && !preguntaDedupService.esPreguntaSimilar(enunciado, usuarioId, avoidList)
                                            // Contra las preguntas de ESTE MISMO lote, que aún no
                                            // están indexadas en Qdrant y por tanto el filtro
                                            // anterior no puede ver. Sin esto, dos reformulaciones
                                            // generadas en la misma llamada llegaban ambas al
                                            // alumno: el caso más probable de todos, porque al
                                            // pedir cinco preguntas sobre un mismo fragmento la
                                            // tendencia natural es que dos se parezcan.
                                            && !preguntaDedupService.repiteAlgunaDelLote(enunciado, enunciadosDelLote)) {
                                        finalPreguntas.add(p);
                                        avoidList.add(enunciado);
                                        enunciadosDelLote.add(enunciado);
                                        registrarCalidadTextual(enunciado, usuarioId);
                                    } else {
                                        log.warn("[DEDUP-ORCHESTRATOR] Pregunta rechazada por similitud o duplicado exacto: {}", enunciado);
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                finalPreguntasObj = parsed;
            }
        }

        // Fallback si tras 3 intentos no se completaron preguntas
        if (finalPreguntas.size() < targetCantidad && attempts >= 3) {
            int needed = targetCantidad - finalPreguntas.size();
            log.warn("[DEDUP-ORCHESTRATOR] Fallback de deduplicación: generando {} pregunta(s) restante(s) sin restricciones vectoriales.", needed);
            String preguntasJson = generarPreguntasConRAG(contextoRAG, tipoPregunta, nivelBloom, "INTERMEDIO", tecnica, needed, java.util.List.of(), audiencia, consumo);
            Object parsed = parsearPreguntas(preguntasJson);
            if (parsed instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> map = (Map<String, Object>) parsed;
                if (baseMap.isEmpty()) {
                    baseMap.putAll(map);
                }
                Object listObj = map.get("preguntas");
                if (listObj instanceof List) {
                    @SuppressWarnings("unchecked")
                    List<Object> list = (List<Object>) listObj;
                    for (Object p : list) {
                        if (p instanceof Map) {
                            @SuppressWarnings("unchecked")
                            Map<String, Object> pregunta = (Map<String, Object>) p;
                            String enunciado = (String) pregunta.get("enunciado");
                            // Incluso en el fallback se aplica la guardia: es preferible entregar
                            // una pregunta menos que una que delate al alumno la existencia de un
                            // "punto 3" o "sección 2" que no puede ver en pantalla.
                            if (enunciado != null && EnunciadoGuard.contieneReferenciaEstructural(enunciado)) {
                                log.warn("[GUARDIA-ENUNCIADO] Pregunta de fallback rechazada por referencia estructural: {}", enunciado);
                                registrarGuardiaEnunciado(usuarioId, enunciado);
                                continue;
                            }
                        }
                        finalPreguntas.add(p);
                    }
                }
            } else {
                finalPreguntasObj = parsed;
            }
        }

        if (finalPreguntasObj == null || finalPreguntasObj instanceof Map) {
            baseMap.put("preguntas", finalPreguntas);
            finalPreguntasObj = baseMap;
        }

        // Control de calidad antes de que la evaluacion salga hacia el alumno: comite de tres
        // criticos en lote, correccion de estilo de lo que solo falla en forma y orden por
        // calidad. Va aqui y no en SpikeService porque la evaluacion adaptativa y la prueba de
        // ubicacion se generan por esta tuberia, no por aquella: sin este enganche el comite
        // revisaria la practica por modos pero no el nucleo del sistema. Apagado por defecto.
        if (topeRevisionMs > 0) {
            controlDeCalidad.aplicar(finalPreguntas, tipoPregunta, contextoRAG, nivelBloom, audiencia, topeRevisionMs);
        } else {
            controlDeCalidad.aplicar(finalPreguntas, tipoPregunta, contextoRAG, nivelBloom, audiencia);
        }
        while (finalPreguntas.size() > cantidad) finalPreguntas.remove(finalPreguntas.size() - 1);
        // Si el modelo devolvio un arreglo suelto, lo revisado es la lista, no el arreglo original.
        if (finalPreguntasObj instanceof List) finalPreguntasObj = finalPreguntas;

        // Se compara con lo que realmente se pidio: Crear en un tipo cerrado se pide como Evaluar.
        registrarConformidadBloom(baseMap, com.example.tallerintegrador.service.ia.PromptTemplateService
                .nivelParaElTipo(tipoPregunta, nivelBloom), finalPreguntas.size(), usuarioId);

        long latenciaTotal = System.currentTimeMillis() - inicio;

        Object preguntasObj = finalPreguntasObj;
        if ("VISUAL_QUIZ".equals(tipoPregunta) && preguntasObj instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) preguntasObj;
            Object listObj = map.get("preguntas");
            if (listObj instanceof List) {
                @SuppressWarnings("unchecked")
                List<Object> list = (List<Object>) listObj;
                for (Object p : list) {
                    if (p instanceof Map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> pregunta = (Map<String, Object>) p;
                        String promptImg = (String) pregunta.get("prompt_imagen");
                        String enunciadoImg = (String) pregunta.get("enunciado");
                        if (promptImg != null && !promptImg.trim().isEmpty()) {
                            try {
                                log.info("[ORCHESTRATOR-IMAGE] Generando imagen para prompt: {}", promptImg);
                                String base64 = geminiService.generarImagenConImagen3(promptImg);

                                // Cierre del lazo generador-crítico: la imagen se genera y se
                                // verifica contra el enunciado que la referencia. Si no coincide,
                                // se regenera UNA vez con el motivo del rechazo incorporado al
                                // prompt antes de aceptarla igualmente.
                                ImagenValidadorAgent.Veredicto veredicto =
                                        imagenValidadorAgent.validar(promptImg, enunciadoImg, base64, usuarioId);

                                if (!veredicto.valida()) {
                                    log.warn("[ORCHESTRATOR-IMAGE] Imagen rechazada por el validador ({}). Regenerando una vez.",
                                            veredicto.motivo());
                                    String promptCorregido = promptImg +
                                            " IMPORTANT CORRECTION: the previous attempt failed because: " + veredicto.motivo() +
                                            ". Fix this specific issue.";
                                    base64 = geminiService.generarImagenConImagen3(promptCorregido);
                                    veredicto = imagenValidadorAgent.validar(promptCorregido, enunciadoImg, base64, usuarioId);
                                }

                                pregunta.put("base64_imagen", base64);
                                pregunta.put("imagen_validada", veredicto.valida());
                                if (!veredicto.valida()) {
                                    pregunta.put("motivo_imagen_no_validada", veredicto.motivo());
                                }
                            } catch (Exception e) {
                                log.error("Error generating image in orchestrator: {}", e.getMessage());
                                pregunta.put("error_imagen", e.getMessage());
                            }
                        }
                    }
                }
            }
        }

        if ("VIDEO_EXPLICATIVO".equals(tipoPregunta) && preguntasObj instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) preguntasObj;
            Object leccionObj = map.get("leccion");
            if (leccionObj instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> leccion = (Map<String, Object>) leccionObj;
                Object diapositivasObj = leccion.get("diapositivas");
                if (diapositivasObj instanceof List) {
                    @SuppressWarnings("unchecked")
                    List<Object> diapositivas = (List<Object>) diapositivasObj;
                    for (Object slideObj : diapositivas) {
                        if (slideObj instanceof Map) {
                            @SuppressWarnings("unchecked")
                            Map<String, Object> slide = (Map<String, Object>) slideObj;
                            String promptImg = (String) slide.get("prompt_imagen");
                            if (promptImg != null && !promptImg.trim().isEmpty()) {
                                try {
                                    log.info("[ORCHESTRATOR-IMAGE-SLIDE] Generando imagen para diapositiva: {}", promptImg);
                                    String base64 = geminiService.generarImagenConImagen3(promptImg);
                                    slide.put("base64_imagen", base64);

                                    // Sin reintento aquí (serían hasta 6 llamadas extra por lección):
                                    // se valida y se etiqueta, no se regenera. El docente puede ver
                                    // en el panel de métricas qué proporción de diapositivas quedó
                                    // sin validar en vez de asumir que todas son correctas.
                                    String contextoSlide = String.valueOf(slide.get("titulo")) + ". " +
                                            String.valueOf(slide.get("narracion"));
                                    ImagenValidadorAgent.Veredicto veredicto =
                                            imagenValidadorAgent.validar(promptImg, contextoSlide, base64, usuarioId);
                                    slide.put("imagen_validada", veredicto.valida());
                                    if (!veredicto.valida()) {
                                        slide.put("motivo_imagen_no_validada", veredicto.motivo());
                                    }
                                } catch (Exception e) {
                                    log.error("Error generating slide image in orchestrator: {}", e.getMessage());
                                    slide.put("error_imagen", e.getMessage());
                                }
                            }
                        }
                    }
                }
            }
        }

        // Ensamblar respuesta final
        Map<String, Object> resultado = new LinkedHashMap<>();
        resultado.put("tema",           tema);
        resultado.put("tipo_pregunta",  tipoPregunta);
        resultado.put("nivel_bloom",    nivelBloom);
        resultado.put("tecnica",        tecnica);
        resultado.put("chunks_usados",  chunks.size());
        resultado.put("contexto_rag",   contextoRAG.substring(0, Math.min(200, contextoRAG.length())) + "...");
        resultado.put("preguntas_json", preguntasObj);
        resultado.put("latencia_total_ms", latenciaTotal);
        resultado.put("metricas_rendimiento", Map.of("input_tokens", consumo[0], "output_tokens", consumo[1],
                "latencia_segundos", latenciaTotal / 1000.0));

        log.info("[ORCHESTRATOR] Evaluación generada en {}ms", latenciaTotal);
        return resultado;
    }

    // ===========================================================================
    // FASE 2: Evaluar respuestas del alumno con el AgentJudge
    // ===========================================================================

    /**
     * Evalúa las respuestas de un alumno usando el AgentJudge existente.
     * Ahora el Judge también puede enriquecerse con RAG si se desea.
     *
     * @param preguntasYRespuestas  Lista de mapas con keys: pregunta, respuestaEsperada, respuestaEstudiante, tipoPregunta
     */
    public Map<String, Object> evaluarRespuestas(List<Map<String, String>> preguntasYRespuestas) {
        log.info("[ORCHESTRATOR] → Delegando {} preguntas al AgentJudge", preguntasYRespuestas.size());

        int totalPreguntas = preguntasYRespuestas.size();
        List<Map<String, Object>> evaluaciones = preguntasYRespuestas.stream()
                .map(pyr -> agentJudgeAgent.evaluarRespuestaUnitaria(
                        pyr.get("pregunta"),
                        pyr.get("respuestaEsperada"),
                        pyr.get("respuestaEstudiante"),
                        totalPreguntas,
                        pyr.get("tipoPregunta")
                ))
                .toList();

        double puntajeTotal = evaluaciones.stream()
                .mapToDouble(e -> {
                    Object ev = e.get("evaluacion");
                    if (ev instanceof Map<?, ?> evMap) {
                        Object p = evMap.get("puntaje");
                        return p != null ? Double.parseDouble(p.toString()) : 0.0;
                    }
                    return 0.0;
                })
                .sum();

        Map<String, Object> reporte = new LinkedHashMap<>();
        reporte.put("total_preguntas",  totalPreguntas);
        reporte.put("puntaje_total",    Math.round(puntajeTotal * 100.0) / 100.0);
        reporte.put("puntaje_maximo",   20.0);
        reporte.put("nota_vigesimal",   Math.round(puntajeTotal * 100.0) / 100.0);
        reporte.put("evaluaciones",     evaluaciones);

        return reporte;
    }

    // ===========================================================================
    // Métodos internos del Orchestrator
    // ===========================================================================

    /**
     * Combina el contexto RAG con el prompt de Structured Output existente.
     * El texto que se le pasa al generador es: contexto recuperado + instrucciones.
     */
    private String generarPreguntasConRAG(
            String contextoRAG,
            String tipoPregunta,
            String nivelBloom,
            String dificultad,
            String tecnica,
            int    cantidad,
            List<String> preguntasEvitar,
            PerfilAudiencia audiencia,
            int[] consumo) {

        // Enriquecer el "texto" con el contexto RAG
        String textoParaGenerador = contextoRAG.isBlank()
                ? "[Sin contexto RAG disponible — genera según conocimiento general]"
                : contextoRAG;

        // Usa el PromptTemplateService ya existente (STRUCTURED_OUTPUT por defecto para RAG)
        String promptFinal = promptTemplateService.build(
                tecnica,
                tipoPregunta,
                nivelBloom,
                dificultad,
                textoParaGenerador,
                cantidad,
                preguntasEvitar,
                audiencia
        );
        if (controlDeCalidad.enDosEtapas() && audiencia != null && audiencia.esConocido()) {
            promptFinal += com.example.tallerintegrador.service.spike.ControlDeCalidadReactivos.INSTRUCCION_PRIMERA_ETAPA;
        }
        String indicaciones = INDICACIONES.get();
        if (indicaciones != null && !indicaciones.isBlank()) promptFinal += "\n\n" + indicaciones;

        var respuesta = geminiService.askGeminiJson(promptFinal);
        try {
            var uso = respuesta.usageMetadata();
            consumo[0] += uso.flatMap(u -> u.promptTokenCount()).orElse(0);
            consumo[1] += uso.flatMap(u -> u.candidatesTokenCount()).orElse(0);
        } catch (RuntimeException e) {
            log.debug("[ORCHESTRATOR] Respuesta sin datos de consumo: {}", e.getMessage());
        }
        return respuesta.text();
    }

    /**
     * Registra la conformidad del nivel de Bloom DECLARADO por el generador frente al
     * solicitado.
     *
     * Importante para no sobreinterpretar el dato: esto mide autoconsistencia del modelo
     * (¿respetó la etiqueta que se le pidió?), no validez cognitiva del reactivo. La
     * conformidad real exige etiquetado humano sobre un conjunto de referencia; esta serie
     * es el denominador barato que se puede recoger de forma continua en producción.
     */
    private void registrarConformidadBloom(Map<String, Object> baseMap, String nivelSolicitado,
                                           int cantidadPreguntas, Long usuarioId) {
        if (cantidadPreguntas <= 0) return;
        try {
            String declarado = null;
            Object bloomObj = baseMap.get("evaluacion_bloom");
            if (bloomObj instanceof Map<?, ?> bloomMap) {
                Object nivel = bloomMap.get("nivel_bloom");
                declarado = nivel != null ? nivel.toString().trim() : null;
            }
            boolean conforme = declarado != null && nivelSolicitado != null
                    && declarado.equalsIgnoreCase(nivelSolicitado.trim());

            for (int i = 0; i < cantidadPreguntas; i++) {
                EventoMetricaIA evento = EventoMetricaIA.de(
                        TipoEventoIA.GENERACION_PREGUNTA,
                        declarado == null ? "SIN_ETIQUETA_BLOOM" : (conforme ? "CONFORME" : "NO_CONFORME"));
                evento.setUsuarioId(usuarioId);
                evento.setNivelBloom(declarado);
                evento.setDetalle("solicitado=" + nivelSolicitado + ", declarado=" + declarado);
                telemetriaIAService.registrar(evento);
            }
        } catch (Exception e) {
            log.warn("[ORCHESTRATOR] No se pudo registrar la conformidad Bloom: {}", e.getMessage());
        }
    }

    /**
     * Legibilidad de Fernández-Huerta y TTR (Type-Token Ratio) ya existían en el proyecto
     * — MetricasEstandarizadasService — pero solo se usaban en el endpoint de comparación
     * de técnicas (Spike), nunca en la generación real que llega al alumno. Es la
     * respuesta concreta a "¿cómo sé si una pregunta generada es buena?": no reemplazan el
     * juicio pedagógico, pero un enunciado con legibilidad extremadamente baja o un TTR
     * anómalo es una señal barata y automática de que vale la pena revisarlo.
     */
    private void registrarCalidadTextual(String enunciado, Long usuarioId) {
        try {
            double legibilidad = metricasEstandarizadasService.calcularLecturabilidad(enunciado);
            double ttr = metricasEstandarizadasService.calcularTTR(enunciado);

            EventoMetricaIA evento = EventoMetricaIA.de(TipoEventoIA.GENERACION_PREGUNTA, "CALIDAD_TEXTUAL");
            evento.setUsuarioId(usuarioId);
            evento.setValor(legibilidad);
            evento.setDetalle("ttr=" + ttr);
            telemetriaIAService.registrar(evento);
        } catch (Exception e) {
            log.warn("[ORCHESTRATOR] No se pudo calcular calidad textual: {}", e.getMessage());
        }
    }

    private void registrarGuardiaEnunciado(Long usuarioId, String enunciado) {
        EventoMetricaIA evento = EventoMetricaIA.de(TipoEventoIA.GUARDIA_ENUNCIADO, "REFERENCIA_ESTRUCTURAL");
        evento.setUsuarioId(usuarioId);
        evento.setDetalle(enunciado.length() > 200 ? enunciado.substring(0, 200) : enunciado);
        telemetriaIAService.registrar(evento);
    }

    private Object parsearPreguntas(String rawJson) {
        try {
            String clean = JsonParsingUtils.cleanJsonString(rawJson);
            return mapper.readValue(clean, new TypeReference<Map<String, Object>>() {});
        } catch (Exception ex) {
            log.warn("[ORCHESTRATOR] No se pudo parsear JSON de preguntas: {}", ex.getMessage());
            return rawJson;
        }
    }
}