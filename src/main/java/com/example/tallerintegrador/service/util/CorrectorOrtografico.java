package com.example.tallerintegrador.service.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Corrector ortográfico con LanguageTool, solo para tildes.
 *
 * POR QUÉ SOLO TILDES. LanguageTool marca también palabras que no conoce (nombres propios,
 * peruanismos, términos del curso) y propone cambiarlas por otras parecidas; aplicar eso a ciegas
 * cambiaría el contenido. Una sugerencia que difiere del original SOLO en la tilde ("oracion" por
 * "oración") no puede cambiar el significado, así que esa sí se aplica sola.
 *
 * APAGADO POR DEFECTO. Necesita un servidor de LanguageTool (por ejemplo, un contenedor propio en
 * el mismo servidor). Se enciende con LANGUAGETOOL_URL. Con el servicio público, el texto de las
 * preguntas sale del servidor: no contiene datos de alumnos, pero conviene el contenedor propio.
 * Si no responde a tiempo, el texto queda como estaba.
 */
@Slf4j
@Service
public class CorrectorOrtografico {

    @Value("${app.languagetool.url:}")
    private String url;

    @Value("${app.languagetool.tope-ms:2000}")
    private long topeMs;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final ObjectMapper mapper = new ObjectMapper();

    public boolean activo() {
        return url != null && !url.isBlank();
    }

    /** Devuelve el texto con las tildes corregidas, o el mismo texto si no hay nada seguro que cambiar. */
    public String corregirTildes(String texto) {
        if (!activo() || texto == null || texto.isBlank()) return texto;
        try {
            String cuerpo = "language=es&text=" + URLEncoder.encode(texto, StandardCharsets.UTF_8);
            HttpRequest pedido = HttpRequest.newBuilder(URI.create(url.replaceAll("/+$", "") + "/v2/check"))
                    .timeout(Duration.ofMillis(topeMs))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(cuerpo)).build();
            HttpResponse<String> r = http.send(pedido, HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) return texto;
            return aplicarTildes(texto, mapper.readTree(r.body()));
        } catch (Exception e) {
            log.debug("[ORTOGRAFIA] LanguageTool no respondió: {}", e.getMessage());
            return texto;
        }
    }

    /** Aplica, de atrás hacia adelante, solo las sugerencias que cambian únicamente tildes. */
    static String aplicarTildes(String texto, JsonNode respuesta) {
        record Cambio(int desde, int largo, String valor) {}
        List<Cambio> cambios = new ArrayList<>();
        for (JsonNode m : respuesta.path("matches")) {
            int desde = m.path("offset").asInt(-1), largo = m.path("length").asInt(0);
            JsonNode reemplazos = m.path("replacements");
            if (desde < 0 || desde + largo > texto.length() || reemplazos.isEmpty()) continue;
            String original = texto.substring(desde, desde + largo);
            String sugerida = reemplazos.get(0).path("value").asText("");
            if (!sugerida.equals(original) && sinTildes(sugerida).equals(sinTildes(original))
                    && cuentaTildes(sugerida) > cuentaTildes(original)) {
                cambios.add(new Cambio(desde, largo, sugerida));
            }
        }
        StringBuilder sb = new StringBuilder(texto);
        cambios.stream().sorted((a, b) -> Integer.compare(b.desde(), a.desde()))
                .forEach(c -> sb.replace(c.desde(), c.desde() + c.largo(), c.valor()));
        return sb.toString();
    }

    private static String sinTildes(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    }

    private static long cuentaTildes(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD).chars().filter(c -> Character.getType(c) == Character.NON_SPACING_MARK).count();
    }
}
