package com.example.tallerintegrador.agents.repaso;

import com.fasterxml.jackson.annotation.JsonProperty;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;

import java.util.List;

/**
 * Escribe la hoja de repaso de un tema para un grado, solo con lo que dice el material.
 *
 * EL PUENTE. Si el tema está por encima de lo esperado para el grado (física nuclear para un
 * niño de primaria), la hoja no lo simplifica hasta volverlo falso: arma una ruta de ideas
 * previas, de lo que el alumno ya sabe a lo que necesita, y una analogía que dice dónde deja de
 * valer. Lo que se simplifica es el camino, no la verdad.
 */
public interface RedactorHojaRepaso {

    Result<Hoja> redactar(@UserMessage String instrucciones);

    /**
     * @param titulo                 nombre del tema, en palabras del alumno
     * @param ideaCentral            la idea más importante, en una o dos oraciones
     * @param antesDeEmpezar         ideas previas en orden, de lo conocido a lo nuevo (el puente); vacía si no hace falta
     * @param explicacion            pasos o párrafos cortos
     * @param analogia               una comparación con algo conocido y dónde deja de valer
     * @param ejemplo                un ejemplo concreto tomado o deducido del material
     * @param erroresComunes         confusiones típicas de esa edad, en forma de "No es...: es..."
     * @param paraComprobar          dos o tres preguntas rápidas con su respuesta
     * @param temaPorEncimaDelGrado  si el tema supera lo esperado para el grado
     */
    record Hoja(
        @JsonProperty(required = true) String titulo,
        @JsonProperty(required = true) String ideaCentral,
        @JsonProperty(required = true) List<String> antesDeEmpezar,
        @JsonProperty(required = true) List<String> explicacion,
        @JsonProperty(required = true) Analogia analogia,
        @JsonProperty(required = true) String ejemplo,
        @JsonProperty(required = true) List<String> erroresComunes,
        @JsonProperty(required = true) List<Comprobacion> paraComprobar,
        @JsonProperty(required = true) boolean temaPorEncimaDelGrado) {}

    record Analogia(
        @JsonProperty(required = true) String comparacion,
        @JsonProperty(required = true) String dondeFalla) {}

    record Comprobacion(
        @JsonProperty(required = true) String pregunta,
        @JsonProperty(required = true) String respuesta) {}
}
