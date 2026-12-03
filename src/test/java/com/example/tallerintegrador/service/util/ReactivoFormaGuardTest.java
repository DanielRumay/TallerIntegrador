package com.example.tallerintegrador.service.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Casos reales de la revisión de C20 (02/12/2026). */
class ReactivoFormaGuardTest {

    private static Map<String, Object> p(String tipo, String enunciado, List<String> opciones, String clave) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("tipo_pregunta", tipo);
        p.put("enunciado", enunciado);
        p.put("opciones_o_respuesta", opciones);
        p.put("respuesta_correcta", clave);
        return p;
    }

    @Test
    @DisplayName("Verdadero o falso: se rechaza la afirmación falsa por un absoluto y pasa la que es falsa por una idea")
    void verdaderoFalsoSinAbsolutos() {
        List<String> vf = List.of("VERDADERO", "FALSO");
        assertThat(ReactivoFormaGuard.motivoDeRechazo(p("VERDADERO_FALSO",
                "El calentamiento global es un proceso natural que siempre resulta peligroso para los seres vivos.", vf, "FALSO"))).contains("siempre");
        assertThat(ReactivoFormaGuard.motivoDeRechazo(p("VERDADERO_FALSO",
                "La conducción térmica ocurre exclusivamente en materiales sólidos.", vf, "FALSO"))).contains("exclusivamente");
        assertThat(ReactivoFormaGuard.motivoDeRechazo(p("VERDADERO_FALSO",
                "Si un material es un mal conductor, el calor llega al otro extremo en un tiempo muy corto.", vf, "FALSO"))).isNull();
    }

    @Test
    @DisplayName("Verdadero o falso: la clave '2. FALSO' queda 'FALSO'")
    void limpiaLaClave() {
        Map<String, Object> q = p("VERDADERO_FALSO", "El metal conduce el calor.", List.of("VERDADERO", "FALSO"), "2. FALSO");
        ReactivoFormaGuard.corregir(q);
        assertThat(q.get("respuesta_correcta")).isEqualTo("FALSO");
    }

    @Test
    @DisplayName("Abierta: la clave copiada de la plantilla se reemplaza por la rúbrica real (C27)")
    void claveDePlantilla() {
        String rubrica = "Rubrica: 1. Señalar que el público solo percibe voces. 2. Explicar que los títeres son siluetas.";
        Map<String, Object> q = p("ABIERTA", "¿Por qué esta afirmación es incorrecta?", List.of(rubrica),
                "Rubrica: 1. criterio1. 2. criterio2.");
        ReactivoFormaGuard.corregir(q);
        assertThat(q.get("respuesta_correcta")).isEqualTo(rubrica);
    }

    @Test
    @DisplayName("Opción múltiple: se rechaza un distractor con absoluto; en la clave no cuenta")
    void distractoresSinAbsolutos() {
        assertThat(ReactivoFormaGuard.motivoDeRechazo(p("OPCION_MULTIPLE", "¿Para qué sirve promediar?",
                List.of("A) Demostrar que el tiempo es idéntico siempre", "B) Reducir el efecto de un error en una medición"),
                "B) Reducir el efecto de un error en una medición"))).isNotNull();
        assertThat(ReactivoFormaGuard.motivoDeRechazo(p("OPCION_MULTIPLE", "¿Qué controla mejor la temperatura externa?",
                List.of("Poner todas las botellas en el mismo lugar", "Usar otro termómetro"),
                "Poner todas las botellas en el mismo lugar"))).isNull();
        assertThat(ReactivoFormaGuard.motivoDeRechazo(p("OPCION_MULTIPLE", "¿Por qué el mismo tamaño?",
                List.of("A) Para que influya únicamente el material", "B) Para que la canica caiga antes"),
                "A) Para que influya únicamente el material"))).isNull();
    }

    @Test
    @DisplayName("Respuesta abierta: una sola pregunta y como máximo dos criterios")
    void abiertaUnaPreguntaDosCriterios() {
        List<String> dos = List.of("Rubrica: 1. Explica que permite comparar. 2. Indica que evita opiniones.");
        List<String> tres = List.of("Rubrica: 1. Señala la contradicción. 2. Explica el efecto del CO2. 3. Concluye que es válida.");
        assertThat(ReactivoFormaGuard.motivoDeRechazo(p("ABIERTA",
                "¿Por qué es importante anotar los resultados? ¿Cómo ayuda esto a revisar la hipótesis?", dos, dos.get(0)))).contains("más de una pregunta");
        assertThat(ReactivoFormaGuard.motivoDeRechazo(p("ABIERTA",
                "¿Qué partes debe explicar mejor Alexander en su cartel? Menciona dos.", tres, tres.get(0)))).contains("3 criterios");
        assertThat(ReactivoFormaGuard.motivoDeRechazo(p("ABIERTA",
                "¿Qué partes debe explicar mejor Alexander en su cartel? Menciona dos.", dos, dos.get(0)))).isNull();
        // Una temperatura como "21 °C" o un decimal no cuentan como criterio numerado.
        List<String> conDatos = List.of("Rubrica: 1. Compara 21 °C con 31 °C. 2. Usa 2.5 g de bicarbonato.");
        assertThat(ReactivoFormaGuard.criterios(p("ABIERTA", "¿Qué cambió?", conDatos, conDatos.get(0)))).isEqualTo(2);
    }

    @Test
    @DisplayName("Detección de errores: se quita el '¿Es correcta esta afirmación?' del final")
    void quitaElCierreSobrante() {
        Map<String, Object> q = p("DETECCION_ERRORES",
                "La unidad oficial de temperatura es el grado Celsius. ¿Es correcta esta afirmación?", List.of("grado Celsius"), "kelvin");
        ReactivoFormaGuard.corregir(q);
        assertThat(q.get("enunciado")).isEqualTo("La unidad oficial de temperatura es el grado Celsius.");
        assertThat(ReactivoFormaGuard.motivoDeRechazo(q)).isNull();
    }
}
