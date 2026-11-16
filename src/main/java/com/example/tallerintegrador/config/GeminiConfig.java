package com.example.tallerintegrador.config;

import com.google.genai.Client;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.googleai.GoogleAiGeminiChatModel;
import lombok.extern.slf4j.Slf4j;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.impl.conn.PoolingHttpClientConnectionManager;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.lang.reflect.Field;

@Slf4j
@Configuration
public class GeminiConfig {

    @Value("${langchain4j.google-ai-gemini.chat-model.api-key}")
    private String apiKey;

    @Value("${langchain4j.google-ai-gemini.chat-model.model-name:gemini-3.1-flash-lite}")
    private String modelName;

    @Value("${langchain4j.google-ai-gemini.chat-model.temperature:0.7}")
    private Double temperature;

    /** Llamadas simultáneas a Gemini que admite el cliente. */
    @Value("${app.ia.conexiones-simultaneas:64}")
    private int conexionesSimultaneas;

    /**
     * Cliente de Gemini con un pool de conexiones amplio.
     *
     * POR QUÉ. google-genai 1.0.0 arma por dentro un Apache HttpClient con la configuración por
     * defecto, que admite solo 2 conexiones simultáneas a un mismo servidor. Toda la generación
     * de preguntas pasa por este cliente, así que las charlas de un aula entera hacían fila detrás
     * de esas dos conexiones: en la medición, seis charlas simultáneas tardaron 89 segundos cada
     * una y con trece algunas no respondieron en cinco minutos. El SDK no permite configurar el
     * pool, así que se reemplaza el cliente interno. Si una versión futura cambia ese campo, se
     * avisa en el registro y se sigue con el cliente original.
     */
    @Bean
    public Client geminiClient() {
        Client cliente = new Client();
        try {
            Field campoApi = Client.class.getDeclaredField("apiClient");
            campoApi.setAccessible(true);
            Object apiClient = campoApi.get(cliente);
            Field campoHttp = buscarCampo(apiClient.getClass(), "httpClient");
            campoHttp.setAccessible(true);
            PoolingHttpClientConnectionManager pool = new PoolingHttpClientConnectionManager();
            pool.setMaxTotal(conexionesSimultaneas);
            pool.setDefaultMaxPerRoute(conexionesSimultaneas);
            CloseableHttpClient amplio = HttpClients.custom().setConnectionManager(pool).build();
            campoHttp.set(apiClient, amplio);
            log.info("[GEMINI] Cliente con {} conexiones simultáneas", conexionesSimultaneas);
        } catch (ReflectiveOperationException | RuntimeException e) {
            log.warn("[GEMINI] No se pudo ampliar el pool de conexiones; quedan 2 simultáneas: {}", e.getMessage());
        }
        return cliente;
    }

    private static Field buscarCampo(Class<?> clase, String nombre) throws NoSuchFieldException {
        for (Class<?> c = clase; c != null; c = c.getSuperclass()) {
            try {
                return c.getDeclaredField(nombre);
            } catch (NoSuchFieldException ignorado) {
                // sigue con la superclase
            }
        }
        throw new NoSuchFieldException(nombre);
    }

    @Bean
    public ChatModel chatModel() {
        return GoogleAiGeminiChatModel.builder()
                .listeners(java.util.List.of(com.example.tallerintegrador.service.metricas.ContadorIA.ESCUCHA))
                .apiKey(apiKey)
                .modelName(modelName)
                .temperature(temperature)
                // .logRequestsAndResponses(true) // Descomenta para ver los logs crudos
                .build();
    }
}
