package com.example.tallerintegrador.service.ia;

import com.example.tallerintegrador.service.analitica.NivelDeLogro;

/**
 * Los tres dominios cognitivos de TIMSS: Conocer, Aplicar y Razonar.
 *
 * POR QUÉ, EN LUGAR DE LOS SEIS NIVELES DE BLOOM. Clasificar preguntas en seis niveles es poco
 * confiable: en un estudio con docentes la concordancia fue de 0,25 y el acierto del 46 %, y al
 * juntar los seis niveles en tres el acierto subió al 81,8 % (Karpen y Welch). TIMSS usa tres
 * dominios en primaria y secundaria; en 4.° grado reparte 40 % Conocer, 40 % Aplicar y 20 %
 * Razonar (marco TIMSS 2023). El currículo peruano no usa Bloom: el contenido lo fija el
 * desempeño del CNEB del grado, y el dominio solo dice qué tan exigente es la pregunta.
 *
 * El generador sigue recibiendo un nivel concreto, porque sus ejemplos y su calibración están
 * escritos así; lo que se reporta, se verifica y define el logro es el dominio.
 */
public enum DominioCognitivo {

    CONOCER("Conocer", "recordar, reconocer, clasificar o describir hechos, conceptos y procedimientos"),
    APLICAR("Aplicar", "usar lo aprendido en una situación concreta: resolver, representar, calcular, ejecutar un procedimiento"),
    RAZONAR("Razonar", "analizar, comparar, inferir, justificar o generalizar en una situación nueva o con varios pasos");

    private final String nombre;
    private final String conductas;

    DominioCognitivo(String nombre, String conductas) {
        this.nombre = nombre;
        this.conductas = conductas;
    }

    public String nombre() {
        return nombre;
    }

    /** Recordar y Comprender son Conocer; Aplicar es Aplicar; Analizar, Evaluar y Crear son Razonar. */
    public static DominioCognitivo de(String nivel) {
        if (nivel == null) return null;
        String n = nivel.trim().toLowerCase(java.util.Locale.ROOT);
        if (n.startsWith("conoc")) return CONOCER;
        if (n.startsWith("razon")) return RAZONAR;
        int orden = NivelDeLogro.orden(nivel);
        if (orden == 0) return null;
        return orden <= 2 ? CONOCER : orden == 3 ? APLICAR : RAZONAR;
    }

    /** Bloque para el generador: el dominio que se pide y el desempeño del currículo al que se ancla. */
    public static String instruccion(String nivelBloom) {
        DominioCognitivo d = de(nivelBloom);
        if (d == null) return "";
        return "\nDOMINIO COGNITIVO (TIMSS): " + d.nombre + ". La pregunta debe pedir " + d.conductas + "."
                + "\nANCLAJE AL CURRÍCULO: si arriba se listan desempeños del grado, cada pregunta evalúa uno de ellos;"
                + " cópialo en el campo \"desempeno\" de la pregunta. Si no hay desempeños listados, deja ese campo vacío.\n";
    }
}
