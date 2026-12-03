package com.example.tallerintegrador.service.ia;

import com.example.tallerintegrador.repository.UserRepository;
import com.google.genai.Client;
import com.google.genai.types.Content;
import com.google.genai.types.GenerateContentConfig;
import com.google.genai.types.GenerateContentResponse;
import com.google.genai.types.Part;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import com.example.tallerintegrador.exception.IaNoDisponibleException;
import org.springframework.beans.factory.annotation.Value;

import java.util.ArrayList;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class GeminiService {

    private final Client client;
    private final UserRepository userRepository;

    @Value("${langchain4j.google-ai-gemini.chat-model.model-name:gemini-3.1-flash-lite}")
    private String primaryModel;

    @Value("${gemini.chat-model.fallback-name:gemini-3.5-flash-lite}")
    private String fallbackModel;

    /** gemini-2.5-flash-image se apaga el 15/3/2027; su reemplazo cuesta algo menos por imagen. */
    @Value("${app.ia.modelo.imagen:gemini-3.1-flash-lite-image}")
    private String modeloImagen;

    @Value("${app.gemini.simulado:false}")
    private boolean geminiSimulado;

    /**
     * Simula que la API de Gemini esta caida, para poder ensayar y demostrar el comportamiento
     * del sistema cuando el modelo no responde. No tiene nada que ver con app.gemini.simulado,
     * que hace lo contrario: devolver respuestas falsas pero exitosas.
     */
    /** Mismo tope que el resto de llamadas de IA. Ver getEmbeddings. */
    @Value("${app.ia.tiempo-limite-segundos:30}")
    private int tiempoLimiteSegundos;

    @Value("${app.gemini.caida-simulada:false}")
    private boolean caidaSimulada;

    /** Corta la llamada antes de salir a la red cuando se esta simulando la caida. */
    private void abortarSiCaidaSimulada() {
        if (caidaSimulada) {
            log.warn("[IA] Caida simulada activa (app.gemini.caida-simulada): no se llama a Gemini.");
            throw new IaNoDisponibleException("Caida de Gemini simulada por configuracion.");
        }
    }

    /**
     * Ejecuta una llamada al cliente de Gemini con tope de espera.
     *
     * POR QUE ES OBLIGATORIO. El cliente de google-genai se construye sin opciones de HTTP, asi
     * que una llamada puede esperar indefinidamente. Cada una ocupa un hilo de Tomcat mientras
     * espera; con el pool pequeno, unas pocas colgadas dejan la aplicacion sin responder a NADA
     * sin que el contenedor se caiga. Paso en produccion el 30/09/2026: cuatro embeddings sin
     * completar y el servicio mudo durante horas.
     *
     * Se ejecuta en otro hilo a proposito: si expira, el hilo que llamaba queda LIBRE aunque la
     * peticion remota siga colgada en su propio hilo, que es lo que rompe la cadena.
     */
    private <T> T conTopeDeEspera(java.util.function.Supplier<T> llamada, String queSeIntentaba) {
        try {
            T resultado = java.util.concurrent.CompletableFuture.supplyAsync(llamada, com.example.tallerintegrador.seguridad.HilosDeEspera.EJECUTOR)
                    .get(tiempoLimiteSegundos, java.util.concurrent.TimeUnit.SECONDS);
            // Toda llamada del SDK pasa por aquí: se cuenta para estimar la huella (ContadorIA).
            com.example.tallerintegrador.service.metricas.ContadorIA.registrarRespuesta(resultado);
            return resultado;
        } catch (java.util.concurrent.TimeoutException e) {
            throw new IaNoDisponibleException(
                    "Gemini no respondio en " + tiempoLimiteSegundos + " s al " + queSeIntentaba + ".");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IaNoDisponibleException("Llamada a Gemini interrumpida al " + queSeIntentaba + ".");
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable causa = e.getCause() == null ? e : e.getCause();
            if (causa instanceof RuntimeException re) throw re;
            throw new RuntimeException(causa);
        }
    }

    private GenerateContentResponse generateWithRetryAndFallback(String model, Object contents) {
        return generateWithRetryAndFallback(model, contents, null);
    }

    private GenerateContentResponse generateWithRetryAndFallback(String model, Object contents, GenerateContentConfig config) {
        abortarSiCaidaSimulada();
        int maxAttempts = 3;
        Exception lastException = null;
        
        List<String> modelsToTry = new ArrayList<>();
        modelsToTry.add(model);
        if (!fallbackModel.equals(model)) {
            modelsToTry.add(fallbackModel);
        }
        
        for (String currentModel : modelsToTry) {
            for (int attempt = 1; attempt <= maxAttempts; attempt++) {
                try {
                    log.info("Llamando a Gemini usando modelo={}, intento {}/{}", currentModel, attempt, maxAttempts);
                    com.example.tallerintegrador.service.metricas.LimiteDeLlamadas.esperarTurno();
                    if (contents instanceof String prompt) {
                        return conTopeDeEspera(
                                () -> client.models.generateContent(currentModel, prompt, config),
                                "generar contenido");
                    } else if (contents instanceof Content content) {
                        return conTopeDeEspera(
                                () -> client.models.generateContent(currentModel, content, config),
                                "generar contenido");
                    }
                } catch (Exception e) {
                    lastException = e;
                    log.warn("Error con modelo {} en intento {}/{}: {}. {}", currentModel, attempt, maxAttempts, e.getClass().getName(), e.getMessage());
                    if (attempt < maxAttempts) {
                        try {
                            Thread.sleep(1000L * attempt);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                        }
                    }
                }
            }
        }
        throw new IaNoDisponibleException("Fallo total de la API de Gemini tras intentar con varios modelos y reintentos. Último error: " + (lastException != null ? lastException.getMessage() : "desconocido"), lastException);
    }

    private Iterable<GenerateContentResponse> generateStreamWithFallback(Object contents) throws Exception {
        abortarSiCaidaSimulada();
        try {
            return callStreamApi(primaryModel, contents);
        } catch (Exception e) {
            log.warn("Error streaming con modelo primario {}, intentando fallback {}", primaryModel, fallbackModel, e);
            return callStreamApi(fallbackModel, contents);
        }
    }

    private Iterable<GenerateContentResponse> callStreamApi(String model, Object contents) throws Exception {
        if (contents instanceof String prompt) {
            return conTopeDeEspera(
                    () -> client.models.generateContentStream(model, prompt, null),
                    "abrir el flujo de generacion");
        } else if (contents instanceof Content content) {
            return conTopeDeEspera(
                    () -> client.models.generateContentStream(model, content, null),
                    "abrir el flujo de generacion");
        }
        throw new IllegalArgumentException("Contenido no soportado para stream");
    }

    public GenerateContentResponse askGemini(String prompt) {
        abortarSiCaidaSimulada();
        // La anonimización se ejecuta ANTES de bifurcar hacia el simulador. De lo contrario
        // las pruebas de carga no medirían el coste real de este filtro (RNF7), que sí paga
        // producción, y el P95 reportado quedaría artificialmente bajo.
        prompt = anonymizePrompt(prompt);

        if (geminiSimulado) {
            log.info("🤖 MOCK GEMINI ACTIVE (askGemini): Generando respuesta simulada.");
            String mockText;
            if (prompt.contains("subtemas") || prompt.contains("subtema")) {
                mockText = "[\"Definición de Sujeto\", \"Estructura del Sujeto\", \"Núcleo y Modificadores\"]";
            } else if (prompt.contains("profesor") || prompt.contains("rúbrica") || prompt.contains("Juez") || prompt.contains("JUEZ")) {
                mockText = "[{\"id_alumno\": \"Alumno 1\", \"nota\": 4.0, \"justificacion\": \"Respuesta correcta y detallada.\"}, {\"id_alumno\": \"Alumno 2\", \"nota\": 2.0, \"justificacion\": \"Respuesta incompleta.\"}]";
            } else {
                // Generación de reactivos (UNIVERSAL_SCHEMA)
                mockText = "{\\\"preguntas\\\": [{\\\"enunciado\\\": \\\"Identifique cuál es la tesis principal del texto sobre el sujeto.\\\", \\\"opciones_o_respuesta\\\": [\\\"A) El sujeto es el elemento central\\\", \\\"B) El predicado es el elemento central\\\"], \\\"respuesta_correcta\\\": \\\"A) El sujeto es el elemento central\\\", \\\"justificacion_pregunta\\\": \\\"El texto define al sujeto como núcleo de la acción.\\\", \\\"prompt_imagen\\\": \\\"\\\"}]}";
            }
            String responseJson = "{\"candidates\": [{\"content\": {\"parts\": [{\"text\": \"" + mockText + "\"}]}}], \"usageMetadata\": {\"promptTokenCount\": 10, \"candidatesTokenCount\": 20, \"totalTokenCount\": 30}}";
            return GenerateContentResponse.fromJson(responseJson);
        }
        return generateWithRetryAndFallback(primaryModel, prompt);
    }

    /**
     * Como askGemini, pero pide al modelo una respuesta en JSON (modo JSON de Gemini). Sin él, el
     * generador de preguntas devolvió tres veces (corridas C5, C6 y C7) una lista con una coma
     * sobrante al final y se perdió el lote entero.
     */
    public GenerateContentResponse askGeminiJson(String prompt) {
        if (geminiSimulado) return askGemini(prompt);
        abortarSiCaidaSimulada();
        return generateWithRetryAndFallback(primaryModel, anonymizePrompt(prompt),
                GenerateContentConfig.builder().responseMimeType("application/json").build());
    }

    public Iterable<GenerateContentResponse> askGeminiStream(String prompt) {
        abortarSiCaidaSimulada();
        if (geminiSimulado) {
            log.info("🤖 MOCK GEMINI STREAM ACTIVE (askGeminiStream)");
            String mockText = "Generando preguntas en stream mock...";
            if (prompt.contains("UNIVERSAL_SCHEMA") || prompt.contains("REACTIVO") || prompt.contains("pregunta") || prompt.contains("Sujeto")) {
                mockText = "{\"preguntas\": [{\"enunciado\": \"Identifique la tesis del texto en stream.\", \"opciones_o_respuesta\": [\"A) Opción A\", \"B) Opción B\"], \"respuesta_correcta\": \"A) Opción A\", \"justificacion_pregunta\": \"Justificación\"}]}";
            }
            String responseJson = "{\"candidates\": [{\"content\": {\"parts\": [{\"text\": \"" + mockText.replace("\"", "\\\"") + "\"}]}}]}";
            return List.of(GenerateContentResponse.fromJson(responseJson));
        }
        try {
            return generateStreamWithFallback(anonymizePrompt(prompt));
        } catch (Exception e) {
            throw new RuntimeException("Error al iniciar stream con Gemini", e);
        }
    }

    public GenerateContentResponse askGeminiWithPdfs(String prompt, List<MultipartFile> pdfs) throws Exception {
        if (geminiSimulado) {
            log.info("🤖 MOCK GEMINI ACTIVE (askGeminiWithPdfs)");
            return askGemini(prompt);
        }
        List<Part> parts = new ArrayList<>();
        for (MultipartFile pdf : pdfs) {
            parts.add(Part.fromBytes(pdf.getBytes(), "application/pdf"));
        }
        parts.add(Part.fromText(anonymizePrompt(prompt)));

        Content content = Content.fromParts(parts.toArray(new Part[0]));
        return generateWithRetryAndFallback(primaryModel, content);
    }

    public List<Float> getEmbeddings(String text) {
        abortarSiCaidaSimulada();
        if (geminiSimulado) {
            log.info("🤖 MOCK GEMINI EMBEDDINGS ACTIVE (getEmbeddings)");
            List<Float> mockVector = new ArrayList<>();
            for (int i = 0; i < 3072; i++) {
                mockVector.add(0.0f);
            }
            return mockVector;
        }
        try {
            // TOPE DE ESPERA OBLIGATORIO. El cliente de google-genai se crea sin opciones de
            // HTTP, asi que una llamada puede quedarse esperando indefinidamente. Con
            // SERVER_TOMCAT_THREADS_MAX=10, cuatro embeddings colgados agotan el pool y la
            // aplicacion deja de responder a TODO sin haberse caido: el contenedor sigue vivo
            // y el navegador se queda en "pending". Paso real en produccion el 30/09/2026.
            //
            // Se ejecuta en otro hilo para poder abandonarlo: si expira, el hilo de Tomcat
            // queda libre aunque la llamada remota siga colgada en su propio hilo.
            var response = conTopeDeEspera(
                    () -> client.models.embedContent("gemini-embedding-001", text, null),
                    "generar el embedding");

            if (response.embeddings() != null && response.embeddings().isPresent()) {
                var listaEmbeddings = response.embeddings().get();

                if (!listaEmbeddings.isEmpty()) {
                    var valoresOptional = listaEmbeddings.get(0).values();

                    if (valoresOptional != null && valoresOptional.isPresent()) {
                        return valoresOptional.get(); // Todo perfecto, devuelve los 3072 números
                    }
                }
            }

            throw new RuntimeException("La API respondió, pero no devolvió vectores para: '" + text + "'");

        } catch (Exception e) {
            throw new RuntimeException("Fallo crítico conectando con Gemini Embeddings: " + e.getMessage(), e);
        }
    }

    public Iterable<GenerateContentResponse> askGeminiStreamWithPdfs(
            String prompt, List<MultipartFile> pdfs) throws Exception {

        List<Part> parts = new ArrayList<>();
        for (MultipartFile pdf : pdfs) {
            parts.add(Part.fromBytes(pdf.getBytes(), "application/pdf"));
        }
        parts.add(Part.fromText(anonymizePrompt(prompt)));

        Content content = Content.fromParts(parts.toArray(new Part[0]));
        return generateStreamWithFallback(content);
    }

    public Iterable<GenerateContentResponse> askGeminiStreamWithAudio(
            String prompt, MultipartFile audio) throws Exception {

        List<Part> parts = new ArrayList<>();
        String mimeType = audio.getContentType() != null ? audio.getContentType() : "audio/webm";
        parts.add(Part.fromBytes(audio.getBytes(), mimeType));
        parts.add(Part.fromText(anonymizePrompt(prompt)));

        Content content = Content.fromParts(parts.toArray(new Part[0]));
        return generateStreamWithFallback(content);
    }

    /**
     * Llamada multimodal texto+imagen para tareas de verificación (ej. comprobar que una
     * imagen generada corresponde al enunciado que la referencia). Reutiliza el mismo
     * modelo de texto principal, que acepta entrada de imagen como cualquier chat de Gemini.
     */
    private static final String PROMPT_TRANSCRIPCION = """
            Transcribe literalmente, en español, lo que dice la persona en este audio.
            Devuelve SOLO la transcripción: sin comillas, sin comentarios, sin corregir la
            gramática ni completar lo que no se entienda.
            Si no hay voz o no se entiende nada, devuelve exactamente: [INAUDIBLE]
            """;

    /**
     * Transcripción literal de una respuesta hablada. Devuelve null si no hay voz reconocible
     * o si la llamada falla: quien la usa debe tratarla como un dato opcional.
     */
    public String transcribirAudio(byte[] audio, String mimeType) {
        if (geminiSimulado || audio == null || audio.length == 0) return null;
        try {
            List<Part> parts = new ArrayList<>();
            parts.add(Part.fromBytes(audio, mimeType != null ? mimeType : "audio/webm"));
            parts.add(Part.fromText(PROMPT_TRANSCRIPCION));
            Content content = Content.fromParts(parts.toArray(new Part[0]));
            String texto = generateWithRetryAndFallback(primaryModel, content).text();
            if (texto == null) return null;
            texto = texto.strip();
            return texto.isEmpty() || texto.contains("[INAUDIBLE]") ? null : texto;
        } catch (Exception e) {
            log.warn("[TRANSCRIPCION] No se pudo transcribir el audio: {}", e.getMessage());
            return null;
        }
    }

    public GenerateContentResponse askGeminiConImagen(String promptTexto, byte[] imagenBytes, String mimeType) {
        if (geminiSimulado) {
            log.info("🤖 MOCK GEMINI ACTIVE (askGeminiConImagen): validación simulada como válida.");
            String responseJson = "{\"candidates\": [{\"content\": {\"parts\": [{\"text\": \"" +
                    "{\\\"valida\\\": true, \\\"motivo\\\": \\\"Simulado\\\"}\"}]}}]}";
            return GenerateContentResponse.fromJson(responseJson);
        }
        List<Part> parts = new ArrayList<>();
        parts.add(Part.fromBytes(imagenBytes, mimeType != null ? mimeType : "image/png"));
        parts.add(Part.fromText(promptTexto));
        Content content = Content.fromParts(parts.toArray(new Part[0]));
        return generateWithRetryAndFallback(primaryModel, content);
    }

    /** Varias imágenes en una sola llamada: para elegir entre candidatas sin pagar una llamada por cada una. */
    public GenerateContentResponse askGeminiConImagenes(String promptTexto, List<byte[]> imagenes, String mimeType) {
        if (geminiSimulado) {
            String responseJson = "{\"candidates\": [{\"content\": {\"parts\": [{\"text\": \"" +
                    "{\\\"elegida\\\": 1, \\\"motivo\\\": \\\"Simulado\\\"}\"}]}}]}";
            return GenerateContentResponse.fromJson(responseJson);
        }
        List<Part> parts = new ArrayList<>();
        for (int i = 0; i < imagenes.size(); i++) {
            parts.add(Part.fromText("IMAGEN " + (i + 1) + ":"));
            parts.add(Part.fromBytes(imagenes.get(i), mimeType != null ? mimeType : "image/jpeg"));
        }
        parts.add(Part.fromText(promptTexto));
        Content content = Content.fromParts(parts.toArray(new Part[0]));
        return generateWithRetryAndFallback(primaryModel, content);
    }

    public String generarImagenConImagen3(String promptText) {
        abortarSiCaidaSimulada();
        int maxAttempts = 3;
        Exception lastException = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                log.info("Llamando a Gemini Image usando {}, intento {}/{}", modeloImagen, attempt, maxAttempts);
                var response = conTopeDeEspera(
                        () -> client.models.generateContent(modeloImagen, anonymizePrompt(promptText), null),
                        "generar la imagen");
                if (response.candidates() != null && response.candidates().isPresent()) {
                    var list = response.candidates().get();
                    if (!list.isEmpty()) {
                        var candidate = list.get(0);
                        var content = candidate.content();
                        if (content != null && content.isPresent()) {
                            var parts = content.get().parts();
                            if (parts != null && parts.isPresent()) {
                                for (var part : parts.get()) {
                                    if (part.inlineData() != null && part.inlineData().isPresent()) {
                                        var blob = part.inlineData().get();
                                        byte[] dataBytes = blob.data().orElse(new byte[0]);
                                        com.example.tallerintegrador.service.metricas.ContadorIA.registrarImagen();
                                        return java.util.Base64.getEncoder().encodeToString(dataBytes);
                                    }
                                }
                            }
                        }
                    }
                }
                throw new RuntimeException("La API de Gemini no devolvió ninguna imagen.");
            } catch (Exception e) {
                lastException = e;
                log.warn("Fallo al generar imagen en intento {}/{}: {}", attempt, maxAttempts, e.getMessage());
                if (attempt < maxAttempts) {
                    try {
                        Thread.sleep(1500L * attempt);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        }
        log.error("[IMAGE-GENERATION] Fallo crítico al generar imagen con Gemini Image tras reintentos (cuota excedida o error API). Retornando fallback transparente. Error original: {}", lastException != null ? lastException.getMessage() : "desconocido");
        return "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=";
    }

    public Iterable<GenerateContentResponse> askGeminiStreamWithVideo(
            String prompt, MultipartFile video) throws Exception {

        List<Part> parts = new ArrayList<>();
        String mimeType = video.getContentType() != null ? video.getContentType() : "video/webm";
        parts.add(Part.fromBytes(video.getBytes(), mimeType));
        parts.add(Part.fromText(anonymizePrompt(prompt)));

        Content content = Content.fromParts(parts.toArray(new Part[0]));
        return generateStreamWithFallback(content);
    }

    /**
     * Filtro de anonimización previo al envío al LLM (RNF7).
     *
     * Alcance deliberadamente acotado al usuario de la sesión en curso. La versión anterior
     * recorría userRepository.findAll() en cada llamada y reemplazaba cada fragmento del
     * nombre de cada usuario del sistema, con dos consecuencias: un escaneo completo de la
     * tabla por prompt, y la corrupción del material didáctico cuando un nombre propio
     * coincide con vocabulario común (una alumna "Rosa Flores" borraba "rosa" y "flores"
     * de cualquier texto de Lenguaje o Ciencias).
     */
    private String anonymizePrompt(String prompt) {
        if (prompt == null || prompt.isBlank()) {
            return prompt;
        }
        String nombre = null;
        try {
            String correo = correoDeLaSesion();
            if (correo != null) {
                nombre = userRepository.findByCorreo(correo).map(u -> u.getNombre()).orElse(null);
            }
        } catch (Exception e) {
            log.warn("Error at prompt anonymization: {}", e.getMessage());
        }
        // Misma regla que los servicios de LangChain4j (ChatModelAnonimizado).
        return AnonimizadorPrompts.anonimizar(prompt, nombre);
    }

    /** Correo del principal autenticado, o null fuera de un contexto de petición. */
    private String correoDeLaSesion() {
        var auth = org.springframework.security.core.context.SecurityContextHolder
                .getContext().getAuthentication();
        if (auth == null || auth.getName() == null || "anonymousUser".equals(auth.getName())) {
            return null;
        }
        return auth.getName();
    }
}