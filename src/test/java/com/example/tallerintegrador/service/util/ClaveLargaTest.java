package com.example.tallerintegrador.service.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ClaveLargaTest {

    @Test
    @DisplayName("Detecta la correcta que se delata por ser bastante más larga, con o sin letra")
    void detecta() {
        // Caso real de la prueba con material de 4.° de secundaria (15/11/2026).
        List<String> ops = List.of("A) Medir cuánto tarda la canica en caer en tres materiales distintos.",
                "B) Mirar cómo cambia la mantequilla en el extremo opuesto al calor.",
                "C) Anotar el tiempo exacto desde que tocas el agua caliente hasta que la canica cae en cada caso.",
                "D) Sacar el promedio de los tiempos de caída de todas las varillas.");
        assertThat(ReactivoOpcionMultipleGuard.claveDelataPorLargo(ops, ops.get(2))).isTrue();
        assertThat(ReactivoOpcionMultipleGuard.claveDelataPorLargo(ops, ops.get(0))).isFalse();
        assertThat(ReactivoOpcionMultipleGuard.claveDelataPorLargo(Map.of("opciones_o_respuesta", ops, "respuesta_correcta", ops.get(2)))).isTrue();
        assertThat(ReactivoOpcionMultipleGuard.explicarLargo(ops, ops.get(2))).contains("Haladyna").contains("palabras");
    }

    @Test
    @DisplayName("Alternativas parejas o verdadero y falso no se marcan")
    void noMarca() {
        List<String> parejas = List.of("Porque el metal conduce el calor", "Porque el vidrio conduce el calor", "Porque la madera guarda el calor", "Porque el agua enfría la varilla");
        assertThat(ReactivoOpcionMultipleGuard.claveDelataPorLargo(parejas, parejas.get(0))).isFalse();
        assertThat(ReactivoOpcionMultipleGuard.claveDelataPorLargo(List.of("VERDADERO", "FALSO"), "VERDADERO")).isFalse();
    }
}
