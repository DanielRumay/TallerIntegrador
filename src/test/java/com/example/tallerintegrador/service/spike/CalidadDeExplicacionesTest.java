package com.example.tallerintegrador.service.spike;

import com.example.tallerintegrador.agents.preguntas.VerificadorDeLote;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Defectos señalados al revisar la muestra para el juicio de expertos (23/11/2026): explicaciones
 * que remiten al texto en vez de explicar, alternativas ajenas al tema, preguntas que dependen de
 * un caso del material que no describen y tildes puestas en el verbo ("lo cual válida").
 */
class CalidadDeExplicacionesTest {

    @Test
    void unaExplicacionQueRemiteAlDocumentoNoSeAcepta() {
        assertThat(ControlDeCalidadReactivos.explicacionAceptable(
                "El texto explica que esas características físicas facilitan su postura erecta o parada.")).isNull();
        assertThat(ControlDeCalidadReactivos.explicacionAceptable(
                "Para describir a un animal hay que conocer su hábitat, tal como sugiere el esquema del material.")).isNull();
        assertThat(ControlDeCalidadReactivos.explicacionAceptable("Según la ficha, el CO2 retiene el calor.")).isNull();
    }

    @Test
    void unaExplicacionQueExplicaLaIdeaSeAcepta() {
        assertThat(ControlDeCalidadReactivos.explicacionAceptable(
                "  Sí. El oso tiene pies planos y garras afiladas:   con ellos se apoya y puede pararse en dos patas. "))
                .isEqualTo("Sí. El oso tiene pies planos y garras afiladas: con ellos se apoya y puede pararse en dos patas.");
    }

    @Test
    void unaExplicacionVaciaOLargaNoSeAcepta() {
        assertThat(ControlDeCalidadReactivos.explicacionAceptable(" ")).isNull();
        assertThat(ControlDeCalidadReactivos.explicacionAceptable(null)).isNull();
        assertThat(ControlDeCalidadReactivos.explicacionAceptable("palabra ".repeat(61))).isNull();
    }

    @Test
    void elVerificadorDescartaPorAlternativasAbsurdasOPreguntaNoAutonoma() {
        assertThat(new VerificadorDeLote.VerificacionDeReactivo(1, true, "c", "Conocer", false, true).descartaPorForma()).isTrue();
        assertThat(new VerificadorDeLote.VerificacionDeReactivo(1, true, "c", "Conocer", true, false).descartaPorForma()).isTrue();
        assertThat(new VerificadorDeLote.VerificacionDeReactivo(1, true, "c", "Conocer", true, true).descartaPorForma()).isFalse();
    }

    @Test
    void siElModeloOmiteLasComprobacionesNoSeDescarta() {
        assertThat(new VerificadorDeLote.VerificacionDeReactivo(1, true, "c", "Conocer", null, null).descartaPorForma()).isFalse();
        assertThat(new VerificadorDeLote.VerificacionDeReactivo(1, true, "c", "Conocer").descartaPorForma()).isFalse();
    }

    @Test
    void noSePoneTildeEnPalabrasQueExistenConYSinElla() {
        Map<String, String> tildes = ControlDeCalidadReactivos.tildesDelMaterial(
                "La hipótesis es válida. La oración tiene núcleo.");
        assertThat(ControlDeCalidadReactivos.conTildes("El aumento valida la hipótesis", tildes))
                .isEqualTo("El aumento valida la hipótesis");
        // Las que no son ambiguas se siguen restaurando.
        assertThat(ControlDeCalidadReactivos.conTildes("La oracion y su nucleo", tildes))
                .isEqualTo("La oración y su núcleo");
    }
}
