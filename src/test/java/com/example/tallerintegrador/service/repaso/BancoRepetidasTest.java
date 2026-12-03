package com.example.tallerintegrador.service.repaso;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** C10: dos preguntas del mismo grado evaluaban lo mismo con otras palabras. */
class BancoRepetidasTest {

    @Test
    @DisplayName("Una huella casi igual a otra ya guardada cuenta como repetida")
    void detectaRepetidas() {
        float[] guardada = {1f, 0f, 0f};
        float[] casiIgual = {0.98f, 0.1f, 0f};
        float[] distinta = {0f, 1f, 0f};

        assertTrue(BancoCharlaService.repetida(casiIgual, List.of(guardada), 0.90));
        assertFalse(BancoCharlaService.repetida(distinta, List.of(guardada), 0.90));
        assertFalse(BancoCharlaService.repetida(distinta, List.of(), 0.90));
    }

    @Test
    @DisplayName("C17: escritas distinto pero con el mismo concepto y respuesta cuentan como repetidas")
    void detectaRepetidasPorConcepto() {
        var guardada = new BancoCharlaService.Huella(new float[]{1f, 0f, 0f}, new float[]{0f, 0f, 1f});
        // El enunciado es otro (coseno 0), pero concepto y respuesta coinciden.
        var mismoConcepto = new BancoCharlaService.Huella(new float[]{0f, 1f, 0f}, new float[]{0f, 0.1f, 0.99f});
        var otroConcepto = new BancoCharlaService.Huella(new float[]{0f, 1f, 0f}, new float[]{1f, 0f, 0f});
        var sinConcepto = new BancoCharlaService.Huella(new float[]{0f, 1f, 0f}, null);

        assertTrue(BancoCharlaService.repetida(mismoConcepto, List.of(guardada), 0.86, 0.87));
        assertFalse(BancoCharlaService.repetida(otroConcepto, List.of(guardada), 0.86, 0.87));
        assertFalse(BancoCharlaService.repetida(sinConcepto, List.of(guardada), 0.86, 0.87));
        // La huella del enunciado sigue bastando por sí sola.
        var mismoEnunciado = new BancoCharlaService.Huella(new float[]{0.98f, 0.1f, 0f}, null);
        assertTrue(BancoCharlaService.repetida(mismoEnunciado, List.of(guardada), 0.86, 0.87));
    }

    @Test
    @DisplayName("C29: cuenta las preguntas ya guardadas que se apoyan en el mismo pasaje")
    void cuentaLasDelMismoPasaje() {
        String parrafo = "Por esto, Mercurio, Venus, la Tierra, Marte, Júpiter y Saturno están obligados a girar y piruetear en torno del Sol.";
        var vistas = List.of(
                new BancoCharlaService.Huella(new float[]{1f}, null, parrafo),
                new BancoCharlaService.Huella(new float[]{1f}, null, "Otras partículas formaron el aire. " + parrafo),
                new BancoCharlaService.Huella(new float[]{1f}, null, "Amo como soy, amo mi nariz aguileña y mi rostro redondo."),
                new BancoCharlaService.Huella(new float[]{1f}, null));
        assertEquals(2, BancoCharlaService.sobreElMismoPasaje(parrafo, vistas));
        assertTrue(BancoCharlaService.sobreElMismoPasaje(parrafo, vistas) >= BancoCharlaService.MAX_POR_PASAJE);
        assertEquals(0, BancoCharlaService.sobreElMismoPasaje(null, vistas));
    }

    @Test
    void elCosenoToleraVectoresVaciosODeOtroTamano() {
        assertEquals(1.0, BancoCharlaService.coseno(new float[]{2f, 0f}, new float[]{5f, 0f}), 1e-9);
        assertEquals(0.0, BancoCharlaService.coseno(new float[]{0f, 0f}, new float[]{1f, 0f}), 1e-9);
        assertEquals(0.0, BancoCharlaService.coseno(new float[]{1f}, new float[]{1f, 0f}), 1e-9);
    }
}
