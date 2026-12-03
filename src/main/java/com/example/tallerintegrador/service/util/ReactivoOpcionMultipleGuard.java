package com.example.tallerintegrador.service.util;

import java.util.List;
import java.util.Map;

/**
 * Comprueba que un reactivo generado como OPCION_MULTIPLE lo sea de verdad.
 *
 * EL PROBLEMA. Al generador se le pide un tipo, pero lo que devuelve es texto de un modelo: no
 * hay garantía de que obedezca. En la prueba de ubicación —que pide OPCION_MULTIPLE en los tres
 * estratos, porque su corrección debe ser objetiva— el modelo devolvió un reactivo de pregunta
 * ABIERTA, con su rúbrica de corrección en el campo de las alternativas. Nadie lo comprobaba,
 * así que llegó a la pantalla y el alumno vio esto como si fuera la opción A:
 *
 *     A — Rubrica: 1. Identifica el acto juzgado. 2. Aplica un criterio de justicia...
 *
 * Es decir, se le entregaron los criterios con los que se le iba a calificar, en una prueba que
 * decide su nivel de toda la semana. Y como la "alternativa" era única, cualquier alumno
 * acertaba el 100% de ese reactivo pulsando lo único que había.
 *
 * QUÉ HACE. Descarta el reactivo en vez de intentar arreglarlo. Un ítem mal formado no se puede
 * reparar sin inventar contenido, y la prueba funciona perfectamente con uno menos; entregarlo
 * roto contamina la medición del nivel, que es lo que esta prueba existe para producir.
 */
public final class ReactivoOpcionMultipleGuard {

    private ReactivoOpcionMultipleGuard() {}

    /** Menos de esto no es una pregunta de alternativas, sea lo que sea. */
    private static final int MINIMO_ALTERNATIVAS = 2;

    public record Veredicto(boolean valido, String motivo) {}

    /**
     * @param reactivo el mapa tal como lo devolvió el generador
     */
    /**
     * ¿La respuesta correcta se delata por ser mucho mas larga que las demas?
     *
     * POR QUE IMPORTA. Es uno de los defectos de construccion mas conocidos: el alumno con
     * oficio pero sin estudiar elige la alternativa mas larga y acierta. La pregunta deja de
     * medir el contenido y pasa a medir astucia para examenes. Lo recogen las guias de
     * redaccion de items de Haladyna, Downing y Rodriguez (2002).
     *
     * NO INVALIDA EL REACTIVO. Devuelve true para que el corrector empareje las alternativas;
     * descartarlo seria tirar una pregunta que puede estar bien de contenido.
     *
     * El criterio: la correcta es la mas larga Y supera en mas de un 30 % a la siguiente. Se
     * exige ese margen porque una diferencia pequeña es ruido de redaccion, no una pista.
     */
    @SuppressWarnings("unchecked")
    /**
     * Margen que se tolera entre la correcta y la alternativa más larga de las demás. Haladyna,
     * Downing y Rodríguez (2002) piden alternativas de largo parecido; en la prueba con material
     * real del 15 de noviembre la correcta fue la más larga en el 58 % al 67 % de las preguntas
     * de secundaria, cuando al azar sería un 25 %. Por eso el criterio es más estricto que el 30 %
     * de respuestaSeDelataPorLongitud.
     */
    public static final double MARGEN_LARGO_CLAVE = 1.10;

    /** La correcta supera en más del margen a todas las demás: un alumno la elegiría por larga. */
    public static boolean claveDelataPorLargo(List<String> opciones, String correcta) {
        if (opciones == null || correcta == null || opciones.size() < 3) return false;
        String clave = sinLetra(correcta);
        int largoClave = -1, mayorOtra = 0;
        for (String o : opciones) {
            if (o == null) continue;
            String t = sinLetra(o);
            if (largoClave < 0 && t.equalsIgnoreCase(clave)) largoClave = t.length();
            else mayorOtra = Math.max(mayorOtra, t.length());
        }
        return largoClave > 0 && mayorOtra > 0 && largoClave > mayorOtra * MARGEN_LARGO_CLAVE;
    }

    @SuppressWarnings("unchecked")
    public static boolean claveDelataPorLargo(Map<String, Object> reactivo) {
        Object crudo = reactivo == null ? null : reactivo.get("opciones_o_respuesta");
        Object correcta = reactivo == null ? null : reactivo.get("respuesta_correcta");
        if (!(crudo instanceof List<?> lista) || correcta == null) return false;
        return claveDelataPorLargo(lista.stream().map(o -> o == null ? null : o.toString()).toList(), correcta.toString());
    }

    /** Explicación concreta para quien debe reescribir: cuánto mide cada cosa. */
    public static String explicarLargo(List<String> opciones, String correcta) {
        String clave = sinLetra(correcta);
        int largoClave = clave.split("\\s+").length;
        double otras = opciones.stream().map(ReactivoOpcionMultipleGuard::sinLetra).filter(t -> !t.equalsIgnoreCase(clave))
                .mapToInt(t -> t.split("\\s+").length).average().orElse(0);
        return "La alternativa correcta tiene " + largoClave + " palabras y las demás " + Math.round(otras)
                + " en promedio: un alumno podría elegirla solo por ser la más larga, sin saber el tema (Haladyna et al., 2002). "
                + "Empareja el largo: condensa la correcta sin perder lo que la hace correcta, o da a las incorrectas "
                + "el mismo nivel de detalle con un error plausible. No cambies cuál es la correcta.";
    }

    private static String sinLetra(String s) {
        return s == null ? "" : s.trim().replaceFirst("^[A-Da-d][).]\\s*", "").trim();
    }

    public static boolean respuestaSeDelataPorLongitud(Map<String, Object> reactivo) {
        Object crudo = reactivo.get("opciones_o_respuesta");
        Object correcta = reactivo.get("respuesta_correcta");
        if (!(crudo instanceof List<?> lista) || correcta == null || lista.size() < 3) return false;

        String textoCorrecto = correcta.toString().trim();
        int largoCorrecta = -1;
        int largoMayorDistractor = 0;
        for (Object o : lista) {
            if (o == null) continue;
            String t = o.toString().trim();
            if (t.equalsIgnoreCase(textoCorrecto)) {
                largoCorrecta = t.length();
            } else {
                largoMayorDistractor = Math.max(largoMayorDistractor, t.length());
            }
        }
        if (largoCorrecta <= 0 || largoMayorDistractor <= 0) return false;
        return largoCorrecta > largoMayorDistractor * 1.30;
    }

    public static Veredicto revisar(Map<String, Object> reactivo) {
        if (reactivo == null || reactivo.isEmpty()) {
            return new Veredicto(false, "reactivo vacio");
        }

        Object enunciado = reactivo.get("enunciado");
        if (enunciado == null || String.valueOf(enunciado).isBlank()) {
            return new Veredicto(false, "sin enunciado");
        }

        Object crudo = reactivo.get("opciones_o_respuesta");
        if (!(crudo instanceof List<?> lista)) {
            return new Veredicto(false, "no trae lista de alternativas");
        }

        List<String> alternativas = lista.stream()
                .map(o -> o == null ? "" : String.valueOf(o).strip())
                .filter(t -> !t.isEmpty())
                .toList();

        if (alternativas.size() < MINIMO_ALTERNATIVAS) {
            // Una sola "alternativa" es la firma de una pregunta abierta colada aqui: el
            // esquema del generador pone la rubrica como unico elemento de esta lista.
            return new Veredicto(false,
                    "solo " + alternativas.size() + " alternativa(s); no es opcion multiple");
        }

        for (String a : alternativas) {
            if (a.toLowerCase().matches("^r[uú]brica\\s*:.*")) {
                return new Veredicto(false, "una alternativa es en realidad la rubrica de correccion");
            }
            // C20 1597: "Ninguna de las anteriores". La app mezcla las alternativas, así que "las
            // anteriores" deja de tener sentido; y Haladyna et al. (2002) desaconsejan ambas.
            if (normalizar(sinLetra(a)).matches("^(ninguna|todas) (de )?las (alternativas |opciones )?anteriores.*")) {
                return new Veredicto(false, "una alternativa remite a las anteriores");
            }
        }

        Object correcta = reactivo.get("respuesta_correcta");
        if (correcta == null || String.valueOf(correcta).isBlank()) {
            // Sin respuesta correcta no se puede calificar, y el alumno acabaria con un fallo
            // que no es suyo.
            return new Veredicto(false, "sin respuesta correcta");
        }
        if (!claveEntreAlternativas(alternativas, String.valueOf(correcta))) {
            // Corrida C14: la clave decía "Se incrementa..." y la alternativa "Si se incrementa...".
            // La app califica comparando el texto, así que quien acertara recibiría un fallo.
            return new Veredicto(false, "la respuesta correcta no coincide con ninguna alternativa");
        }

        return new Veredicto(true, null);
    }

    /** La clave es el texto de una alternativa (sin su letra) o solo su letra ("B", "B)"). */
    static boolean claveEntreAlternativas(List<String> alternativas, String correcta) {
        String c = correcta.strip();
        if (c.matches("[A-Fa-f][).]?")) return Character.toUpperCase(c.charAt(0)) - 'A' < alternativas.size();
        String clave = normalizar(sinLetra(c));
        return alternativas.stream().anyMatch(a -> normalizar(sinLetra(a)).equals(clave));
    }

    private static String normalizar(String s) {
        return java.text.Normalizer.normalize(s == null ? "" : s.toLowerCase(java.util.Locale.ROOT), java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replaceAll("[\\s.]+$", "").replaceAll("\\s+", " ").strip();
    }
}
