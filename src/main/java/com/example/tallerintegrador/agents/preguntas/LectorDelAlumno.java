package com.example.tallerintegrador.agents.preguntas;

import com.fasterxml.jackson.annotation.JsonProperty;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;

import java.util.List;

/**
 * Lee cada pregunta con lo mismo que ve el alumno en pantalla: texto base, enunciado y
 * alternativas. Nada más: ni el material ni la clave.
 *
 * POR QUÉ EXISTE. El verificador y el resolvedor ciego leen la ficha completa, así que entienden
 * "esta modificación de temperatura" o "siguiendo los pasos del experimento" aunque la pregunta
 * no diga cuáles son. En las corridas C10 a C13 cada arreglo con expresiones regulares tapó una
 * forma de remitir a lo que no se muestra ("la tabla", "la experiencia", "según el texto") y el
 * generador encontró otra. Quien no tiene la ficha no puede rellenar lo que falta.
 *
 * DÓNDE SE USA. En el banco, sobre la pregunta ya redactada y antes de guardarla. En la charla en
 * vivo no, por el tiempo: ahí queda la revisión con expresiones de TextoBaseGuard.
 */
public interface LectorDelAlumno {

    Result<Lecturas> leer(@UserMessage String preguntas);

    record Lecturas(@JsonProperty(required = true) List<Lectura> lecturas) {}

    /**
     * @param id             índice de la pregunta en el listado, desde 1
     * @param seEntiendeSola false si menciona algo que no está en lo que ve el alumno y hace falta
     * @param falta          qué falta, en pocas palabras; vacío si nada
     */
    record Lectura(
            @JsonProperty(required = true) int id,
            @JsonProperty(required = true) boolean seEntiendeSola,
            String falta) {}
}
