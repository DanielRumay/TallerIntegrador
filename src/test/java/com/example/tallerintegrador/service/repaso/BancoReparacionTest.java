package com.example.tallerintegrador.service.repaso;

import com.example.tallerintegrador.agents.preguntas.ReactivoReescrito;
import com.example.tallerintegrador.agents.preguntas.ResolvedorCiego.Resolucion;
import com.example.tallerintegrador.service.analitica.PlanDeCharla;
import com.example.tallerintegrador.service.spike.ControlDeCalidadReactivos;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** C15, pregunta 1308: tres alternativas correctas en "¿qué variable debes mantener igual?". */
class BancoReparacionTest {

    private static Map<String, Object> la1308() {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("enunciado", "Quieres saber si más luz solar calienta más un recipiente. ¿Qué variable debes mantener igual?");
        p.put("opciones_o_respuesta", List.of("A) La cantidad de luz solar", "B) La cantidad de dióxido de carbono",
                "C) El tiempo total de observación", "D) El volumen total de aire"));
        p.put("respuesta_correcta", "D) El volumen total de aire");
        p.put("tipo_pregunta", PlanDeCharla.OM);
        p.put(ControlDeCalidadReactivos.VERIFICADO, true);
        return p;
    }

    @Test
    @DisplayName("Juzgar cada alternativa: si B, C y D cumplen, la clave D no es la única")
    void juicioPorAlternativa() {
        var r = new Resolucion(1, 4, true, "el volumen se mantiene", List.of(2, 3, 4));
        assertTrue(r.discrepaCon(4));
        assertEquals(List.of(2, 3), r.otrasCorrectas(4));

        var bien = new Resolucion(1, 4, true, "solo el volumen", List.of(4));
        assertFalse(bien.discrepaCon(4));
        // Sin la lista (respuesta antigua del modelo), manda la elección.
        assertFalse(new Resolucion(1, 4, true, "ok").discrepaCon(4));
        // La clave no está entre las correctas: no se puede reparar cambiando las otras.
        assertEquals(List.of(), new Resolucion(1, 2, false, "x", List.of(2)).otrasCorrectas(4));
    }

    @Test
    void laResolucionSeparaAprobadasYDefectos() {
        var p = la1308();
        var otra = la1308();
        var revision = BancoCharlaService.revisarResoluciones(List.of(p, otra), Map.of(1, 4, 2, 4),
                List.of(new Resolucion(1, 4, true, "tres cumplen", List.of(2, 3, 4)), new Resolucion(2, 4, true, "ok", List.of(4))));

        assertEquals(List.of(otra), revision.aprobadas());
        assertEquals(1, revision.defectos().size());
        assertTrue(revision.defectos().get(0).reparable());
        assertEquals(List.of(2, 3), revision.defectos().get(0).otrasCorrectas());
    }

    @Test
    @DisplayName("La reparación solo vale si cambia exactamente las alternativas pedidas y no toca la correcta")
    void aplicaLaReparacion() {
        var p = la1308();
        var buena = new ReactivoReescrito(String.valueOf(p.get("enunciado")), List.of("La cantidad de luz solar",
                "La temperatura que marca el termómetro", "La hora del día, que puede ser distinta en cada prueba",
                "El volumen total de aire"), "Se reescribieron B y C como errores típicos.");

        var reparada = BancoCharlaService.aplicarReparacion(p, buena, 4, List.of(2, 3));
        assertNotNull(reparada);
        assertEquals("D) El volumen total de aire", reparada.get("respuesta_correcta"));
        assertEquals("B) La temperatura que marca el termómetro", ((List<?>) reparada.get("opciones_o_respuesta")).get(1));
        assertEquals(true, reparada.get("reparada"));
        assertFalse(reparada.containsKey(ControlDeCalidadReactivos.VERIFICADO), "hay que volver a verificarla");
        assertEquals(true, p.get(ControlDeCalidadReactivos.VERIFICADO), "la original no se toca");

        var tocoLaCorrecta = new ReactivoReescrito("x", List.of("La cantidad de luz solar", "Otra B", "Otra C", "El volumen del aire"), "");
        assertNull(BancoCharlaService.aplicarReparacion(p, tocoLaCorrecta, 4, List.of(2, 3)));

        var dejoUnaIgual = new ReactivoReescrito("x", List.of("La cantidad de luz solar", "Otra B",
                "El tiempo total de observación", "El volumen total de aire"), "");
        assertNull(BancoCharlaService.aplicarReparacion(p, dejoUnaIgual, 4, List.of(2, 3)));

        var tocoOtra = new ReactivoReescrito("x", List.of("Otra A", "Otra B", "Otra C", "El volumen total de aire"), "");
        assertNull(BancoCharlaService.aplicarReparacion(p, tocoOtra, 4, List.of(2, 3)));

        var menos = new ReactivoReescrito("x", List.of("Otra B", "Otra C", "El volumen total de aire"), "");
        assertNull(BancoCharlaService.aplicarReparacion(p, menos, 4, List.of(2, 3)));
    }
}
