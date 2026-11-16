package com.example.tallerintegrador.service.analitica;

import com.example.tallerintegrador.entidades.postgres.DominioConceptoAlumno;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NivelDeLogroTest {

    private static final LocalDateTime AHORA = LocalDateTime.of(2026, 11, 12, 10, 0);

    private static DominioConceptoAlumno fila(String bloom, double p, int obs, Integer dias, int haceDias) {
        DominioConceptoAlumno d = new DominioConceptoAlumno();
        d.setNivelBloom(bloom);
        d.setProbabilidadDominio(p);
        d.setObservaciones(obs);
        d.setDiasConEvidencia(dias);
        d.setFechaActualizacion(AHORA.minusDays(haceDias));
        return d;
    }

    @Test
    @DisplayName("Acertar solo preguntas de Comprender no es logro esperado")
    void soloPreguntasFacilesNoBastan() {
        var e = NivelDeLogro.evaluar(List.of(fila("Comprender", 0.95, 6, 3, 1)), AHORA);
        assertEquals(NivelDeLogro.Logro.PROCESO, e.logro());
        assertFalse(e.alcanzado());
        assertEquals("EN_PROGRESO", e.nivelLegado());
    }

    @Test
    @DisplayName("Aplicar bien en dos días distintos sí es logro esperado; Analizar lo vuelve destacado")
    void aplicarEnDosDiasYAnalizar() {
        var esperado = NivelDeLogro.evaluar(List.of(fila("Comprender", 0.9, 2, 1, 1), fila("Aplicar", 0.85, 3, 2, 1)), AHORA);
        assertEquals(NivelDeLogro.Logro.ESPERADO, esperado.logro());
        assertEquals("Aplicar", esperado.nivelBloomMaximo());
        var destacado = NivelDeLogro.evaluar(List.of(fila("Aplicar", 0.85, 3, 2, 1), fila("Analizar", 0.9, 2, 2, 1)), AHORA);
        assertEquals(NivelDeLogro.Logro.DESTACADO, destacado.logro());
    }

    @Test
    @DisplayName("Un buen resultado en una sola sesión todavía no es logro esperado")
    void unSoloDiaNoBasta() {
        var e = NivelDeLogro.evaluar(List.of(fila("Aplicar", 0.95, 5, 1, 0)), AHORA);
        assertEquals(NivelDeLogro.Logro.PROCESO, e.logro());
    }

    @Test
    @DisplayName("Sin evidencia reciente, el logro pasa a 'para repasar'")
    void caducaSinEvidenciaReciente() {
        var e = NivelDeLogro.evaluar(List.of(fila("Aplicar", 0.9, 4, 3, 30)), AHORA);
        assertEquals(NivelDeLogro.Logro.PARA_REPASAR, e.logro());
        assertFalse(e.alcanzado());
    }

    @Test
    @DisplayName("Con menos de tres respuestas no se afirma nada")
    void pocasRespuestas() {
        var e = NivelDeLogro.evaluar(List.of(fila("Analizar", 0.99, 2, 2, 0)), AHORA);
        assertEquals(NivelDeLogro.Logro.SIN_DATOS, e.logro());
        assertEquals("DATOS_INSUFICIENTES", e.nivelLegado());
    }

    @Test
    void reconoceLosNivelesDeBloomEscritosDeVariasFormas() {
        assertEquals(3, NivelDeLogro.orden("APLICAR"));
        assertEquals(4, NivelDeLogro.orden("Análisis"));
        assertEquals(5, NivelDeLogro.orden("evaluate"));
        assertEquals(0, NivelDeLogro.orden(null));
    }

    @Test
    @DisplayName("Acertar por azar pesa según el formato: verdadero o falso más que una respuesta escrita")
    void azarSegunElFormato() {
        assertEquals(0.5, ConocimientoBktService.adivinanzaPara("VERDADERO_FALSO"));
        assertTrue(ConocimientoBktService.adivinanzaPara("ABIERTA") < ConocimientoBktService.adivinanzaPara("OPCION_MULTIPLE"));
        double tras = ConocimientoBktService.actualizarProbabilidad(0.3, true, ConocimientoBktService.adivinanzaPara("VERDADERO_FALSO"));
        double trasEscrita = ConocimientoBktService.actualizarProbabilidad(0.3, true, ConocimientoBktService.adivinanzaPara("ABIERTA"));
        assertTrue(tras < trasEscrita, "acertar un verdadero o falso debe convencer menos que acertar por escrito");
    }
}
