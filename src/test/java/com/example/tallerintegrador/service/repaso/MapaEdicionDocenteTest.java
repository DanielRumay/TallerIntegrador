package com.example.tallerintegrador.service.repaso;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MapaEdicionDocenteTest {

    private static Map<String, Object> nodo(String id, String nombre, String importancia) {
        Map<String, Object> n = new LinkedHashMap<>();
        n.put("id", id);
        n.put("nombre", nombre);
        n.put("definicion", "Definición de " + nombre);
        n.put("importancia", importancia);
        n.put("evidencia", "cita de " + nombre);
        n.put("conEvidencia", true);
        return n;
    }

    private static Map<String, Object> mapa() {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("nodos", new ArrayList<>(List.of(nodo("n1", "Ciencia ficción", "ESENCIAL"), nodo("n2", "Isaac Asimov", "APOYO"))));
        c.put("relaciones", new ArrayList<>(List.of(Map.of("desde", "n2", "hacia", "n1", "etiqueta", "escribió"))));
        c.put("contradicciones", List.of());
        return c;
    }

    private static Map<String, Object> enviado(String id, String nombre, String definicion, String importancia) {
        Map<String, Object> e = new HashMap<>();
        e.put("id", id);
        e.put("nombre", nombre);
        e.put("definicion", definicion);
        e.put("importancia", importancia);
        return e;
    }

    @Test
    @DisplayName("Renombrar conserva la cita del material y marca el concepto como editado")
    @SuppressWarnings("unchecked")
    void renombraYConservaLaCita() {
        var c = MapaConceptualService.aplicarEdicionMapa(mapa(),
                List.of(enviado("n1", "Ciencia ficción", "Definición de Ciencia ficción", "ESENCIAL"),
                        enviado("n2", "Isaac Asimov (1920-1992)", "Escritor y divulgador.", "APOYO")),
                null);
        var nodos = (List<Map<String, Object>>) c.get("nodos");
        assertThat(nodos.get(1)).containsEntry("nombre", "Isaac Asimov (1920-1992)").containsEntry("evidencia", "cita de Isaac Asimov")
                .containsEntry("editadoPorDocente", true);
        assertThat(nodos.get(0)).doesNotContainKey("editadoPorDocente");
        assertThat((List<?>) c.get("relaciones")).hasSize(1);
    }

    @Test
    @DisplayName("Un concepto nuevo queda marcado como del docente y se puede unir con una flecha")
    @SuppressWarnings("unchecked")
    void conceptoNuevoConFlecha() {
        var c = MapaConceptualService.aplicarEdicionMapa(mapa(),
                List.of(enviado("n1", "Ciencia ficción", null, "ESENCIAL"), enviado("nuevo-1", "Robótica", "Ciencia de los robots.", "ESENCIAL")),
                List.of(Map.of("desde", "n1", "hacia", "nuevo-1", "etiqueta", "imagina avances en")));
        var nodos = (List<Map<String, Object>>) c.get("nodos");
        assertThat(nodos).hasSize(2);
        assertThat(nodos.get(1)).containsEntry("agregadoPorDocente", true).containsEntry("conEvidencia", false).containsEntry("importancia", "ESENCIAL");
        var rel = (List<Map<String, Object>>) c.get("relaciones");
        assertThat(rel).singleElement().satisfies(r -> assertThat(r).containsEntry("hacia", nodos.get(1).get("id")));
        assertThat(c.get("nodosSinEvidencia")).isEqualTo(0);
    }

    @Test
    @DisplayName("Quitar un concepto de la lista borra sus flechas cuando no se envían relaciones")
    @SuppressWarnings("unchecked")
    void quitarBorraSusFlechas() {
        var c = MapaConceptualService.aplicarEdicionMapa(mapa(), List.of(enviado("n1", "Ciencia ficción", null, "ESENCIAL")), null);
        assertThat((List<?>) c.get("nodos")).hasSize(1);
        assertThat((List<?>) c.get("relaciones")).isEmpty();
    }

    @Test
    @DisplayName("Rechaza nombres vacíos o repetidos, flechas sin frase y flechas a sí mismo")
    void validaciones() {
        assertThatThrownBy(() -> MapaConceptualService.aplicarEdicionMapa(mapa(), List.of(enviado("n1", "  ", null, null)), null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("sin nombre");
        assertThatThrownBy(() -> MapaConceptualService.aplicarEdicionMapa(mapa(),
                List.of(enviado("n1", "Robot", null, null), enviado("n2", "robot", null, null)), null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("dos conceptos");
        var dos = List.of(enviado("n1", "A", null, null), enviado("n2", "B", null, null));
        assertThatThrownBy(() -> MapaConceptualService.aplicarEdicionMapa(mapa(), dos, List.of(Map.of("desde", "n1", "hacia", "n2", "etiqueta", " "))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("frase de enlace");
        assertThatThrownBy(() -> MapaConceptualService.aplicarEdicionMapa(mapa(), dos, List.of(Map.of("desde", "n1", "hacia", "n1", "etiqueta", "es"))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("consigo mismo");
        assertThatThrownBy(() -> MapaConceptualService.aplicarEdicionMapa(mapa(), dos, List.of(Map.of("desde", "n1", "hacia", "n9", "etiqueta", "es"))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("ya no está");
    }
}
