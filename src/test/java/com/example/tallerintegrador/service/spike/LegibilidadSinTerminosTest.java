package com.example.tallerintegrador.service.spike;

import com.example.tallerintegrador.service.metricas.MetricasEstandarizadasService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class LegibilidadSinTerminosTest {

    @Test
    @DisplayName("Los términos del tema no cuentan contra la legibilidad; las palabras largas ajenas al material sí")
    void sinTerminos() throws Exception {
        Set<String> terminos = ControlDeCalidadReactivos.terminosDelMaterial(
                "El dióxido de carbono aumenta la temperatura ambiental en la botella.");
        assertThat(terminos).contains("dioxido", "temperatura", "ambiental");
        ControlDeCalidadReactivos c = mock(ControlDeCalidadReactivos.class, CALLS_REAL_METHODS);
        MetricasEstandarizadasService m = new MetricasEstandarizadasService();
        var campo = ControlDeCalidadReactivos.class.getDeclaredField("metricas");
        campo.setAccessible(true);
        campo.set(c, m);
        String enunciado = "¿Qué pasa con la temperatura ambiental cuando aumenta el dióxido de carbono?";
        assertThat(c.legibilidadSinTerminos(enunciado, terminos)).isGreaterThan(m.calcularPerspicuidadSzigriszt(enunciado));
        String ajeno = "¿Consecuentemente, qué características fundamentales determinan esto?";
        assertThat(c.legibilidadSinTerminos(ajeno, terminos)).isEqualTo(m.calcularPerspicuidadSzigriszt(ajeno));
    }
}
