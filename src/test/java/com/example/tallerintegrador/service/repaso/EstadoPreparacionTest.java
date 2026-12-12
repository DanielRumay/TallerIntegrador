package com.example.tallerintegrador.service.repaso;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EstadoPreparacionTest {

    @SuppressWarnings("unchecked")
    private static String estado(Map<String, Object> r, int i) {
        return (String) ((List<Map<String, Object>>) r.get("etapas")).get(i).get("estado");
    }

    @Test
    void esperaDetrasDeOtraSemana() {
        // Delante va el mapa del material 5 de otra semana; los cuatro de la semana 2 esperan.
        List<String> cola = List.of("mapa:5", "banco:9:1", "mapa:7", "banco:2:1", "clase:2:1", "hojas:7:1");
        Map<String, Object> r = EstadoPreparacion.calcular(2L, Set.of("7"), cola, "mapa:5");
        assertEquals(true, r.get("activo"));
        assertEquals(2, r.get("delante"));
        assertEquals(EstadoPreparacion.EN_COLA, estado(r, 1));
        assertEquals(EstadoPreparacion.EN_COLA, estado(r, 4));
    }

    @Test
    void mapaHechoYBancoEnCurso() {
        List<String> cola = List.of("banco:2:1", "clase:2:1", "hojas:7:1");
        Map<String, Object> r = EstadoPreparacion.calcular(2L, Set.of("7"), cola, "banco:2:1");
        assertEquals(0, r.get("delante"));
        assertEquals(EstadoPreparacion.HECHO, estado(r, 1));
        assertEquals(EstadoPreparacion.EN_CURSO, estado(r, 2));
        assertEquals(EstadoPreparacion.EN_COLA, estado(r, 3));
    }

    @Test
    void nadaPendienteNoEstaActivo() {
        Map<String, Object> r = EstadoPreparacion.calcular(2L, Set.of("7"), List.of("mapa:5"), "mapa:5");
        assertEquals(false, r.get("activo"));
        assertEquals(0, r.get("delante"));
    }

    @Test
    void mientrasSeGuardaLoDemasEspera() {
        // Aún no hay nada en la fila: la subida misma está en curso.
        Map<String, Object> r = EstadoPreparacion.calcular(2L, Set.of(), List.of(), null, true);
        assertEquals(true, r.get("activo"));
        assertEquals(EstadoPreparacion.EN_CURSO, estado(r, 0));
        assertEquals(EstadoPreparacion.EN_COLA, estado(r, 1));
        assertEquals(EstadoPreparacion.EN_COLA, estado(r, 4));
    }

    @Test
    void sumaLoQueVaDelanteYDescuentaLoQueLlevaElActual() {
        // Cada trabajo estima 100 s; el actual (de otra semana) ya lleva 60 s.
        var t = new EstadoPreparacion.Tiempos(k -> 100, 60, 0, 0);
        List<String> cola = List.of("mapa:5", "banco:2:1", "clase:2:1", "mapa:9");
        Map<String, Object> r = EstadoPreparacion.calcular(2L, Set.of("7"), cola, "mapa:5", false, t);
        // 40 (lo que le falta al actual) + 100 + 100; el mapa:9 va después y no cuenta.
        assertEquals(240L, r.get("segundosRestantes"));
    }

    @Test
    void mientrasSeGuardaEsperaLoMasLargoYLuegoSusFases() {
        var t = new EstadoPreparacion.Tiempos(k -> 100, 0, 300, 500);
        Map<String, Object> r = EstadoPreparacion.calcular(2L, Set.of(), List.of("mapa:5"), "mapa:5", true, t);
        // Guardar (300) va en paralelo con la fila (100): manda lo más largo, y después sus 500.
        assertEquals(800L, r.get("segundosRestantes"));
    }

    @Test
    void estimadorAjustaElPromedioPorPagina() {
        EstimadorTiempos e = new EstimadorTiempos();
        e.recordarPaginas(7L, 10);
        double antes = e.estimar("mapa:7");
        e.registrar("mapa:7", 10 * 100);   // 100 s por página, más lento que el valor inicial
        assertEquals(true, e.estimar("mapa:7") > antes);
        assertEquals(EstimadorTiempos.tipo("hojas-rehacer:7"), "hojas");
        assertEquals(EstimadorTiempos.tipo("imagen:3"), "otro");
    }
}
