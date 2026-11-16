package com.example.tallerintegrador.service.repaso;

import com.example.tallerintegrador.agents.repaso.GuionClase;
import com.example.tallerintegrador.service.ia.PerfilAudiencia;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ClaseAriaServiceTest {

    private static GuionClase.Paso paso(GuionClase.PreguntaRapida p, String ilustracion) {
        return new GuionClase.Paso("Núcleo", "El centro del átomo", "En el centro del átomo está el núcleo.", "", "", p,
                "El núcleo es la parte del medio del átomo.", ilustracion);
    }

    private static GuionClase.Clase clase(GuionClase.PreguntaRapida p) {
        return new GuionClase.Clase("El átomo", "Hoy veremos el átomo.", List.of(paso(p, "")), "¡Bien hecho!");
    }

    @Test
    @DisplayName("Una pregunta bien formada no tiene problemas")
    void preguntaBien() {
        var p = new GuionClase.PreguntaRapida("¿Dónde está el núcleo?", List.of("En el centro", "Afuera"), "En el centro", "Piensa en el medio.");
        assertThat(ClaseAriaService.problemasDePreguntas(clase(p))).isEmpty();
    }

    @Test
    @DisplayName("Detecta la clave que no coincide, las alternativas repetidas y la referencia al documento")
    void preguntaMal() {
        var sinClave = new GuionClase.PreguntaRapida("¿Dónde está el núcleo?", List.of("En el centro", "Afuera"), "En el medio", "");
        var repetidas = new GuionClase.PreguntaRapida("¿Dónde está el núcleo?", List.of("Afuera", "afuera"), "Afuera", "");
        var cita = new GuionClase.PreguntaRapida("Según el párrafo 2, ¿dónde está el núcleo?", List.of("En el centro", "Afuera"), "En el centro", "");
        assertThat(ClaseAriaService.problemasDePreguntas(clase(sinClave))).anyMatch(s -> s.contains("no coincide"));
        assertThat(ClaseAriaService.problemasDePreguntas(clase(repetidas))).anyMatch(s -> s.contains("repetidas"));
        assertThat(ClaseAriaService.problemasDePreguntas(clase(cita))).anyMatch(s -> s.contains("cita el documento"));
    }

    @Test
    @DisplayName("Ilustraciones con animales hasta 1.° de secundaria; sobrias desde 2.°")
    void estiloPorEdad() {
        assertThat(ClaseAriaService.estiloPara(PerfilAudiencia.desdeNombreGrado("4.° de Primaria"))).isEqualTo("ANIMALES");
        assertThat(ClaseAriaService.estiloPara(PerfilAudiencia.desdeNombreGrado("1.° de Secundaria"))).isEqualTo("ANIMALES");
        assertThat(ClaseAriaService.estiloPara(PerfilAudiencia.desdeNombreGrado("2.° de Secundaria"))).isEqualTo("SOBRIO");
        assertThat(ClaseAriaService.estiloPara(PerfilAudiencia.GENERAL)).isEqualTo("SOBRIO");
    }

    @Test
    @DisplayName("El dibujo con animales respeta la ciencia y no lleva texto")
    void promptConReglas() {
        String prompt = ClaseAriaService.promptImagen("ANIMALES", paso(null, "protones como perritos juntos en el centro"));
        assertThat(prompt).contains("perritos y gatitos", "sin cambiar la ciencia", "Sin texto", "protones como perritos");
    }

    @Test
    @DisplayName("La clase recorre los nodos esenciales y, si son pocos, completa con los de apoyo")
    void nodos() {
        var e1 = Map.<String, Object>of("nombre", "a", "importancia", "ESENCIAL");
        var e2 = Map.<String, Object>of("nombre", "b", "importancia", "ESENCIAL");
        var a1 = Map.<String, Object>of("nombre", "c", "importancia", "APOYO");
        var a2 = Map.<String, Object>of("nombre", "d", "importancia", "APOYO");
        assertThat(ClaseAriaService.nodosParaLaClase(List.of(e1, a1, e2, a2))).containsExactly(e1, e2, a1);
    }
}
