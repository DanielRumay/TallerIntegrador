package com.example.tallerintegrador.service.rag;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ProgresoIngestaActivasTest {

    @Test
    void listaSoloLasCargasEnCursoDeEsaSemana() {
        ProgresoIngestaService s = new ProgresoIngestaService();
        String a = s.iniciar("ficha1.pdf", 7L);
        String b = s.iniciar("ficha2.pdf", 7L);
        String otra = s.iniciar("otra.pdf", 8L);
        String sinSemana = s.iniciar("suelta.pdf");

        s.terminar(b, true, null);

        assertThat(s.activasDeSemana(7L)).containsExactly(a);
        assertThat(s.activasDeSemana(8L)).containsExactly(otra);
        assertThat(s.activasDeSemana(9L)).isEmpty();
        assertThat(s.activasDeSemana(null)).isEmpty();
        assertThat(s.consultar(sinSemana).get("encontrada")).isEqualTo(true);
    }

    @Test
    void ordenaDeLaMasAntiguaALaMasNueva() throws InterruptedException {
        ProgresoIngestaService s = new ProgresoIngestaService();
        String primera = s.iniciar("parte1.pdf", 3L);
        Thread.sleep(5);
        String segunda = s.iniciar("parte2.pdf", 3L);
        assertThat(s.activasDeSemana(3L)).isEqualTo(List.of(primera, segunda));
    }
}
