package com.example.tallerintegrador.agents.preguntas;

import com.fasterxml.jackson.annotation.JsonProperty;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;

import java.util.List;

/**
 * Resuelve el lote como lo haría un alumno que estudió el material, SIN ver la clave.
 *
 * POR QUÉ EXISTE, ADEMÁS DEL VERIFICADOR. El verificador recibe la respuesta marcada y tiende a
 * confirmarla. En una prueba real dejó pasar una pregunta de "sujeto tácito" cuya clave era
 * "Aquellos alumnos", un sujeto expreso. Quien no conoce la clave no puede darle la razón por
 * inercia: si elige otra alternativa, o dice que ninguna o dos se pueden defender, la pregunta
 * tiene un problema de contenido.
 *
 * LO QUE NO ES. Usa el mismo tipo de modelo que el generador, así que comparte parte de sus
 * errores. Atrapa claves equivocadas y ambigüedades, no todo error conceptual.
 */
public interface ResolvedorCiego {

    Result<Resoluciones> resolver(@UserMessage String instrucciones);

    record Resoluciones(@JsonProperty(required = true) List<Resolucion> resoluciones) {}

    /**
     * @param id              índice del reactivo en el lote, desde 1
     * @param eleccion        número de la alternativa elegida, desde 1; 0 si ninguna es correcta
     * @param unicaDefendible false si hay más de una alternativa defendible o ninguna
     * @param motivo          por qué, en una frase
     * @param correctas       números de TODAS las alternativas que cumplen lo que pide el enunciado,
     *                        juzgadas una por una (C15: en "¿qué variable mantienes igual?" eligió la
     *                        respuesta de libro sin notar que otras dos también lo eran)
     */
    record Resolucion(
        @JsonProperty(required = true) int id,
        @JsonProperty(required = true) int eleccion,
        @JsonProperty(required = true) boolean unicaDefendible,
        @JsonProperty(required = true) String motivo,
        List<Integer> correctas) {

        public Resolucion(int id, int eleccion, boolean unicaDefendible, String motivo) {
            this(id, eleccion, unicaDefendible, motivo, null);
        }

        /** La clave no es la única correcta, o no es correcta. */
        public boolean discrepaCon(int clave) {
            if (eleccion != clave || !unicaDefendible) return true;
            return correctas != null && !correctas.isEmpty() && (correctas.size() != 1 || !correctas.contains(clave));
        }

        /** Otras alternativas correctas además de la clave; vacío si la clave no está entre las correctas. */
        public List<Integer> otrasCorrectas(int clave) {
            if (correctas == null || !correctas.contains(clave)) return List.of();
            return correctas.stream().filter(c -> c != clave).toList();
        }
    }
}
