package com.example.tallerintegrador.service.ia;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DominioCognitivoTest {

    @Test
    @DisplayName("Los seis niveles de Bloom caen en los tres dominios de TIMSS")
    void mapeo() {
        assertThat(DominioCognitivo.de("Recordar")).isEqualTo(DominioCognitivo.CONOCER);
        assertThat(DominioCognitivo.de("Comprender")).isEqualTo(DominioCognitivo.CONOCER);
        assertThat(DominioCognitivo.de("Aplicar")).isEqualTo(DominioCognitivo.APLICAR);
        assertThat(DominioCognitivo.de("Analizar")).isEqualTo(DominioCognitivo.RAZONAR);
        assertThat(DominioCognitivo.de("Evaluar")).isEqualTo(DominioCognitivo.RAZONAR);
        assertThat(DominioCognitivo.de("Crear")).isEqualTo(DominioCognitivo.RAZONAR);
        assertThat(DominioCognitivo.de(null)).isNull();
    }

    @Test
    @DisplayName("Reconoce los dominios escritos directamente, como los devuelve el verificador")
    void nombresDirectos() {
        assertThat(DominioCognitivo.de("Conocer")).isEqualTo(DominioCognitivo.CONOCER);
        assertThat(DominioCognitivo.de("Razonar")).isEqualTo(DominioCognitivo.RAZONAR);
        assertThat(DominioCognitivo.de("aplicar")).isEqualTo(DominioCognitivo.APLICAR);
    }

    @Test
    @DisplayName("La instrucción pide el dominio y el anclaje al desempeño del currículo")
    void instruccion() {
        assertThat(DominioCognitivo.instruccion("Analizar")).contains("Razonar", "desempeno", "ANCLAJE AL CURRÍCULO");
        assertThat(DominioCognitivo.instruccion(null)).isEmpty();
    }
}
