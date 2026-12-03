package com.example.tallerintegrador.agents.preguntas;

import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;

import java.util.List;

/**
 * Segunda lectura de un lote de reactivos, en UNA sola llamada.
 *
 * POR QUE EXISTE. El comite de tres criticos se apago porque demoraba demasiado, y con el se
 * fue la unica comprobacion de que la respuesta marcada fuera correcta. Esto recupera lo
 * indispensable al costo de una llamada: si la respuesta se sostiene en el material y que
 * proceso cognitivo exige de verdad el reactivo.
 *
 * LO QUE NO ES. Otro modelo opinando sobre un modelo no valida el nivel de Bloom: solo detecta
 * desajustes gruesos. La validacion real sigue siendo la clasificacion de una muestra por
 * docentes.
 */
public interface VerificadorDeLote {

    Result<VerificacionDeLote> verificar(@UserMessage String instrucciones);

    record VerificacionDeLote(List<VerificacionDeReactivo> verificaciones) {}

    /**
     * @param id                  indice del reactivo dentro del lote, empezando en 1
     * @param respuestaSustentada si la respuesta marcada es correcta segun el material
     * @param evidencia           fragmento del material en que se apoya
     * @param nivelBloomEstimado  proceso que exige realmente: Recordar a Crear
     * @param alternativasCreibles false si alguna alternativa incorrecta es ajena al tema o absurda
     * @param autonoma            false si la pregunta depende de un caso del material que no describe
     * @param textoBaseRegalaRespuesta true si el texto base dice lo que la pregunta evalúa
     */
    // nivelBloomEstimado obligatorio (01/12/2026): en C14 y C15 el modelo lo dejó vacío en la mitad
    // de las preguntas, y sin él no hay control de nivel en el banco.
    record VerificacionDeReactivo(int id, boolean respuestaSustentada, String evidencia,
                                  @com.fasterxml.jackson.annotation.JsonProperty(required = true) String nivelBloomEstimado,
                                  Boolean alternativasCreibles, Boolean autonoma, Boolean textoBaseRegalaRespuesta) {

        /** Sin las dos comprobaciones de forma: se dan por cumplidas. */
        public VerificacionDeReactivo(int id, boolean respuestaSustentada, String evidencia, String nivelBloomEstimado) {
            this(id, respuestaSustentada, evidencia, nivelBloomEstimado, null, null, null);
        }

        public VerificacionDeReactivo(int id, boolean respuestaSustentada, String evidencia, String nivelBloomEstimado,
                                      Boolean alternativasCreibles, Boolean autonoma) {
            this(id, respuestaSustentada, evidencia, nivelBloomEstimado, alternativasCreibles, autonoma, null);
        }

        public boolean regalaRespuesta() {
            return Boolean.TRUE.equals(textoBaseRegalaRespuesta);
        }

        /** Null cuenta como cumplida: si el modelo omite el campo, no se descarta por eso. */
        public boolean descartaPorForma() {
            return Boolean.FALSE.equals(alternativasCreibles) || Boolean.FALSE.equals(autonoma);
        }
    }
}
