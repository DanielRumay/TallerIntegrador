package com.example.tallerintegrador.service.ia;

import com.example.tallerintegrador.config.ChatModelAnonimizado;
import com.example.tallerintegrador.entidades.postgres.Usuario;
import com.example.tallerintegrador.repository.UserRepository;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.AiServices;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * RNF7: ningún correo ni el nombre del estudiante de la sesión llega al modelo, ni por
 * GeminiService ni por los servicios de LangChain4j (mapa, banco, verificadores, clase, hojas y
 * comité). Datos ficticios.
 */
class AnonimizacionPromptsTest {

    private static final String NOMBRE = "Lucía Quispe Mamani";
    private static final String CORREO = "alumno.prueba@alfa.pe";

    @AfterEach
    void limpiarSesion() {
        SecurityContextHolder.clearContext();
    }

    // ── Regla ─────────────────────────────────────────────────────────────────────────

    @Test
    void reemplazaCorreosYNombreCompletoSinImportarMayusculas() {
        String r = AnonimizadorPrompts.anonimizar(
                "Soy LUCÍA QUISPE MAMANI, escríbeme a " + CORREO + " o a otra.cuenta@colegio.edu.pe", NOMBRE);

        assertThat(r).doesNotContain(CORREO, "otra.cuenta@colegio.edu.pe")
                .doesNotContainIgnoringCase(NOMBRE)
                .contains(AnonimizadorPrompts.NOMBRE)
                .contains(AnonimizadorPrompts.CORREO);
    }

    @Test
    void noBorraPalabrasSueltasDelMaterial() {
        // Una alumna llamada "Rosa Flores" no debe borrar "rosa" ni "flores" de una lectura.
        String material = "La rosa es una de las flores más cultivadas.";
        assertThat(AnonimizadorPrompts.anonimizar(material, "Rosa Flores")).isEqualTo(material);
    }

    @Test
    void ignoraNombresDemasiadoCortosYTextosVacios() {
        assertThat(AnonimizadorPrompts.anonimizar("Ana va al mercado", "Ana")).isEqualTo("Ana va al mercado");
        assertThat(AnonimizadorPrompts.anonimizar("", NOMBRE)).isEmpty();
        assertThat(AnonimizadorPrompts.anonimizar(null, NOMBRE)).isNull();
    }

    @Test
    void elNombreSeToleraComoTextoLiteralAunqueTengaSimbolosDeRegex() {
        assertThat(AnonimizadorPrompts.anonimizar("Hola Juan (Pepe) $1", "Juan (Pepe) $1"))
                .isEqualTo("Hola " + AnonimizadorPrompts.NOMBRE);
    }

    @Test
    void tomaElNombreDelUsuarioDeLaSesion() {
        AnonimizadorPrompts anonimizador = anonimizadorConSesion();
        assertThat(anonimizador.anonimizar("Felicita a " + NOMBRE + " por su avance"))
                .isEqualTo("Felicita a " + AnonimizadorPrompts.NOMBRE + " por su avance");
    }

    @Test
    void sinSesionSoloQuitaCorreos() {
        AnonimizadorPrompts anonimizador = new AnonimizadorPrompts(mock(UserRepository.class));
        assertThat(anonimizador.anonimizar(NOMBRE + " " + CORREO))
                .isEqualTo(NOMBRE + " " + AnonimizadorPrompts.CORREO);
    }

    // ── Vía LangChain4j ───────────────────────────────────────────────────────────────

    @Test
    void elModeloEnvueltoRecibeLosMensajesAnonimizados() {
        ModeloEspia espia = new ModeloEspia();
        ChatModel modelo = new ChatModelAnonimizado(espia, anonimizadorConSesion()::anonimizar);
        ImageContent imagen = ImageContent.from("aGVsbG8=", "image/png");

        modelo.chat(ChatRequest.builder().messages(
                SystemMessage.from("Tutor de " + NOMBRE),
                UserMessage.from(TextContent.from("Pregunta de " + CORREO), imagen),
                ToolExecutionResultMessage.from("1", "perfilDelAlumno", "{\"nombre\":\"" + NOMBRE + "\"}"),
                AiMessage.from("respuesta previa del modelo")).build());

        String enviado = espia.textoRecibido();
        assertThat(enviado).doesNotContain(CORREO).doesNotContainIgnoringCase(NOMBRE)
                .contains(AnonimizadorPrompts.NOMBRE, AnonimizadorPrompts.CORREO, "respuesta previa del modelo");
        // La imagen del material se envía intacta.
        assertThat(((UserMessage) espia.recibidos.get(1)).contents()).contains(imagen);
    }

    interface Redactor {
        String redactar(String texto);
    }

    @Test
    void unServicioDeAiServicesConstruidoSobreElModeloEnvueltoTambienQuedaCubierto() {
        ModeloEspia espia = new ModeloEspia();
        Redactor redactor = AiServices.builder(Redactor.class)
                .chatModel(new ChatModelAnonimizado(espia, anonimizadorConSesion()::anonimizar))
                .build();

        redactor.redactar("Escribe una pista para " + NOMBRE + " (" + CORREO + ")");

        assertThat(espia.textoRecibido()).doesNotContain(CORREO).doesNotContainIgnoringCase(NOMBRE);
    }

    // ── Apoyo ─────────────────────────────────────────────────────────────────────────

    private static AnonimizadorPrompts anonimizadorConSesion() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(CORREO, null, List.of()));
        Usuario u = new Usuario();
        u.setNombre(NOMBRE);
        UserRepository repo = mock(UserRepository.class);
        when(repo.findByCorreo(CORREO)).thenReturn(Optional.of(u));
        return new AnonimizadorPrompts(repo);
    }

    /** Modelo falso que guarda lo que le llega, en lugar de llamar a Gemini. */
    static class ModeloEspia implements ChatModel {
        final List<ChatMessage> recibidos = new ArrayList<>();

        @Override
        public ChatResponse doChat(ChatRequest request) {
            recibidos.addAll(request.messages());
            return ChatResponse.builder().aiMessage(AiMessage.from("ok")).build();
        }

        String textoRecibido() {
            return recibidos.toString();
        }
    }
}
