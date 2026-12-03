package com.example.tallerintegrador.agents;

import com.example.tallerintegrador.service.ia.GeminiService;
import com.example.tallerintegrador.service.rag.RagRetrieverService.ChunkRelevante;
import com.example.tallerintegrador.service.util.TextoBaseGuard;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** El generador y la guarda del texto base deben distinguir el documento de los resúmenes hechos por IA. */
class ContextSelectorRotulosTest {

    @Test
    void rotulaLosResumenesYConservaElRotuloDeLaFuente() {
        var selector = new ContextSelectorAgent(mock(GeminiService.class));
        String contexto = selector.seleccionarContexto(List.of(
                new ChunkRelevante("Alexander coloca el termómetro dentro de la botella 1.", 0.9, "m1", "ficha.pdf", 3),
                new ChunkRelevante("Este documento presenta una guía pedagógica.", 0.8, "m1", "ficha.pdf", 0, true)),
                "Comprender", "OPCION_MULTIPLE");

        assertThat(contexto).startsWith("[Fuente: ficha.pdf]\nAlexander coloca");
        assertThat(contexto).contains(TextoBaseGuard.ROTULO_RESUMEN + " ficha.pdf]\nEste documento");
        assertThat(TextoBaseGuard.soloLiteral(contexto)).contains("Alexander coloca").doesNotContain("guía pedagógica");
    }
}
