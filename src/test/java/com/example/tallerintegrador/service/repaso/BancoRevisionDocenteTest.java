package com.example.tallerintegrador.service.repaso;

import com.example.tallerintegrador.entidades.postgres.PreguntaBanco;
import com.example.tallerintegrador.service.analitica.PlanDeCharla;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BancoRevisionDocenteTest {

    private static Map<String, Object> om() {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("tipo_pregunta", PlanDeCharla.OM);
        p.put("enunciado", "¿Qué signo abre una exclamación?");
        p.put("opciones_o_respuesta", List.of("A) ¿", "B) ¡", "C) .", "D) ,"));
        p.put("respuesta_correcta", "B) ¡");
        p.put("justificacion_pregunta", "La exclamación se abre con ¡.");
        return p;
    }

    @Test
    @DisplayName("Solo se entregan las aprobadas; las guardadas antes de la revisión (sin estado) siguen activas")
    void estados() {
        PreguntaBanco b = new PreguntaBanco();
        assertThat(b.aprobada()).isTrue();
        b.setEstado(PreguntaBanco.PENDIENTE);
        assertThat(b.aprobada()).isFalse();
        b.setEstado(PreguntaBanco.APROBADA);
        assertThat(b.aprobada()).isTrue();
    }

    @Test
    @DisplayName("El docente corrige el enunciado y la clave; lo que no envía queda igual")
    void editaYConserva() {
        Map<String, Object> cambios = Map.of("enunciado", "¿Con qué signo se abre una exclamación?", "respuesta", "¡");
        Map<String, Object> p = BancoCharlaService.aplicarEdicion(om(), PlanDeCharla.OM, cambios);
        assertThat(p.get("enunciado")).isEqualTo("¿Con qué signo se abre una exclamación?");
        assertThat(p.get("respuesta_correcta")).isEqualTo("B) ¡");
        assertThat(p.get("justificacion_pregunta")).isEqualTo("La exclamación se abre con ¡.");
    }

    @Test
    @DisplayName("En opción múltiple, la clave debe ser una de las alternativas")
    void claveDebeEstarEntreLasAlternativas() {
        assertThatThrownBy(() -> BancoCharlaService.aplicarEdicion(om(), PlanDeCharla.OM,
                Map.of("opciones", List.of("A) ¿", "B) ¡"), "respuesta", "C) .")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("alternativas");
        assertThatThrownBy(() -> BancoCharlaService.aplicarEdicion(om(), PlanDeCharla.OM, Map.of("opciones", List.of("solo una"))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Verdadero o falso solo acepta una de las dos; el enunciado no puede quedar vacío")
    void validaVerdaderoFalsoYVacios() {
        Map<String, Object> vf = new LinkedHashMap<>(Map.of("enunciado", "x", "respuesta_correcta", "FALSO"));
        assertThat(BancoCharlaService.aplicarEdicion(vf, PlanDeCharla.VF, Map.of("respuesta", "1. Verdadero")).get("respuesta_correcta"))
                .isEqualTo("VERDADERO");
        assertThatThrownBy(() -> BancoCharlaService.aplicarEdicion(vf, PlanDeCharla.VF, Map.of("respuesta", "quizás")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> BancoCharlaService.aplicarEdicion(vf, PlanDeCharla.VF, Map.of("enunciado", "  ")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("vacío");
    }

    @Test
    @DisplayName("En la abierta, la rúbrica editada es a la vez la respuesta esperada")
    void abiertaActualizaRubrica() {
        Map<String, Object> ab = new LinkedHashMap<>(Map.of("enunciado", "¿Por qué?", "respuesta_correcta", "Rubrica: 1. a", "opciones_o_respuesta", "Rubrica: 1. a"));
        Map<String, Object> p = BancoCharlaService.aplicarEdicion(ab, PlanDeCharla.AB, Map.of("respuesta", "Rubrica: 1. b. 2. c."));
        assertThat(p.get("respuesta_correcta")).isEqualTo("Rubrica: 1. b. 2. c.");
        assertThat(p.get("opciones_o_respuesta")).isEqualTo("Rubrica: 1. b. 2. c.");
    }
}
