package com.example.tallerintegrador.service.repaso;

import com.example.tallerintegrador.entidades.postgres.PreguntaBanco;
import com.example.tallerintegrador.service.analitica.PlanDeCharla;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;

class BancoCharlaServiceTest {

    private static PreguntaBanco b(String tipo, String bloom, int entregas) {
        PreguntaBanco p = new PreguntaBanco();
        p.setTipo(tipo);
        p.setBloom(bloom);
        p.setEntregas(entregas);
        p.setPreguntaJson("{}");
        return p;
    }

    private static List<PreguntaBanco> bancoPrimaria() {
        List<PreguntaBanco> l = new ArrayList<>();
        for (var c : BancoCharlaService.CELDAS_PRIMARIA) for (int i = 0; i < 6; i++) l.add(b(c.tipo(), c.bloom(), 0));
        return l;
    }

    @Test
    @DisplayName("Con seis por celda, cualquier primera charla de primaria se arma con el banco")
    void alcanzaParaCualquierPlan() {
        for (int semilla = 0; semilla < 50; semilla++) {
            var plan = PlanDeCharla.armar(true, null, new Random(semilla));
            assertThat(BancoCharlaService.elegir(bancoPrimaria(), plan, new Random(semilla))).hasSize(plan.size());
        }
    }

    @Test
    @DisplayName("Si falta una celda, no se arma: la charla se genera en el momento")
    void siFaltaNoArma() {
        var plan = List.of(new PlanDeCharla.Paso(PlanDeCharla.OM, "Comprender"), new PlanDeCharla.Paso(PlanDeCharla.DE, "Analizar"));
        assertThat(BancoCharlaService.elegir(bancoPrimaria(), plan, new Random(1))).isNull();
    }

    @Test
    @DisplayName("Prefiere las preguntas menos entregadas, para repartir el banco entre compañeros")
    void prefiereLasMenosUsadas() {
        var usada = b(PlanDeCharla.VF, "Comprender", 9);
        var nueva = b(PlanDeCharla.VF, "Comprender", 0);
        var elegidas = BancoCharlaService.elegir(List.of(usada, nueva), List.of(new PlanDeCharla.Paso(PlanDeCharla.VF, "Comprender")), new Random(3));
        assertThat(elegidas).containsExactly(nueva);
    }

    @Test
    @DisplayName("Mezcla las alternativas, las vuelve a etiquetar y la clave sigue a su texto")
    void mezclaYConservaLaClave() {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("tipo_pregunta", PlanDeCharla.OM);
        p.put("opciones_o_respuesta", List.of("A) Los niños", "B) La casa", "C) El parque", "D) Mi hermano"));
        p.put("respuesta_correcta", "A) Los niños");
        Set<String> primeras = new HashSet<>();
        for (int s = 0; s < 20; s++) {
            Map<String, Object> m = BancoCharlaService.mezclarAlternativas(p, new Random(s));
            @SuppressWarnings("unchecked") List<String> ops = (List<String>) m.get("opciones_o_respuesta");
            assertThat(ops).allMatch(o -> o.matches("^[A-D]\\) .+"));
            assertThat(ops).contains((String) m.get("respuesta_correcta"));
            assertThat((String) m.get("respuesta_correcta")).endsWith("Los niños");
            primeras.add(ops.get(0));
        }
        assertThat(primeras).hasSizeGreaterThan(1);
    }

    @Test
    @DisplayName("Los nodos esenciales se reparten entre las celdas para cubrir todo el mapa")
    void repartoDeNodos() {
        List<String> nodos = List.of("átomo", "núcleo", "protón", "neutrón", "electrón", "fuerza nuclear", "fisión", "radiactividad");
        Set<String> cubiertos = new HashSet<>();
        for (int i = 0; i < 4; i++) cubiertos.addAll(Arrays.asList(BancoCharlaService.temaDeCelda(nodos, i, 4, "x").split(", ")));
        assertThat(cubiertos).containsAll(nodos);
        assertThat(BancoCharlaService.temaDeCelda(List.of(), 0, 4, "El sujeto")).isEqualTo("El sujeto");
    }

    @Test
    @DisplayName("Charla de un tipo: solo ese tipo, las menos entregadas y de lo sencillo a lo exigente")
    void deUnTipoFiltraYOrdena() {
        List<PreguntaBanco> banco = new ArrayList<>(List.of(
                b(PlanDeCharla.VF, "Comprender", 0), b(PlanDeCharla.OM, "Analizar", 0), b(PlanDeCharla.OM, "Comprender", 0),
                b(PlanDeCharla.OM, "Aplicar", 7), b(PlanDeCharla.OM, "Aplicar", 0), b(PlanDeCharla.AB, "Evaluar", 0)));
        var elegidas = BancoCharlaService.elegirDeUnTipo(banco, PlanDeCharla.OM, 3, new Random(5));
        assertThat(elegidas).hasSize(3).allMatch(p -> PlanDeCharla.OM.equals(p.getTipo())).allMatch(p -> p.getEntregas() == 0);
        assertThat(elegidas).extracting(PreguntaBanco::getBloom).containsExactly("Comprender", "Aplicar", "Analizar");
    }

    @Test
    @DisplayName("Charla de un tipo: si hay menos que las pedidas entrega las que hay, y ninguna si no hay de ese tipo")
    void deUnTipoConPocas() {
        var banco = List.of(b(PlanDeCharla.VF, "Comprender", 0), b(PlanDeCharla.VF, "Aplicar", 2));
        assertThat(BancoCharlaService.elegirDeUnTipo(banco, PlanDeCharla.VF, 5, new Random(1))).hasSize(2);
        assertThat(BancoCharlaService.elegirDeUnTipo(banco, PlanDeCharla.AB, 5, new Random(1))).isEmpty();
    }

    @Test
    @DisplayName("Charla de un tipo: primero las que el alumno no vio; las vistas solo completan si faltan")
    void deUnTipoEvitaLasYaVistas() {
        var vista1 = b(PlanDeCharla.VF, "Comprender", 0);
        var vista2 = b(PlanDeCharla.VF, "Aplicar", 0);
        var nueva1 = b(PlanDeCharla.VF, "Comprender", 5);
        var nueva2 = b(PlanDeCharla.VF, "Aplicar", 8);
        var banco = List.of(vista1, vista2, nueva1, nueva2);
        java.util.function.Predicate<PreguntaBanco> yaVista = p -> p == vista1 || p == vista2;
        assertThat(BancoCharlaService.elegirDeUnTipo(banco, PlanDeCharla.VF, 2, new Random(2), yaVista))
                .containsExactlyInAnyOrder(nueva1, nueva2);
        assertThat(BancoCharlaService.elegirDeUnTipo(banco, PlanDeCharla.VF, 3, new Random(2), yaVista))
                .hasSize(3).contains(nueva1, nueva2);
    }

    @Test
    @DisplayName("Charla de un tipo: con tres o más sin ver, nunca mete una ya vista")
    void deUnTipoConSuficientesNoRepite() {
        var vista = b(PlanDeCharla.VF, "Comprender", 0);
        var n1 = b(PlanDeCharla.VF, "Comprender", 3);
        var n2 = b(PlanDeCharla.VF, "Aplicar", 4);
        var n3 = b(PlanDeCharla.VF, "Analizar", 5);
        var banco = List.of(vista, n1, n2, n3);
        assertThat(BancoCharlaService.elegirDeUnTipo(banco, PlanDeCharla.VF, 5, new Random(3), p -> p == vista))
                .containsExactlyInAnyOrder(n1, n2, n3);
    }

    @Test
    @DisplayName("Charla de un tipo: si el alumno ya las vio todas, no se entrega ninguna (tipo completo)")
    void deUnTipoCompletoNoEntregaNada() {
        var banco = List.of(b(PlanDeCharla.VF, "Comprender", 1), b(PlanDeCharla.VF, "Aplicar", 1), b(PlanDeCharla.VF, "Analizar", 1));
        assertThat(BancoCharlaService.elegirDeUnTipo(banco, PlanDeCharla.VF, 5, new Random(4), p -> true)).isEmpty();
    }
}
