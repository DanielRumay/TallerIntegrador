package com.example.tallerintegrador.service.repaso;

import com.example.tallerintegrador.agents.repaso.ConstructorMapa;
import com.example.tallerintegrador.service.rag.SegmentadorDocumentoService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class MapaConceptualServiceTest {

    private static final String MATERIAL = """
            El átomo. Toda la materia está formada por átomos. En el centro del átomo está el núcleo.
            El núcleo atómico. El núcleo está formado por protones y neutrones. Los protones tienen carga positiva.
            """;

    private static ConstructorMapa.Nodo nodo(String nombre, String importancia, String evidencia, String seccion) {
        return new ConstructorMapa.Nodo(nombre, "CONCEPTO", importancia, "definición", evidencia, seccion);
    }

    @Test
    @DisplayName("Une los mapas de cada bloque por nombre, conserva la importancia más alta y une las relaciones")
    void fusionaPorNombre() {
        var a = new ConstructorMapa.MapaParcial(
                List.of(nodo("Átomo", "ESENCIAL", "Toda la materia está formada por átomos", "El átomo"),
                        nodo("Núcleo", "APOYO", "En el centro del átomo está el núcleo", "El átomo")),
                List.of(new ConstructorMapa.Relacion("Átomo", "Núcleo", "contiene")), List.of(), List.of());
        var b = new ConstructorMapa.MapaParcial(
                List.of(nodo("nucleo", "ESENCIAL", "El núcleo está formado por protones y neutrones", "El núcleo atómico"),
                        nodo("Protón", "ESENCIAL", "Los protones tienen carga positiva", "El núcleo atómico")),
                List.of(new ConstructorMapa.Relacion("Núcleo", "Protón", "contiene"), new ConstructorMapa.Relacion("Átomo", "Núcleo", "contiene")),
                List.of("¿Qué carga tiene el protón?"), List.of());

        Map<String, Object> mapa = MapaConceptualService.fusionar(List.of(a, b), MATERIAL, List.of(
                new SegmentadorDocumentoService.Seccion("El átomo", "Toda la materia está formada por átomos. En el centro del átomo está el núcleo.", 1),
                new SegmentadorDocumentoService.Seccion("El núcleo atómico", "El núcleo está formado por protones y neutrones. Los protones tienen carga positiva.", 2),
                new SegmentadorDocumentoService.Seccion("Bibliografía", "Pérez, J. (2010). Física para todos. Lima.", 3)));

        List<?> nodos = (List<?>) mapa.get("nodos");
        assertThat(nodos).hasSize(3);
        assertThat(((Map<?, ?>) nodos.get(1)).get("importancia")).isEqualTo("ESENCIAL");
        assertThat((List<?>) mapa.get("relaciones")).hasSize(2);
        assertThat(mapa.get("preguntasDelMaterial")).isEqualTo(List.of("¿Qué carga tiene el protón?"));
        assertThat(mapa.get("nodosSinEvidencia")).isEqualTo(0);
        assertThat(mapa.get("seccionesCubiertas")).isEqualTo(2);
    }

    @Test
    @DisplayName("Un nodo cuya cita no está en el material queda marcado como sin respaldo")
    void detectaCitasInventadas() {
        var p = new ConstructorMapa.MapaParcial(
                List.of(nodo("Electrón", "ESENCIAL", "Los electrones giran en órbitas perfectas alrededor del núcleo", "El átomo")),
                List.of(), List.of(), List.of());
        Map<String, Object> mapa = MapaConceptualService.fusionar(List.of(p), MATERIAL, List.of(new SegmentadorDocumentoService.Seccion("El átomo", MATERIAL, 1)));
        assertThat(mapa.get("nodosSinEvidencia")).isEqualTo(1);
    }

    @Test
    @DisplayName("Tolera una tilde o un signo cambiado en la cita")
    void citaTolerante() {
        String fuente = MapaConceptualService.normalizar(MATERIAL);
        assertThat(MapaConceptualService.citaEnMaterial("el nucleo esta formado por protones y neutrones!", fuente)).isTrue();
        assertThat(MapaConceptualService.citaEnMaterial("el núcleo es una pelota de energía pura", fuente)).isFalse();
    }

    @Test
    @DisplayName("Una obra larga se parte en bloques sin perder texto, con un tope")
    void bloques() {
        var secciones = List.of(new SegmentadorDocumentoService.Seccion("Uno", "a".repeat(9000), 1),
                new SegmentadorDocumentoService.Seccion("Dos", "b".repeat(9000), 2),
                new SegmentadorDocumentoService.Seccion("Tres", "c".repeat(30000), 3));
        List<String> b = MapaConceptualService.bloques(secciones, 12_000, 150);
        assertThat(String.join("", b).replaceAll("[^abc]", "")).hasSize(48000);
        assertThat(b).allMatch(x -> x.length() <= 12_000);
        assertThat(MapaConceptualService.bloques(secciones, 12_000, 2)).hasSize(2);
    }

    private static final String FICHA = """
            Alexander registra los datos. A medida que transcurre el tiempo, la temperatura en el interior de la botella se incrementa.
            Llega a la conclusión de que la hipótesis planteada no es válida y esto ha sido demostrado en los datos de la tabla.
            """;

    private static ConstructorMapa.Contradiccion contradiccion(String citaDatos, String seEnsena) {
        return new ConstructorMapa.Contradiccion("Conclusión de Alexander", "la temperatura sube con más CO2",
                "la hipótesis no es válida", citaDatos, "la hipótesis planteada no es válida y esto ha sido demostrado", seEnsena,
                "La temperatura sube al aumentar el CO2, así que la hipótesis de Alexander se cumple.");
    }

    @Test
    @DisplayName("Una contradicción del material solo vale si sus dos citas están en el material")
    void contradiccionConCitas() {
        var real = new ConstructorMapa.MapaParcial(List.of(), List.of(), List.of(),
                List.of(contradiccion("la temperatura en el interior de la botella se incrementa", "DATOS")));
        var inventada = new ConstructorMapa.MapaParcial(List.of(), List.of(), List.of(),
                List.of(contradiccion("el termómetro marcaba siempre veintiún grados exactos", "DATOS")));
        var secciones = List.of(new SegmentadorDocumentoService.Seccion("Ficha", FICHA, 1));
        List<?> conReal = (List<?>) MapaConceptualService.fusionar(List.of(real), FICHA, secciones).get("contradicciones");
        assertThat(conReal).hasSize(1);
        assertThat(((Map<?, ?>) conReal.get(0)).get("seEnsena")).isEqualTo("DATOS");
        assertThat((List<?>) MapaConceptualService.fusionar(List.of(inventada), FICHA, secciones).get("contradicciones")).isEmpty();
    }

    @Test
    @DisplayName("Las aclaraciones dicen qué enseñar, o que no se evalúe el punto")
    @SuppressWarnings("unchecked")
    void aclaraciones() {
        var p = new ConstructorMapa.MapaParcial(List.of(), List.of(), List.of(),
                List.of(contradiccion("la temperatura en el interior de la botella se incrementa", "DATOS")));
        var lista = (List<Map<String, Object>>) MapaConceptualService.fusionar(List.of(p), FICHA,
                List.of(new SegmentadorDocumentoService.Seccion("Ficha", FICHA, 1))).get("contradicciones");
        String texto = MapaConceptualService.aclaraciones(lista);
        assertThat(texto).startsWith("ACLARACIONES SOBRE EL MATERIAL").contains("la hipótesis de Alexander se cumple")
                .doesNotContain("Tu docente aclara");
        // Si la versión la escribió el docente, Aria se la presenta al alumno como aclaración suya.
        lista.get(0).put("notaDelDocente", true);
        assertThat(MapaConceptualService.aclaraciones(lista)).contains("Tu docente aclara que");
        lista.get(0).put("seEnsena", "NO_EVALUAR");
        assertThat(MapaConceptualService.aclaraciones(lista)).contains("No preguntes ni afirmes nada");
        assertThat(MapaConceptualService.aclaraciones(List.of())).isEmpty();
    }

    @Test
    @DisplayName("Un nodo suelto que no es esencial sale del mapa; uno esencial se queda")
    void quitaSueltos() {
        var p = new ConstructorMapa.MapaParcial(
                List.of(nodo("Átomo", "ESENCIAL", "Toda la materia está formada por átomos", "El átomo"),
                        nodo("Núcleo", "APOYO", "En el centro del átomo está el núcleo", "El átomo"),
                        nodo("Material", "ACCESORIO", "Toda la materia", "El átomo"),
                        nodo("Protón", "ESENCIAL", "Los protones tienen carga positiva", "El núcleo atómico")),
                List.of(new ConstructorMapa.Relacion("Átomo", "Núcleo", "contiene")), List.of(), List.of());
        List<?> nodos = (List<?>) MapaConceptualService.fusionar(List.of(p), MATERIAL,
                List.of(new SegmentadorDocumentoService.Seccion("El átomo", MATERIAL, 1))).get("nodos");
        assertThat(nodos.stream().map(n -> String.valueOf(((Map<?, ?>) n).get("nombre"))).toList()).containsExactly("Átomo", "Núcleo", "Protón");
    }
}
