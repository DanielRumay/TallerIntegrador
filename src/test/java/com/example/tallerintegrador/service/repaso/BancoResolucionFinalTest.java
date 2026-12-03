package com.example.tallerintegrador.service.repaso;

import com.example.tallerintegrador.agents.preguntas.ResolvedorCiego.Resolucion;
import com.example.tallerintegrador.service.analitica.PlanDeCharla;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** C14: una cuenta mal hecha y una clave que no respondía pasaron al banco. */
class BancoResolucionFinalTest {

    private static Map<String, Object> pregunta(String tipo, String clave, String... opciones) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("enunciado", "¿Cuántas mediciones registras cada 5 minutos hasta los 30, con la inicial?");
        p.put("opciones_o_respuesta", List.of(opciones));
        p.put("respuesta_correcta", clave);
        p.put("tipo_pregunta", tipo);
        return p;
    }

    @Test
    void ubicaLaClaveSinImportarLetraNiTildes() {
        var om = pregunta(PlanDeCharla.OM, "B) Siete mediciones", "A) Seis mediciones", "B) Siete mediciones", "C) Una", "D) Treinta");
        var vf = pregunta(PlanDeCharla.VF, "FALSO", "VERDADERO", "FALSO");
        var abierta = pregunta(PlanDeCharla.AB, "Rúbrica", "Rúbrica: explica");

        assertEquals(2, BancoCharlaService.indiceDeLaClave(om));
        assertEquals(2, BancoCharlaService.indiceDeLaClave(vf));
        assertEquals(0, BancoCharlaService.indiceDeLaClave(abierta));
    }

    @Test
    @DisplayName("Se descarta si la resolución sin clave elige otra alternativa o ve dos defendibles")
    void aplicaLasResoluciones() {
        var bien = pregunta(PlanDeCharla.OM, "B) Siete", "A) Seis", "B) Siete");
        var cuentaMal = pregunta(PlanDeCharla.OM, "A) Seis", "A) Seis", "B) Siete");
        var ambigua = pregunta(PlanDeCharla.OM, "A) Una", "A) Una", "B) Otra");
        var sinResolver = pregunta(PlanDeCharla.OM, "A) Una", "A) Una", "B) Otra");

        var salida = BancoCharlaService.aplicarResoluciones(List.of(bien, cuentaMal, ambigua, sinResolver),
                Map.of(1, 2, 2, 1, 3, 1, 4, 1),
                List.of(new Resolucion(1, 2, true, "ok"), new Resolucion(2, 2, true, "son siete con la inicial"),
                        new Resolucion(3, 1, false, "las dos sirven")));

        assertEquals(List.of(bien, sinResolver), salida);
    }

    @Test
    @DisplayName("En opción múltiple se descarta si es menos exigente que lo pedido; si es más, se conserva")
    void nivelQueNoCoincide() {
        var om = pregunta(PlanDeCharla.OM, "A) x", "A) x", "B) y");
        om.put("dominio_cognitivo", "Conocer");
        om.put("dominio_estimado", "Aplicar");
        var igual = pregunta(PlanDeCharla.OM, "A) x", "A) x", "B) y");
        igual.put("dominio_cognitivo", "Conocer");
        igual.put("dominio_estimado", "conocer");
        var sinEstimar = pregunta(PlanDeCharla.OM, "A) x", "A) x", "B) y");
        sinEstimar.put("dominio_cognitivo", "Conocer");
        var abierta = pregunta(PlanDeCharla.AB, "r", "r");
        abierta.put("dominio_cognitivo", "Razonar");
        abierta.put("dominio_estimado", "Aplicar");

        // Se pidió Conocer y se estimó Aplicar: más exigente, se conserva (C16).
        assertFalse(BancoCharlaService.nivelNoCoincide(om));
        var masFacil = pregunta(PlanDeCharla.OM, "A) x", "A) x", "B) y");
        masFacil.put("dominio_cognitivo", "Aplicar");
        masFacil.put("dominio_estimado", "Conocer");
        assertTrue(BancoCharlaService.nivelNoCoincide(masFacil));
        assertFalse(BancoCharlaService.nivelNoCoincide(igual));
        assertFalse(BancoCharlaService.nivelNoCoincide(sinEstimar));
        assertFalse(BancoCharlaService.nivelNoCoincide(abierta));
    }

    @Test
    @DisplayName("Sin la marca del verificador, la pregunta cuenta como no verificada")
    void sinVerificar() {
        var p = pregunta(PlanDeCharla.OM, "A) x", "A) x", "B) y");
        assertTrue(BancoCharlaService.sinVerificar(p));
        p.put(com.example.tallerintegrador.service.spike.ControlDeCalidadReactivos.VERIFICADO, true);
        assertFalse(BancoCharlaService.sinVerificar(p));
    }
}
