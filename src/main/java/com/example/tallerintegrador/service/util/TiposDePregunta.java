package com.example.tallerintegrador.service.util;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Qué tipos de pregunta ofrece la app. Hoy solo se puede apagar la detección de errores.
 *
 * Por qué está apagada (03/12/2026): fue el tipo con más fallas en las corridas del banco (C27 una
 * grave con un dato inventado, C28 tres medias por correcciones que dejan la oración sin sentido) y
 * el que más llamadas gastaba (37 de los 38 descartes del revisor en C28). La ficha de los jueces es
 * de opción múltiple, así que no se pierde nada que se vaya a validar.
 *
 * Apagada, no se genera en el banco, no sale en las charlas ni en el desafío (se cambia por opción
 * múltiple o abierta del mismo nivel) y el comité no la recomienda. El código del tipo se conserva:
 * se vuelve a encender con app.tipos.deteccion-errores=true.
 *
 * El valor es estático porque lo leen clases sin Spring (PlanDeCharla, ModoEvaluacion).
 */
@Component
public class TiposDePregunta {

    public static final String DETECCION_ERRORES = "DETECCION_ERRORES";

    private static volatile boolean deteccionErrores = false;

    public TiposDePregunta(@Value("${app.tipos.deteccion-errores:false}") boolean deteccionErrores) {
        TiposDePregunta.deteccionErrores = deteccionErrores;
    }

    public static boolean deteccionErrores() {
        return deteccionErrores;
    }

    /** ¿Se ofrece este tipo? Cualquier tipo distinto de la detección de errores, siempre. */
    public static boolean activo(String tipo) {
        return deteccionErrores || !DETECCION_ERRORES.equalsIgnoreCase(tipo);
    }

    /** Solo para pruebas. */
    public static void fijarDeteccionErrores(boolean valor) {
        deteccionErrores = valor;
    }
}
