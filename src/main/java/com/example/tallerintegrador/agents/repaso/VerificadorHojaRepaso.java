package com.example.tallerintegrador.agents.repaso;

import com.fasterxml.jackson.annotation.JsonProperty;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;

import java.util.List;

/**
 * Revisa una hoja de repaso contra el material antes de que la vea un alumno.
 *
 * Una hoja con un error se lee como verdad: el alumno la estudia, no la discute. Por eso la que
 * no pasa esta revisión queda en borrador hasta que el docente la vea, en lugar de publicarse.
 */
public interface VerificadorHojaRepaso {

    Result<Revision> revisar(@UserMessage String instrucciones);

    /**
     * @param fielAlMaterial     ninguna afirmación contradice el material ni agrega datos que no estén en él
     * @param analogiaCorrecta   la analogía no enseña una idea falsa y declara dónde deja de valer
     * @param adecuadaAlGrado    lenguaje y largo de frase propios de ese grado
     * @param respuestasCorrectas las respuestas de "para comprobar" son correctas
     * @param problemas          cada problema concreto, citando la frase de la hoja
     */
    record Revision(
        @JsonProperty(required = true) boolean fielAlMaterial,
        @JsonProperty(required = true) boolean analogiaCorrecta,
        @JsonProperty(required = true) boolean adecuadaAlGrado,
        @JsonProperty(required = true) boolean respuestasCorrectas,
        @JsonProperty(required = true) List<String> problemas,
        /** Distractores creíbles y bien escritos, y un enunciado que no regala la respuesta. No impide publicar. */
        @JsonProperty(required = true) Boolean alternativasCreibles) {

        public Revision(boolean fielAlMaterial, boolean analogiaCorrecta, boolean adecuadaAlGrado, boolean respuestasCorrectas, List<String> problemas) {
            this(fielAlMaterial, analogiaCorrecta, adecuadaAlGrado, respuestasCorrectas, problemas, true);
        }

        public boolean aprobada() {
            return fielAlMaterial && analogiaCorrecta && adecuadaAlGrado && respuestasCorrectas;
        }
    }
}
