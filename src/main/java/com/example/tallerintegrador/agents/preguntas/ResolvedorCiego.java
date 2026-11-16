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
     */
    record Resolucion(
        @JsonProperty(required = true) int id,
        @JsonProperty(required = true) int eleccion,
        @JsonProperty(required = true) boolean unicaDefendible,
        @JsonProperty(required = true) String motivo) {}
}
