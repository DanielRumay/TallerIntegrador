package com.example.tallerintegrador.service.metricas;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class HuellaCarbonoServiceTest {

    @Test
    @DisplayName("Estima energía y carbono por charla y devuelve los supuestos con que lo hizo")
    @SuppressWarnings("unchecked")
    void estimacion() {
        var servicio = new HuellaCarbonoService();
        // 10 charlas, 100 llamadas de las cuales 2 son imágenes, 360 s de CPU.
        Map<String, Object> r = servicio.estimar(new ContadorIA.Totales(100, 50_000, 5_000, 2), 360, 10);
        Map<String, Object> e = (Map<String, Object>) r.get("estimado");
        // IA: 98 × 0,24 + 2 × 2,9 = 29,32 Wh; servidor: 360 s × 10 W / 3600 = 1 Wh.
        assertThat((double) e.get("energiaWh")).isCloseTo(30.32, within(0.001));
        assertThat((double) e.get("energiaPorCharlaWh")).isCloseTo(3.032, within(0.001));
        // Carbono: 98 × 0,03 + 2 × 2,9 / 1000 × 460 + 1 / 1000 × 460 = 2,94 + 2,668 + 0,46.
        assertThat((double) e.get("carbonoGramosCO2e")).isCloseTo(6.068, within(0.001));
        assertThat(((Map<String, Object>) r.get("supuestos")).get("advertencia").toString()).contains("orden de magnitud");
    }

    @Test
    @DisplayName("Sin charlas no divide por cero")
    @SuppressWarnings("unchecked")
    void sinCharlas() {
        Map<String, Object> e = (Map<String, Object>) new HuellaCarbonoService().estimar(new ContadorIA.Totales(0, 0, 0, 0), -1, 0).get("estimado");
        assertThat(e).doesNotContainKey("energiaPorCharlaWh");
        assertThat((double) e.get("energiaWh")).isZero();
    }
}
