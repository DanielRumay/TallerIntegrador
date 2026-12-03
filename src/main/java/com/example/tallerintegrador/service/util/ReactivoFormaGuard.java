package com.example.tallerintegrador.service.util;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Defectos de forma que se miden sin IA, por tipo de pregunta (REGLAS_REDACCION_REACTIVOS.md).
 * En la revisión de C20 (02/12/2026) el contenido estaba bien, pero un juez marcaría esto:
 * <ul>
 *   <li>Verdadero o falso: 3 de 8 afirmaciones eran falsas solo por un absoluto ("siempre resulta
 *       peligroso", "exclusivamente en sólidos"); la regla 8 dice que eso las vuelve falsas por
 *       construcción. Y una clave llegó como "2. FALSO".</li>
 *   <li>Respuesta abierta: una pedía dos cosas con dos preguntas (regla 1) y todas traían rúbricas
 *       de tres criterios (regla 12: no más de dos).</li>
 *   <li>Opción múltiple: 7 de 19 tenían distractores con "siempre", "exactamente" o "exclusivamente",
 *       que el alumno descarta sin saber el tema (Haladyna et al., 2002).</li>
 *   <li>Detección de errores: un enunciado terminaba en "¿Es correcta esta afirmación?", que sobra.</li>
 * </ul>
 * {@link #corregir} arregla lo que se arregla sin cambiar el contenido; {@link #motivoDeRechazo}
 * dice por qué se descarta, o null.
 */
public final class ReactivoFormaGuard {

    private ReactivoFormaGuard() {}

    /** Absolutos que delatan: no se incluyen "todo" ni "ninguna", que suelen ser parte legítima del caso. */
    static final Pattern ABSOLUTO = Pattern.compile(
            "(?iu)(?<![\\p{L}])(siempre|nunca|jamas|completamente|totalmente|exclusivamente|unicamente|exactamente"
                    + "|identic[oa]s?|imposible|absolut[oa]s?|absolutamente)(?![\\p{L}])");

    private static final Pattern NUMERO_DELANTE = Pattern.compile("^\\s*\\d+[.)]\\s*");
    private static final Pattern CIERRE_SOBRANTE = Pattern.compile(
            "(?iu)\\s*¿\\s*(es|son)\\s+correct[oa]s?\\s+(esta|estas|la|las)\\s+afirmaci[oó]n(es)?\\s*\\?\\s*$");
    private static final Pattern CRITERIO_NUMERADO = Pattern.compile("(?<![\\d.])\\d+[.)]\\s+\\S");

    /** Arreglos que no cambian el contenido: la clave "2. FALSO" y el cierre que sobra. */
    public static void corregir(Map<String, Object> p) {
        if (p == null) return;
        String tipo = String.valueOf(p.get("tipo_pregunta"));
        if ("VERDADERO_FALSO".equals(tipo) && p.get("respuesta_correcta") instanceof String clave) {
            p.put("respuesta_correcta", NUMERO_DELANTE.matcher(clave).replaceFirst("").strip());
        }
        if ("DETECCION_ERRORES".equals(tipo) && p.get("enunciado") instanceof String e) {
            p.put("enunciado", CIERRE_SOBRANTE.matcher(e).replaceFirst("").strip());
        }
        // C27 (02/12/2026): en 3 de 11 abiertas la clave quedó como el ejemplo de la plantilla
        // ("Rubrica: 1. criterio1. 2. criterio2.") y la rúbrica real solo estaba en las opciones.
        if ("ABIERTA".equals(tipo) && p.get("respuesta_correcta") instanceof String clave
                && CLAVE_DE_PLANTILLA.matcher(clave).find()
                && p.get("opciones_o_respuesta") instanceof List<?> opciones && !opciones.isEmpty()
                && opciones.get(0) instanceof String rubrica && !CLAVE_DE_PLANTILLA.matcher(rubrica).find()) {
            p.put("respuesta_correcta", rubrica);
        }
    }

    private static final Pattern CLAVE_DE_PLANTILLA = Pattern.compile("(?iu)criterio\\s*\\d\\s*\\.");

    /** Por qué la pregunta no debe guardarse ni entregarse; null si su forma está bien. */
    public static String motivoDeRechazo(Map<String, Object> p) {
        if (p == null) return null;
        String tipo = String.valueOf(p.get("tipo_pregunta"));
        String enunciado = p.get("enunciado") == null ? "" : String.valueOf(p.get("enunciado"));
        switch (tipo) {
            case "VERDADERO_FALSO" -> {
                String a = absoluto(enunciado);
                if (a != null) return "la afirmación lleva el absoluto '" + a + "', que la vuelve falsa por construcción";
            }
            case "OPCION_MULTIPLE" -> {
                String clave = sinLetra(String.valueOf(p.get("respuesta_correcta")));
                if (p.get("opciones_o_respuesta") instanceof List<?> ops) {
                    for (Object o : ops) {
                        String t = sinLetra(String.valueOf(o));
                        if (normalizar(t).equals(normalizar(clave))) continue;
                        String a = absoluto(t);
                        if (a != null) return "un distractor lleva el absoluto '" + a + "' y se descarta sin saber el tema";
                    }
                }
            }
            case "ABIERTA" -> {
                if (preguntas(enunciado) > 1) return "hace más de una pregunta";
                int n = criterios(p);
                if (n > 2) return "la rúbrica tiene " + n + " criterios (máximo 2)";
            }
            default -> { }
        }
        return null;
    }

    static String absoluto(String texto) {
        Matcher m = ABSOLUTO.matcher(normalizar(texto));
        return m.find() ? m.group(1) : null;
    }

    static int preguntas(String enunciado) {
        int n = 0;
        for (char c : enunciado.toCharArray()) if (c == '¿') n++;
        return n == 0 && enunciado.contains("?") ? 1 : n;
    }

    /** Criterios de la rúbrica: los numerados ("1. ... 2. ...") o, si no hay números, las oraciones. */
    static int criterios(Map<String, Object> p) {
        String rubrica = null;
        if (p.get("opciones_o_respuesta") instanceof List<?> l && !l.isEmpty()) rubrica = String.valueOf(l.get(0));
        if (rubrica == null || !rubrica.toLowerCase(Locale.ROOT).contains("rubrica")) rubrica = String.valueOf(p.get("respuesta_correcta"));
        if (rubrica == null || !normalizar(rubrica).contains("rubrica")) return 0;
        String cuerpo = rubrica.replaceFirst("(?i)^.*?r[uú]brica\\s*:", "").strip();
        Matcher m = CRITERIO_NUMERADO.matcher(cuerpo);
        int numerados = 0;
        while (m.find()) numerados++;
        if (numerados > 0) return numerados;
        return (int) java.util.Arrays.stream(cuerpo.split("[.;]\\s+|[.;]$")).filter(s -> !s.isBlank()).count();
    }

    private static String sinLetra(String s) {
        return s == null ? "" : s.strip().replaceFirst("^[A-Da-d][).]\\s*", "").strip();
    }

    private static String normalizar(String s) {
        return Normalizer.normalize(s == null ? "" : s.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replaceAll("[\\s.]+$", "").replaceAll("\\s+", " ").strip();
    }
}
