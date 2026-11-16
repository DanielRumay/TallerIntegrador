package com.example.tallerintegrador.service.util;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CorrectorOrtograficoTest {

    private static final String TEXTO = "La oracion tiene un nucleo y Quispe vive en Huancayo.";

    @Test
    @DisplayName("Aplica solo las sugerencias que agregan una tilde; no toca nombres ni otras palabras")
    void soloTildes() throws Exception {
        String respuesta = """
                {"matches":[
                  {"offset":3,"length":7,"replacements":[{"value":"oración"}]},
                  {"offset":20,"length":6,"replacements":[{"value":"núcleo"}]},
                  {"offset":29,"length":6,"replacements":[{"value":"Quiste"}]},
                  {"offset":44,"length":8,"replacements":[{"value":"Huancavelica"}]}
                ]}""";
        String corregido = CorrectorOrtografico.aplicarTildes(TEXTO, new ObjectMapper().readTree(respuesta));
        assertThat(corregido).isEqualTo("La oración tiene un núcleo y Quispe vive en Huancayo.");
    }

    @Test
    @DisplayName("Sin servidor configurado, el texto queda igual")
    void apagado() {
        assertThat(new CorrectorOrtografico().corregirTildes(TEXTO)).isEqualTo(TEXTO);
    }
}
