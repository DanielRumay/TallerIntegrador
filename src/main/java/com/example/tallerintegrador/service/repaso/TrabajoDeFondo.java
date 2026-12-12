package com.example.tallerintegrador.service.repaso;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Una sola fila para lo que se prepara al subir un material: mapa conceptual, banco de preguntas,
 * clase de Aria y hojas de repaso.
 *
 * POR QUÉ UNA SOLA. Nadie espera este trabajo en pantalla, así que no hay prisa; lo que importa es
 * que no le quite cuota ni conexiones a las charlas de un aula. Además el orden importa: el banco y
 * la clase se arman sobre el mapa.
 */
@Slf4j
@Component
public class TrabajoDeFondo {

    private final ExecutorService hebra = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "trabajo-de-fondo");
        t.setDaemon(true);
        return t;
    });
    /** En orden de llegada, para poder decirle al docente cuántos trabajos van antes que el suyo. */
    private final Set<String> enCola = Collections.synchronizedSet(new LinkedHashSet<>());
    /** La clave del trabajo que se está haciendo ahora; null si la fila está libre. */
    private volatile String actual;
    private volatile long inicioActual;

    /** Mide cada trabajo para estimar cuánto falta. Opcional: sin él la fila funciona igual. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private EstimadorTiempos estimador;

    /** Encola la tarea si no hay otra con la misma clave pendiente. */
    public boolean encolar(String clave, Runnable tarea) {
        if (!enCola.add(clave)) return false;
        hebra.submit(() -> {
            actual = clave;
            inicioActual = System.currentTimeMillis();
            boolean bien = false;
            try {
                tarea.run();
                bien = true;
            } catch (Exception e) {
                log.warn("[FONDO] {} falló: {}", clave, e.getMessage());
            } finally {
                // Solo cuentan los que terminaron bien: un fallo rápido abarataría la estimación.
                if (bien && estimador != null) estimador.registrar(clave, (System.currentTimeMillis() - inicioActual) / 1000.0);
                actual = null;
                enCola.remove(clave);
            }
        });
        return true;
    }

    public boolean pendiente(String clave) {
        return enCola.contains(clave);
    }

    /** Copia de la fila en orden de llegada; incluye el trabajo en curso mientras dura. */
    public List<String> cola() {
        synchronized (enCola) {
            return new ArrayList<>(enCola);
        }
    }

    public String actual() {
        return actual;
    }

    /** Segundos que lleva el trabajo en curso. */
    public double segundosEnCurso() {
        return actual == null ? 0 : (System.currentTimeMillis() - inicioActual) / 1000.0;
    }

    @PreDestroy
    void cerrar() {
        hebra.shutdownNow();
    }
}
