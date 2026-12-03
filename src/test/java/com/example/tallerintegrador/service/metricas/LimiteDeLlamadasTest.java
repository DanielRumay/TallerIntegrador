package com.example.tallerintegrador.service.metricas;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LimiteDeLlamadasTest {

    @Test
    void elIntervaloRespetaLasLlamadasPorMinuto() {
        assertEquals(0, LimiteDeLlamadas.intervalo(0));
        assertEquals(4286, LimiteDeLlamadas.intervalo(14));
        assertEquals(4000, LimiteDeLlamadas.intervalo(15));
    }

    @Test
    void variasLlamadasSeguidasSeEspacian() {
        LimiteDeLlamadas.reiniciar();
        assertEquals(0, LimiteDeLlamadas.reservar(1_000, 4_000));
        assertEquals(4_000, LimiteDeLlamadas.reservar(1_000, 4_000));
        assertEquals(8_000, LimiteDeLlamadas.reservar(1_000, 4_000));
        // Si pasó tiempo suficiente, no espera.
        assertEquals(0, LimiteDeLlamadas.reservar(20_000, 4_000));
        LimiteDeLlamadas.reiniciar();
    }

    @Test
    void sinVariableNoEspera() {
        // En las pruebas no se define IA_LIMITE_RPM: la app con clave de pago no se frena.
        if (System.getenv("IA_LIMITE_RPM") == null && System.getProperty("ia.limite-rpm") == null) {
            assertFalse(LimiteDeLlamadas.activo());
        }
    }
}
