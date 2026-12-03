package com.example.tallerintegrador.service.ia;

import com.example.tallerintegrador.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Filtro de anonimización previo al envío al modelo (RNF7), compartido por las dos vías que
 * llegan a Gemini: GeminiService (cliente directo) y los servicios de LangChain4j (mapa, banco,
 * verificadores, clase, hojas de repaso y comité), que lo aplican a través de
 * {@link com.example.tallerintegrador.config.ChatModelAnonimizado}.
 *
 * Reemplaza los correos electrónicos y el nombre completo del usuario de la sesión. El alcance
 * es deliberadamente acotado: buscar los nombres de todos los usuarios corrompía el material
 * didáctico cuando un nombre coincidía con vocabulario común (una alumna "Rosa Flores" borraba
 * "rosa" y "flores" de cualquier texto de Ciencias).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AnonimizadorPrompts {

    public static final String CORREO = "[CORREO_ANONIMIZADO]";
    public static final String NOMBRE = "[NOMBRE_ANONIMIZADO]";

    private static final Pattern PATRON_CORREO =
            Pattern.compile("[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}");

    private final UserRepository userRepository;

    /** Anonimiza con el nombre del usuario de la sesión en curso, si la hay. */
    public String anonimizar(String texto) {
        if (texto == null || texto.isBlank()) {
            return texto;
        }
        return anonimizar(texto, nombreDeLaSesion());
    }

    /**
     * Regla pura, sin dependencias, para poder probarla sola. El nombre solo se reemplaza si
     * aparece completo y tiene más de 3 letras, para no borrar palabras sueltas del material.
     */
    public static String anonimizar(String texto, String nombre) {
        if (texto == null || texto.isBlank()) {
            return texto;
        }
        String resultado = PATRON_CORREO.matcher(texto).replaceAll(Matcher.quoteReplacement(CORREO));
        if (nombre != null && nombre.trim().length() > 3) {
            resultado = Pattern.compile(Pattern.quote(nombre.trim()),
                            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                    .matcher(resultado).replaceAll(Matcher.quoteReplacement(NOMBRE));
        }
        return resultado;
    }

    /** Nombre del usuario autenticado, o null fuera de una petición (tareas en segundo plano). */
    private String nombreDeLaSesion() {
        try {
            var auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth == null || auth.getName() == null || "anonymousUser".equals(auth.getName())) {
                return null;
            }
            return userRepository.findByCorreo(auth.getName()).map(u -> u.getNombre()).orElse(null);
        } catch (Exception e) {
            log.warn("No se pudo obtener el nombre para anonimizar: {}", e.getMessage());
            return null;
        }
    }
}
