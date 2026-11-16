package com.example.tallerintegrador.agents.repaso;

import com.fasterxml.jackson.annotation.JsonProperty;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;

import java.util.List;

/**
 * Guion de la mini clase en que Aria expone el mapa conceptual, paso a paso, con una pregunta
 * corta después de cada paso. Si el alumno falla, Aria vuelve a explicar ese paso de otra forma
 * antes de seguir: se practica recordar dentro de la propia clase, no solo leer.
 */
public interface GuionClase {

    Result<Clase> escribir(@UserMessage String pedido);

    record Clase(
        @JsonProperty(required = true) String titulo,
        @JsonProperty(required = true) String introduccion,
        @JsonProperty(required = true) List<Paso> pasos,
        @JsonProperty(required = true) String cierre) {}

    /**
     * @param nodo          nombre del nodo del mapa que explica este paso
     * @param explicacion   lo que dice Aria, en dos a cuatro oraciones para esa edad
     * @param analogia      comparación con algo cotidiano; vacía si no ayuda
     * @param dondeFalla    en qué deja de valer la analogía; vacía si no hay analogía
     * @param pregunta      pregunta corta sobre lo que se acaba de explicar
     * @param reexplicacion la misma idea dicha de otra forma, para quien falla la pregunta
     * @param ilustracion   qué dibujo ayudaría a entender este paso, descrito con exactitud; vacío si ninguno
     */
    record Paso(
        @JsonProperty(required = true) String nodo,
        @JsonProperty(required = true) String titulo,
        @JsonProperty(required = true) String explicacion,
        @JsonProperty(required = true) String analogia,
        @JsonProperty(required = true) String dondeFalla,
        @JsonProperty(required = true) PreguntaRapida pregunta,
        @JsonProperty(required = true) String reexplicacion,
        @JsonProperty(required = true) String ilustracion) {}

    /** @param correcta texto exacto de la alternativa correcta */
    record PreguntaRapida(
        @JsonProperty(required = true) String enunciado,
        @JsonProperty(required = true) List<String> opciones,
        @JsonProperty(required = true) String correcta,
        @JsonProperty(required = true) String pista) {}
}
