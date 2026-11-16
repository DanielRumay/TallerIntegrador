package com.example.tallerintegrador.service.repaso;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Lo que se prepara al subir un material, en este orden y en una sola fila de trabajo de fondo:
 *
 *   1. mapa conceptual completo del material, con su revisión de citas;
 *   2. banco de preguntas por grado, repartido sobre los nodos esenciales del mapa;
 *   3. clase de Aria por grado, que expone el mapa con preguntas intercaladas e ilustraciones;
 *   4. hojas de repaso por tema y por grado.
 *
 * El orden importa: el banco y la clase leen el mapa ya guardado. Un fallo en una etapa no impide
 * subir el material ni detiene las demás.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PreparacionDeMaterial {

    private final MapaConceptualService mapas;
    private final BancoCharlaService banco;
    private final ClaseAriaService clases;
    private final HojaRepasoService hojas;

    public void programar(Long materialId) {
        intentar("mapa", () -> mapas.programar(materialId));
        intentar("banco", () -> banco.programar(materialId));
        intentar("clase", () -> clases.programar(materialId));
        intentar("hojas", () -> hojas.programar(materialId));
    }

    /** El docente pidió rehacer el mapa: detrás se rehace la clase, que se apoya en él. */
    public void regenerarMapa(Long mapaId) {
        mapas.regenerar(mapaId);
        Long materialId = mapas.materialDe(mapaId);
        intentar("clase", () -> clases.programar(materialId));
    }

    /** El docente corrigió el mapa: la clase se vuelve a escribir sobre su versión. */
    public void mapaCorregido(Long mapaId) {
        Long materialId = mapas.materialDe(mapaId);
        intentar("clase", () -> clases.programar(materialId));
    }

    /**
     * El docente cambió qué se enseña donde el material se contradice: todo lo que se apoyaba en la
     * decisión anterior se rehace en segundo plano. Mientras tanto, lo anterior sigue disponible.
     */
    public void decisionCambiada(Long mapaId) {
        Long materialId = mapas.materialDe(mapaId);
        intentar("banco", () -> banco.rehacer(materialId));
        intentar("clase", () -> clases.programar(materialId));
        intentar("hojas", () -> hojas.rehacer(materialId));
    }

    public void eliminar(Long materialId) {
        intentar("mapa", () -> mapas.eliminarDeMaterial(materialId));
        intentar("hojas", () -> hojas.eliminarDeMaterial(materialId));
    }

    private static void intentar(String etapa, Runnable r) {
        try {
            r.run();
        } catch (Exception e) {
            log.warn("[PREPARACION] No se pudo programar {}: {}", etapa, e.getMessage());
        }
    }
}
