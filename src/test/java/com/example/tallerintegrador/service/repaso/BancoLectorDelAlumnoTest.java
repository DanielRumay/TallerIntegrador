package com.example.tallerintegrador.service.repaso;

import com.example.tallerintegrador.agents.preguntas.LectorDelAlumno.Lectura;
import com.example.tallerintegrador.service.analitica.PlanDeCharla;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** C13: "Si Sebastián aplica esta modificación de temperatura..." nunca decía cuál modificación. */
class BancoLectorDelAlumnoTest {

    private static Map<String, Object> pregunta(String enunciado, String textoBase) {
        Map<String, Object> p = new LinkedHashMap<>();
        if (textoBase != null) p.put("texto_base", textoBase);
        p.put("enunciado", enunciado);
        p.put("opciones_o_respuesta", List.of("A) Primera", "B) Segunda"));
        p.put("respuesta_correcta", "A) Primera");
        p.put("justificacion_pregunta", "La explicación no la ve el alumno al responder.");
        p.put("tipo_pregunta", PlanDeCharla.OM);
        return p;
    }

    @Test
    @DisplayName("El listado tiene lo que ve el alumno: texto base, enunciado y alternativas, sin clave ni explicación")
    void listadoComoAlumno() {
        String s = BancoCharlaService.listadoComoAlumno(List.of(pregunta("¿Qué ocurre?", "Sebastián calienta tres varillas.")));

        assertTrue(s.contains("TEXTO BASE: Sebastián calienta tres varillas."));
        assertTrue(s.contains("ENUNCIADO: ¿Qué ocurre?"));
        assertTrue(s.contains("  - Primera"));
        assertFalse(s.contains("A) Primera"), "sin la letra: no delata el orden");
        assertFalse(s.contains("explicación"));
        assertFalse(s.contains("respuesta_correcta"));
    }

    @Test
    void descartaLasQueNoSeEntiendenSolas() {
        var buena = pregunta("¿Qué conduce mejor el calor, el aluminio o el vidrio?", null);
        var mala = pregunta("Si Sebastián aplica esta modificación de temperatura, ¿qué ocurrirá?", null);

        var salida = BancoCharlaService.aplicarLecturas(List.of(buena, mala),
                List.of(new Lectura(1, true, ""), new Lectura(2, false, "no dice qué modificación")));

        assertEquals(List.of(buena), salida);
    }

    @Test
    void sinLecturaDeUnaPreguntaSeConserva() {
        var a = pregunta("¿Uno?", null);
        var b = pregunta("¿Dos?", null);
        assertEquals(List.of(a, b), BancoCharlaService.aplicarLecturas(List.of(a, b), List.of(new Lectura(1, true, null))));
    }
}
