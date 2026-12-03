package com.example.tallerintegrador.agents;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * En C5, C6 y C7 el lote de preguntas abiertas llegó con una coma sobrante al cerrar la rúbrica
 * ("line 88, column 8: Unexpected character ']'") y se perdió entero.
 */
class LectorJsonToleranteTest {

    private static final String COMO_LLEGO = """
            {
              "preguntas": [
                {
                  "enunciado": "¿Cómo afectaría usar varillas de distinto largo?",
                  "opciones_o_respuesta": [
                    "Rubrica: 1. Identifica que la longitud no se controla. 2. Explica el efecto en el tiempo.",
                  ],
                  "respuesta_correcta": "La longitud cambia el tiempo medido",
                },
              ]
            }
            """;

    @Test
    void leeLaRespuestaConComaSobrante() throws Exception {
        Map<String, Object> m = EvaluationOrchestratorAgent.LECTOR_TOLERANTE.readValue(COMO_LLEGO, new TypeReference<>() {});
        List<?> preguntas = (List<?>) m.get("preguntas");
        assertThat(preguntas).hasSize(1);
        assertThat((List<?>) ((Map<?, ?>) preguntas.get(0)).get("opciones_o_respuesta")).hasSize(1);
    }

    @Test
    void unLectorComunLaRechazaba() {
        assertThatThrownBy(() -> new ObjectMapper().readValue(COMO_LLEGO, Map.class))
                .hasMessageContaining("Unexpected character (']'");
    }
}
