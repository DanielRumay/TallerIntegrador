package com.example.tallerintegrador.agents.repaso;

import com.fasterxml.jackson.annotation.JsonProperty;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;

import java.util.List;

/**
 * Lee un bloque de secciones del material y devuelve su parte del mapa conceptual.
 *
 * Un material largo se lee por bloques y los mapas parciales se unen después: así cada parte
 * recibe la misma atención y una obra de cientos de páginas no se resume de más.
 */
public interface ConstructorMapa {

    Result<MapaParcial> construir(@UserMessage String bloque);

    record MapaParcial(
        @JsonProperty(required = true) List<Nodo> nodos,
        @JsonProperty(required = true) List<Relacion> relaciones,
        @JsonProperty(required = true) List<String> preguntasDelMaterial,
        @JsonProperty(required = true) List<Contradiccion> contradicciones) {}

    /**
     * Un punto en que el material se contradice a sí mismo (una conclusión que no coincide con sus
     * propios datos). Se decide aquí, con una regla fija, qué se enseña; así el banco, la clase y
     * las hojas siguen la misma versión y nadie tiene que esperar al docente.
     *
     * @param seEnsena DATOS, TEXTO o NO_EVALUAR
     */
    record Contradiccion(
        @JsonProperty(required = true) String tema,
        @JsonProperty(required = true) String loQueMuestranLosDatos,
        @JsonProperty(required = true) String loQueAfirmaElTexto,
        @JsonProperty(required = true) String citaDatos,
        @JsonProperty(required = true) String citaTexto,
        @JsonProperty(required = true) String seEnsena,
        @JsonProperty(required = true) String versionCorrecta) {}

    /**
     * @param nombre      nombre corto del concepto o detalle, como lo llama el material
     * @param tipo        CONCEPTO, DETALLE, EJEMPLO o FIGURA
     * @param importancia ESENCIAL (sin esto no se entiende el tema), APOYO (ilustra o precisa) o
     *                    ACCESORIO (anécdota o dato curioso)
     * @param definicion  qué es, en una oración, según el material
     * @param evidencia   cita textual y breve del material que lo respalda, copiada tal cual
     * @param seccion     título de la sección donde aparece
     */
    record Nodo(
        @JsonProperty(required = true) String nombre,
        @JsonProperty(required = true) String tipo,
        @JsonProperty(required = true) String importancia,
        @JsonProperty(required = true) String definicion,
        @JsonProperty(required = true) String evidencia,
        @JsonProperty(required = true) String seccion) {}

    /** @param etiqueta verbo o frase corta que une los dos nodos ("contiene", "es un tipo de") */
    record Relacion(
        @JsonProperty(required = true) String desde,
        @JsonProperty(required = true) String hacia,
        @JsonProperty(required = true) String etiqueta) {}
}
