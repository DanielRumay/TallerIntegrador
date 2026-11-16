package com.example.tallerintegrador.seguridad;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Hilos para tareas que pasan casi todo el tiempo esperando una respuesta remota (Gemini, Qdrant).
 *
 * POR QUÉ. Antes estas tareas usaban el pool común de Java, de tantos hilos como núcleos. Una
 * generación ocupaba un hilo y dentro pedía otro para la llamada a Gemini; con seis charlas a la
 * vez, los hilos se llenaban de tareas que esperaban a llamadas que no tenían hilo donde correr.
 * En la medición, seis charlas simultáneas tardaron 89 segundos cada una y con trece fallaron cinco.
 *
 * Los hilos virtuales de Java 21 cuestan casi nada mientras esperan, así que cada tarea tiene el
 * suyo. Lo que sigue siendo escaso es la conexión a la base de datos: por eso spring.jpa.open-in-view
 * está apagado y ninguna tarea retiene una conexión mientras espera al modelo.
 */
public final class HilosDeEspera {

    private HilosDeEspera() {}

    public static final ExecutorService EJECUTOR = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("espera-ia-", 0).factory());
}
