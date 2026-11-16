package com.example.tallerintegrador.service.repaso;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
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
    private final Set<String> enCola = ConcurrentHashMap.newKeySet();

    /** Encola la tarea si no hay otra con la misma clave pendiente. */
    public boolean encolar(String clave, Runnable tarea) {
        if (!enCola.add(clave)) return false;
        hebra.submit(() -> {
            try {
                tarea.run();
            } catch (Exception e) {
                log.warn("[FONDO] {} falló: {}", clave, e.getMessage());
            } finally {
                enCola.remove(clave);
            }
        });
        return true;
    }

    public boolean pendiente(String clave) {
        return enCola.contains(clave);
    }

    @PreDestroy
    void cerrar() {
        hebra.shutdownNow();
    }
}
