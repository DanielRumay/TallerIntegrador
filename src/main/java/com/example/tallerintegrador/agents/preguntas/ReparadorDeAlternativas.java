package com.example.tallerintegrador.agents.preguntas;

import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;

/**
 * Reescribe las alternativas incorrectas que un revisor encontró también correctas.
 *
 * POR QUÉ EXISTE. En C15, "¿qué variable debes mantener igual?" tenía tres alternativas correctas
 * (volumen de aire, cantidad de CO2 y tiempo). Botarla cuesta una generación completa y deja la
 * celda corta; casi siempre basta con cambiar las alternativas que sobran por errores típicos.
 *
 * LO QUE NO PUEDE TOCAR. El enunciado, la alternativa correcta (su texto y su posición) ni el número
 * de alternativas. El banco lo comprueba después con código, y la pregunta reparada vuelve a pasar
 * por el verificador, el lector del alumno y la resolución final: si algo salió mal, se descarta.
 *
 * Es distinto del corrector de estilo, que tiene prohibido cambiar el significado.
 */
public interface ReparadorDeAlternativas {

    Result<ReactivoReescrito> reparar(@UserMessage String pedido);
}
