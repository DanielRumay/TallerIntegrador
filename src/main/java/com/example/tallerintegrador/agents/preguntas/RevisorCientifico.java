package com.example.tallerintegrador.agents.preguntas;

import com.fasterxml.jackson.annotation.JsonProperty;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;

import java.util.List;

/**
 * Revisa UNA pregunta de opción múltiple como un profesor de ciencias antes de usarla, sin ver
 * la clave ni el material: juzga cada alternativa con la ciencia escolar correcta.
 *
 * POR QUÉ EXISTE, ADEMÁS DEL RESOLVEDOR. El resolvedor ciego es un estudiante que estudió la ficha
 * y resuelve el lote entero de una vez: da por buena la física que la pregunta plantea. De C15 a
 * C19 pasaron así cinco preguntas defectuosas (dos alternativas correctas, o una clave con física
 * falsa en un escenario nuevo, como "la cera alrededor de la varilla hace que el calor tarde
 * más"). En una prueba con esas cinco y 23 preguntas buenas, el mismo modelo con este papel y una
 * pregunta por llamada marcó las cinco y 3 de las 23 buenas (13 %). Descartar una buena cuesta
 * regenerarla; dejar pasar una grave le enseña algo falso al alumno.
 */
public interface RevisorCientifico {

    Result<Revision> revisar(@UserMessage String pregunta);

    /**
     * @param correctas       números de las alternativas correctas o defendibles, desde 1
     * @param unicaDefendible false si hay más de una defendible o ninguna
     * @param problema        lo que corregiría antes de usarla; vacío si nada
     */
    record Revision(
            @JsonProperty(required = true) List<Integer> correctas,
            @JsonProperty(required = true) boolean unicaDefendible,
            String problema) {

        /** Aprobada solo si la única correcta es la clave y no hay nada que corregir. */
        public boolean aprueba(int clave) {
            return correctas != null && correctas.size() == 1 && correctas.get(0) == clave
                    && unicaDefendible && (problema == null || problema.isBlank());
        }
    }
}
