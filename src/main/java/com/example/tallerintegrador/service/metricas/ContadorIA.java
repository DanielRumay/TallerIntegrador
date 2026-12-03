package com.example.tallerintegrador.service.metricas;

import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Cuenta todas las llamadas a la IA y sus tokens, vengan del SDK de Gemini o de LangChain4j.
 *
 * Es la base para estimar la huella de carbono del sistema (ver HuellaCarbonoService). La
 * telemetría anterior solo registraba la generación de preguntas y el juez; el verificador, el
 * resolvedor, el redactor, el mapa y las hojas quedaban fuera, y el costo informado era un límite
 * inferior. Contadores estáticos a propósito: se llaman desde el cliente HTTP de Gemini y desde los
 * modelos de LangChain4j, que no son beans con los que se pueda inyectar nada.
 */
public final class ContadorIA {

    private ContadorIA() {}

    static final AtomicLong LLAMADAS = new AtomicLong();
    static final AtomicLong TOKENS_ENTRADA = new AtomicLong();
    static final AtomicLong TOKENS_SALIDA = new AtomicLong();
    static final AtomicLong IMAGENES = new AtomicLong();

    /** Llamadas, tokens de entrada y de salida por modelo: cada modelo tiene su tarifa. */
    static final java.util.concurrent.ConcurrentHashMap<String, long[]> POR_MODELO = new java.util.concurrent.ConcurrentHashMap<>();

    public static void registrar(long entrada, long salida) {
        registrar(null, entrada, salida);
    }

    public static void registrar(String modelo, long entrada, long salida) {
        LLAMADAS.incrementAndGet();
        TOKENS_ENTRADA.addAndGet(Math.max(0, entrada));
        TOKENS_SALIDA.addAndGet(Math.max(0, salida));
        long[] t = POR_MODELO.computeIfAbsent(modelo == null || modelo.isBlank() ? "desconocido" : modelo, k -> new long[3]);
        synchronized (t) {
            t[0]++;
            t[1] += Math.max(0, entrada);
            t[2] += Math.max(0, salida);
        }
    }

    public static void registrarImagen() {
        IMAGENES.incrementAndGet();
    }

    /** {modelo: {llamadas, tokensEntrada, tokensSalida}} desde que arrancó el servidor. */
    public static java.util.Map<String, java.util.Map<String, Long>> porModelo() {
        java.util.Map<String, java.util.Map<String, Long>> salida = new java.util.TreeMap<>();
        POR_MODELO.forEach((m, t) -> {
            synchronized (t) {
                salida.put(m, java.util.Map.of("llamadas", t[0], "tokensEntrada", t[1], "tokensSalida", t[2]));
            }
        });
        return salida;
    }

    /** Para las respuestas del SDK de Gemini: cualquier objeto con usageMetadata(). */
    public static void registrarRespuesta(Object respuesta) {
        long entrada = 0, salida = 0;
        String modelo = null;
        if (respuesta instanceof com.google.genai.types.GenerateContentResponse r) {
            try {
                var uso = r.usageMetadata();
                entrada = uso.flatMap(u -> u.promptTokenCount()).orElse(0);
                // La salida incluye el razonamiento: se cobra igual que el texto.
                salida = uso.flatMap(u -> u.candidatesTokenCount()).orElse(0) + uso.flatMap(u -> u.thoughtsTokenCount()).orElse(0);
                modelo = r.modelVersion().orElse(null);
            } catch (RuntimeException ignorada) {
                // sin datos de consumo: se cuenta la llamada igual
            }
        } else if (respuesta instanceof com.google.genai.types.EmbedContentResponse) {
            // La respuesta del embedding no trae el modelo ni los tokens; su tarifa es mínima.
            modelo = "gemini-embedding-001";
        } else if (respuesta != null) {
            modelo = "flujo (tokens al cerrar)";
        }
        registrar(modelo, entrada, salida);
    }

    /** Escucha para los modelos de LangChain4j. */
    public static final ChatModelListener ESCUCHA = new ChatModelListener() {
        /** Antes de cada llamada: con IA_LIMITE_RPM espera su turno (ver LimiteDeLlamadas). */
        @Override
        public void onRequest(dev.langchain4j.model.chat.listener.ChatModelRequestContext contexto) {
            LimiteDeLlamadas.esperarTurno();
        }

        @Override
        public void onResponse(ChatModelResponseContext contexto) {
            var uso = contexto.chatResponse() == null ? null : contexto.chatResponse().tokenUsage();
            String modelo = null;
            try {
                modelo = contexto.chatResponse() == null ? null : contexto.chatResponse().modelName();
                if (modelo == null && contexto.chatRequest() != null && contexto.chatRequest().parameters() != null) {
                    modelo = contexto.chatRequest().parameters().modelName();
                }
            } catch (RuntimeException ignorada) {
                // sin nombre de modelo: se cuenta como desconocido
            }
            // outputTokenCount de LangChain4j no incluye el razonamiento ("thoughts"), que Gemini
            // cobra como salida. El total sí lo incluye: salida real = total - entrada.
            if (uso != null && uso.totalTokenCount() != null && uso.inputTokenCount() != null
                    && uso.totalTokenCount() - uso.inputTokenCount() > (uso.outputTokenCount() == null ? 0 : uso.outputTokenCount())) {
                registrar(modelo, uso.inputTokenCount(), uso.totalTokenCount() - uso.inputTokenCount());
                return;
            }
            registrar(modelo, uso == null || uso.inputTokenCount() == null ? 0 : uso.inputTokenCount(),
                    uso == null || uso.outputTokenCount() == null ? 0 : uso.outputTokenCount());
        }
    };

    public record Totales(long llamadas, long tokensEntrada, long tokensSalida, long imagenes) {}

    public static Totales totales() {
        return new Totales(LLAMADAS.get(), TOKENS_ENTRADA.get(), TOKENS_SALIDA.get(), IMAGENES.get());
    }
}
