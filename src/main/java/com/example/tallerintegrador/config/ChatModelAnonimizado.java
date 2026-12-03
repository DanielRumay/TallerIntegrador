package com.example.tallerintegrador.config;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.Content;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.ChatRequestOptions;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * Envuelve un ChatModel de LangChain4j para que todo lo que se envía al modelo pase antes por el
 * anonimizador: los mensajes del usuario, el mensaje de sistema y los resultados de las
 * herramientas del comité. Las imágenes y los mensajes del propio modelo se envían tal cual.
 *
 * Se aplica en el modelo y no en cada servicio para que ningún servicio nuevo quede fuera.
 */
public class ChatModelAnonimizado implements ChatModel {

    private final ChatModel delegado;
    private final UnaryOperator<String> anonimizar;

    public ChatModelAnonimizado(ChatModel delegado, UnaryOperator<String> anonimizar) {
        this.delegado = delegado;
        this.anonimizar = anonimizar;
    }

    @Override
    public ChatResponse chat(ChatRequest request, ChatRequestOptions options) {
        ChatRequest limpio = request.toBuilder().messages(anonimizarMensajes(request.messages())).build();
        // El modelo envuelto aplica sus parámetros por defecto y avisa a sus escuchas (ContadorIA).
        return delegado.chat(limpio, options);
    }

    List<ChatMessage> anonimizarMensajes(List<ChatMessage> mensajes) {
        List<ChatMessage> salida = new ArrayList<>(mensajes.size());
        for (ChatMessage m : mensajes) {
            salida.add(anonimizarMensaje(m));
        }
        return salida;
    }

    private ChatMessage anonimizarMensaje(ChatMessage m) {
        if (m instanceof UserMessage u) {
            List<Content> contenidos = new ArrayList<>(u.contents().size());
            for (Content c : u.contents()) {
                contenidos.add(c instanceof TextContent t ? TextContent.from(anonimizar.apply(t.text())) : c);
            }
            return u.toBuilder().contents(contenidos).build();
        }
        if (m instanceof SystemMessage s) {
            return SystemMessage.from(anonimizar.apply(s.text()));
        }
        if (m instanceof ToolExecutionResultMessage r && r.hasSingleText()) {
            return ToolExecutionResultMessage.from(r.id(), r.toolName(), anonimizar.apply(r.text()));
        }
        return m;
    }

    @Override
    public ChatRequestParameters defaultRequestParameters() {
        return delegado.defaultRequestParameters();
    }

    @Override
    public Set<Capability> supportedCapabilities() {
        return delegado.supportedCapabilities();
    }

    @Override
    public ModelProvider provider() {
        return delegado.provider();
    }

    /** Vacío a propósito: las escuchas ya las dispara el modelo envuelto; aquí se contarían dos veces. */
    @Override
    public List<ChatModelListener> listeners() {
        return List.of();
    }
}
