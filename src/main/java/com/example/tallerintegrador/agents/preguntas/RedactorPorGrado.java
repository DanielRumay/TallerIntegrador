package com.example.tallerintegrador.agents.preguntas;

import com.fasterxml.jackson.annotation.JsonProperty;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;

import java.util.List;

/**
 * Segunda etapa de la generación en dos pasos: redacta para el grado un lote cuyo contenido ya
 * está decidido.
 *
 * LA IDEA. Primero se fija QUÉ se pregunta (la idea correcta, la clave y los errores típicos que
 * representan las alternativas incorrectas) y después CÓMO se le dice a un niño de 3.° de
 * primaria o a un joven de 4.° de secundaria. Así el lenguaje se simplifica sin bajar la
 * exigencia: "sencillo pero no fácil".
 *
 * Una sola llamada para todo el lote. Cada redacción pasa después por CorreccionEstiloGuard: si
 * cambió el sentido, la clave o la oración citada, se conserva la versión de la primera etapa.
 */
public interface RedactorPorGrado {

    Result<Redacciones> redactar(@UserMessage String instrucciones);

    record Redacciones(@JsonProperty(required = true) List<Redaccion> redacciones) {}

    /**
     * @param id        índice del reactivo en el lote, desde 1
     * @param enunciado enunciado redactado para el grado
     * @param opciones  mismas alternativas, en el mismo orden, redactadas para el grado; vacío si no tiene
     * @param cambios     qué se cambió, en una frase
     * @param explicacion lo que lee el estudiante después de responder, redactado para el grado
     */
    record Redaccion(
        @JsonProperty(required = true) int id,
        @JsonProperty(required = true) String enunciado,
        @JsonProperty(required = true) List<String> opciones,
        @JsonProperty(required = true) String cambios,
        @JsonProperty(required = true) String explicacion) {

        public Redaccion(int id, String enunciado, List<String> opciones, String cambios) {
            this(id, enunciado, opciones, cambios, null);
        }
    }
}
