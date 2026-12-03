package com.example.tallerintegrador.service.util;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Revisa el texto base de un reactivo: el fragmento del material que el alumno lee encima de la
 * pregunta.
 *
 * EL PROBLEMA. Hay preguntas que solo se entienden con un caso de la ficha ("el experimento que
 * hizo Sebastián"). En una evaluación académica (ECE, PISA) esas preguntas van precedidas del
 * texto que presenta el caso. Por eso el generador puede traer el campo {@code texto_base}. Pero
 * lo escribe un modelo: puede inventar un caso que no está en el material, resumirlo con datos
 * cambiados o pegar media ficha.
 *
 * QUÉ HACE. Conserva el texto base solo si es un fragmento del documento: la mayoría de sus
 * secuencias de tres palabras aparece en él. Se tolera que el modelo omita o una oraciones, pero
 * no que redacte uno propio. Si no pasa, quita el campo en vez de descartar la pregunta: el
 * verificador decide luego si la pregunta se sostiene sola.
 *
 * SOLO EL TEXTO DEL DOCUMENTO. El material que recibe el generador no es solo el documento: lleva
 * delante las aclaraciones del mapa conceptual y, entre los fragmentos, resúmenes que el modelo
 * escribió al indexarlo. En la corrida C6 pasaron como texto base frases como "Este documento
 * presenta una guía pedagógica...". Por eso la comparación se hace contra {@link #soloLiteral}.
 */
public final class TextoBaseGuard {

    private TextoBaseGuard() {}

    public static final String CAMPO = "texto_base";
    /** Rótulos con que ContextSelectorAgent separa los fragmentos del material. */
    public static final String ROTULO_FUENTE = "[Fuente:";
    public static final String ROTULO_RESUMEN = "[Resumen hecho por IA, no es texto del documento:";
    static final String SEPARADOR = "\n\n---\n\n";
    static final String ACLARACIONES = "ACLARACIONES SOBRE EL MATERIAL";
    /** Un estímulo de prueba estandarizada, no una página entera: unas 200 palabras. */
    static final int MAX_CARACTERES = 1400;
    /** Menos que esto no presenta un caso. */
    static final int MIN_PALABRAS = 8;
    /** Fracción de secuencias de tres palabras que debe estar en el material. */
    static final double FIDELIDAD_MINIMA = 0.6;

    public record Veredicto(boolean conservado, String motivo) {}

    /** Revisa todos los reactivos del lote; el material se procesa una sola vez. */
    @SuppressWarnings("unchecked")
    public static int depurarLote(List<Object> preguntas, String material) {
        if (preguntas == null) return 0;
        Set<String> delMaterial = null;
        String literal = null;
        int quitados = 0;
        for (Object p : preguntas) {
            if (!(p instanceof Map<?, ?> m) || !m.containsKey(CAMPO)) continue;
            if (delMaterial == null) {
                literal = soloLiteral(material);
                delMaterial = trigramas(literal);
            }
            if (!depurar((Map<String, Object>) m, delMaterial, literal).conservado()) quitados++;
        }
        return quitados;
    }

    public static Veredicto depurar(Map<String, Object> reactivo, String material) {
        String literal = soloLiteral(material);
        return depurar(reactivo, trigramas(literal), literal);
    }

    /**
     * El material sin lo que escribió el modelo: sin las aclaraciones del mapa que van delante y
     * sin los fragmentos rotulados como resumen. Un material sin rótulos se toma entero.
     */
    public static String soloLiteral(String material) {
        if (material == null || material.isBlank()) return "";
        String m = material.stripLeading();
        if (m.startsWith(ACLARACIONES)) {
            int fin = m.indexOf("\n\n");
            m = fin < 0 ? "" : m.substring(fin + 2);
        }
        List<String> partes = new ArrayList<>();
        for (String parte : m.split(Pattern.quote(SEPARADOR))) {
            if (!parte.stripLeading().startsWith(ROTULO_RESUMEN)) partes.add(parte);
        }
        return String.join(SEPARADOR, partes);
    }

    private static Veredicto depurar(Map<String, Object> reactivo, Set<String> delMaterial, String literal) {
        Object valor = reactivo.get(CAMPO);
        String texto = valor instanceof String s ? s.replaceAll("[ \\t\\x0B\\f\\r]+", " ").replaceAll(" *\\n *", "\n").trim() : "";
        Veredicto v;
        if (texto.isEmpty()) {
            v = new Veredicto(false, "vacío");
        } else if (texto.length() > MAX_CARACTERES) {
            v = new Veredicto(false, "demasiado largo (" + texto.length() + " caracteres)");
        } else if (palabras(texto).length < MIN_PALABRAS) {
            v = new Veredicto(false, "demasiado corto");
        } else if (delMaterial.isEmpty()) {
            v = new Veredicto(false, "sin material con que compararlo");
        } else {
            double f = fidelidad(trigramas(texto), delMaterial);
            v = f >= FIDELIDAD_MINIMA ? new Veredicto(true, "ok")
                    : new Veredicto(false, String.format(Locale.ROOT, "no sale del material (%.0f%% coincide)", f * 100));
        }
        if (v.conservado()) {
            // C28 (1892): el generador copió el rótulo "[Fuente: ...pdf]" dentro del texto base.
            String limpio = limpiarConsignas(sinRuidoDePdf(repararCosturas(texto, literal))).strip();
            if (palabras(limpio).length < MIN_PALABRAS) v = new Veredicto(false, "solo traía consignas de la ficha");
            else reactivo.put(CAMPO, limpio);
        }
        if (!v.conservado()) reactivo.remove(CAMPO);
        return v;
    }

    // ── Costuras entre trozos del material ──────────────────────────────────────────

    /** Fin de oración seguido de minúscula: ahí el generador pegó dos trozos del material. */
    private static final Pattern COSTURA = Pattern.compile("[.?!]\\s+(?=\\p{Ll})");
    /** Lo más que se agrega para completar una oración cortada. */
    static final int MAX_PALABRAS_COMPLETADAS = 25;

    /**
     * El material llega en trozos que empiezan y terminan a mitad de palabra, y el generador copia
     * el texto base desde ellos. C29 (03/12/2026): "...en torno del Sol. y posible que entonces la
     * Tierra..." (faltaba "Es mu"), un texto base que empezaba en "cto que has causado" y otro que
     * terminaba repitiendo "irar hasta los orbes más peq", el solapamiento entre dos trozos.
     * Se completa el comienzo de la oración con el material y se quita la cola repetida. Si no se
     * encuentra en el material, se deja como está.
     */
    static String repararCosturas(String texto, String literal) {
        if (texto == null || texto.isBlank() || literal == null || literal.isBlank()) return texto;
        String material = literal.replace(SEPARADOR, "\n").replaceAll("[ \\t\\x0B\\f\\r]+", " ");
        String t = texto;
        if (Character.isLowerCase(t.codePointAt(0))) {
            String inicio = inicioDeOracion(primerasPalabras(t), material);
            if (inicio != null) t = inicio + t;
        }
        Matcher m = COSTURA.matcher(t);
        StringBuilder salida = new StringBuilder();
        while (m.find()) {
            String inicio = inicioDeOracion(primerasPalabras(t.substring(m.end())), material);
            m.appendReplacement(salida, Matcher.quoteReplacement(m.group() + (inicio == null ? "" : inicio)));
        }
        m.appendTail(salida);
        return sinColaRepetida(salida.toString());
    }

    private static String primerasPalabras(String s) {
        String[] w = s.strip().split("\\s+");
        return String.join(" ", java.util.Arrays.copyOf(w, Math.min(w.length, 6)));
    }

    /**
     * Lo que falta delante de {@code trozo} para empezar la oración, según el material. Se busca una
     * aparición del trozo que no esté al comienzo de un trozo del material (esa es otra costura).
     * null si no hace falta, si no está o si faltaría demasiado.
     */
    static String inicioDeOracion(String trozo, String material) {
        if (trozo.isBlank()) return null;
        for (int i = material.indexOf(trozo); i >= 0; i = material.indexOf(trozo, i + 1)) {
            int j = i;
            while (j > 0 && ".?!\n".indexOf(material.charAt(j - 1)) < 0) j--;
            String antes = material.substring(j, i).stripLeading();
            boolean trasFinDeOracion = j > 0 && material.charAt(j - 1) != '\n';
            if (antes.isEmpty()) {
                if (trasFinDeOracion) return null; // en el material también empieza así ("etc. y...")
                continue;
            }
            boolean empiezaBien = trasFinDeOracion || Character.isUpperCase(antes.codePointAt(0));
            if (empiezaBien && palabras(antes).length <= MAX_PALABRAS_COMPLETADAS) return antes;
        }
        return null;
    }

    /** Quita la cola sin cerrar que repite algo que el texto ya dijo. */
    static String sinColaRepetida(String texto) {
        String s = texto.stripTrailing();
        if (s.isEmpty() || ".?!…»\"”):".indexOf(s.charAt(s.length() - 1)) >= 0) return s;
        int fin = Math.max(s.lastIndexOf('.'), Math.max(s.lastIndexOf('?'), s.lastIndexOf('!')));
        if (fin < 0) return s;
        String cola = String.join(" ", palabras(s.substring(fin + 1)));
        String resto = s.substring(0, fin + 1);
        boolean repetida = cola.split(" ").length >= 3 && String.join(" ", palabras(resto)).contains(cola);
        return repetida && palabras(resto).length >= MIN_PALABRAS ? resto : s;
    }

    // ── Consignas de la ficha ────────────────────────────────────────────────────────

    /**
     * Instrucciones al lector de la ficha, no parte del caso: "Escribe, de manera concreta, los
     * resultados que obtuvo en su indagación:", "Explica qué significan los resultados...:" y los
     * rótulos de sección en primera persona ("3 Registro mis observaciones."). Los imperativos
     * solo cuentan si la oración termina en dos puntos: "Explica" a secas puede ser "él explica".
     */
    private static final Pattern CONSIGNA = Pattern.compile(
            "(?ius)^(?:\\d+\\s*)?(?:"
                    + "(?:escribe|explica|responde|completa|dibuja|anota|menciona|elabora|organiza|comenta|reflexiona|contesta"
                    + "|argumenta|justifica)(?![\\p{L}]).*:"
                    + "|(?:registro|analizo|evalúo|evaluo|comunico|diseño|planteo|formulo|organizo|explico|reviso)\\s+mis(?![\\p{L}]).*"
                    + ")$");
    private static final Pattern ORACION = Pattern.compile("[^.?!:]*[.?!:]+\\s*|[^.?!:]+$");

    /**
     * Quita del texto base las consignas de la ficha y las preguntas con que empieza ("¿De qué
     * manera Sebastián analiza los datos obtenidos?"): en C17, cuatro textos base las traían y el
     * alumno leía instrucciones que no le tocaban. El resto queda tal cual, saltos de línea incluidos.
     */
    public static String limpiarConsignas(String texto) {
        if (texto == null || texto.isBlank()) return texto;
        StringBuilder salida = new StringBuilder();
        boolean alInicio = true;
        Matcher m = ORACION.matcher(texto);
        while (m.find()) {
            String segmento = m.group();
            String oracion = segmento.trim();
            if (oracion.isEmpty()) continue;
            if (alInicio && oracion.endsWith("?")) continue;
            if (CONSIGNA.matcher(oracion).matches()) continue;
            alInicio = false;
            salida.append(segmento);
        }
        // C20 1591, 1592 y 1594: el texto acababa en "Él busca los siguientes materiales:" sin la
        // lista. Una oración final que anuncia algo con ":" y no lo trae se quita.
        String limpio = salida.toString().trim();
        while (limpio.endsWith(":")) limpio = sinUltimaOracion(limpio);
        return limpio;
    }

    /** Corta en el último fin de oración (". ", "? ", "! " o salto de línea); un "2.5" no cuenta. */
    private static String sinUltimaOracion(String texto) {
        for (int i = texto.length() - 2; i >= 0; i--) {
            char c = texto.charAt(i);
            if (c == '\n' || ((c == '.' || c == '?' || c == '!') && Character.isWhitespace(texto.charAt(i + 1))))
                return texto.substring(0, i + 1).trim();
        }
        return "";
    }

    // ── Casos nombrados ──────────────────────────────────────────────────────────────

    private static final Pattern CAPITALIZADA = Pattern.compile("(?<![\\p{L}])\\p{Lu}\\p{Ll}{3,}(?![\\p{L}])");
    private static final Pattern PALABRA = Pattern.compile("\\p{L}+");

    /** Áreas del currículo: van con mayúscula en el encabezado de cada página de las fichas. */
    private static final Set<String> AREAS = Set.of("Ciencia", "Tecnología", "Comunicación", "Matemática", "Personal",
            "Social", "Ciudadanía", "Arte", "Cultura", "Educación", "Física", "Religiosa", "Inglés", "Castellano");
    private static final Set<String> ARTICULOS = Set.of("el", "la", "los", "las", "del", "al", "un", "una");

    /**
     * Personas del documento (Nicolás, Alexander, Sebastián). En el texto literal, la palabra:
     * nunca va en minúscula; al menos una vez va con mayúscula a mitad de oración (no es mayúscula
     * de inicio) y seguida de una palabra en minúscula, como el sujeto de un verbo ("Alexander
     * registra"); y nunca lleva artículo delante, que es lo que delata a los lugares ("la Tierra").
     * Medido sobre las fichas de C6: quedan Nicolás, Alexander, Pedro y Sebastián.
     */
    public static Set<String> nombresDelMaterial(String material) {
        String texto = soloLiteral(material);
        Set<String> enMinuscula = new HashSet<>();
        Matcher w = PALABRA.matcher(texto);
        while (w.find()) {
            String p = w.group();
            if (Character.isLowerCase(p.charAt(0))) enMinuscula.add(p);
        }
        Set<String> conArticulo = new HashSet<>(), aMitad = new HashSet<>(), comoSujeto = new LinkedHashSet<>();
        Matcher m = CAPITALIZADA.matcher(texto);
        while (m.find()) {
            String p = m.group();
            if (enMinuscula.contains(p.toLowerCase(Locale.ROOT)) || AREAS.contains(p)) continue;
            String antes = palabraAnterior(texto, m.start());
            if (ARTICULOS.contains(antes.toLowerCase(Locale.ROOT))) conArticulo.add(p);
            if (aMitadDeOracion(texto, m.start())) aMitad.add(p);
            if (seguidaDeMinuscula(texto, m.end())) comoSujeto.add(p);
        }
        comoSujeto.retainAll(aMitad);
        comoSujeto.removeAll(conArticulo);
        return comoSujeto;
    }

    private static boolean aMitadDeOracion(String texto, int inicio) {
        int i = inicio - 1;
        while (i >= 0 && (texto.charAt(i) == ' ' || texto.charAt(i) == '\t')) i--;
        if (i < 0) return false;
        char c = texto.charAt(i);
        return Character.isLowerCase(c) || c == ',' || c == ';';
    }

    private static String palabraAnterior(String texto, int inicio) {
        int fin = inicio;
        while (fin > 0 && Character.isWhitespace(texto.charAt(fin - 1))) fin--;
        int ini = fin;
        while (ini > 0 && Character.isLetter(texto.charAt(ini - 1))) ini--;
        return texto.substring(ini, fin);
    }

    private static boolean seguidaDeMinuscula(String texto, int fin) {
        return fin + 1 < texto.length() && texto.charAt(fin) == ' ' && Character.isLowerCase(texto.charAt(fin + 1));
    }

    /** Nombres del documento que aparecen en el enunciado de un reactivo sin texto base. */
    public static List<String> casosSinTextoBase(Map<String, Object> reactivo, Set<String> nombres) {
        if (nombres.isEmpty() || reactivo.get(CAMPO) instanceof String s && !s.isBlank()) return List.of();
        String enunciado = String.valueOf(reactivo.getOrDefault("enunciado", ""));
        List<String> hallados = new ArrayList<>();
        Matcher m = CAPITALIZADA.matcher(enunciado);
        while (m.find()) if (nombres.contains(m.group()) && !hallados.contains(m.group())) hallados.add(m.group());
        return hallados;
    }

    // ── Referencias a partes del documento ───────────────────────────────────────────

    /**
     * Partes del documento que el alumno no tiene a la vista: "según los datos de la tabla", "el
     * gráfico", "la experiencia de las varillas". Con artículo definido o demostrativo, porque
     * remiten a algo concreto de la ficha; "organiza tus datos en una tabla" no remite a nada.
     * Se dejan fuera "imagen" y "figura": en óptica, geometría o lenguaje son el tema, no un anexo.
     */
    private static final Pattern REFERENCIA = Pattern.compile(
            "(?iu)(?<![\\p{L}])(?:"
                    + "(?:la|las|esta|estas|dicha|dichas)\\s+(?:tablas?|gráficas?|infografías?)"
                    + "|(?:el|los|este|estos|dicho|dichos)\\s+(?:gráficos?|cuadros?|esquemas?|diagramas?)"
                    + "|(?:la|el|esta|este)\\s+(?:experiencia|experimento)\\s+(?:de|con)\\s+(?:el|la|los|las)\\s+\\p{L}{3,}"
                    // C10: "¿Qué diferencia existe entre una herramienta y un instrumento según el glosario?"
                    + "|(?:el|del)\\s+glosario"
                    + "|(?:según|de acuerdo con|como indica|como dice)\\s+(?:el|la)\\s+(?:ficha|lectura|texto|documento|material)"
                    // C11: "...según las definiciones planteadas en el material?"
                    + "|(?:planteados?|planteadas?|descritos?|descritas?|presentados?|presentadas?|definidos?|definidas?)\\s+en\\s+(?:el|la)\\s+(?:material|ficha|lectura|texto|documento)"
                    // C12: "¿qué paso operativo debes ejecutar inmediatamente después según la secuencia descrita?"
                    + "|(?:la|el|los|las)\\s+(?:secuencia|procedimiento|pasos|instrucciones)\\s+(?:descrit[oa]s?|indicad[oa]s?|planteados?|planteadas?|señalad[oa]s?)"
                    + ")(?![\\p{L}])");

    /**
     * Menciones del caso de la ficha sin nombrar a la persona: "en la experiencia", "el
     * experimento", "la situación planteada". En la corrida C11 el generador dejó de nombrar a
     * Sebastián y a Alexander y escribió así 10 de 24 preguntas de opción múltiple, sin texto base.
     */
    private static final Pattern CASO_SIN_NOMBRE = Pattern.compile(
            "(?iu)(?<![\\p{L}])(?:"
                    + "(?:la|esta)\\s+(?:experiencia|indagación|investigación|situación\\s+planteada)"
                    + "|(?:el|este)\\s+(?:experimento|estudio|proceso\\s+descrito)"
                    + ")(?![\\p{L}])");

    /** Tablas y gráficos: el pasaje que presenta el caso no los trae, así que no basta con agregarlo. */
    private static final Pattern TABLA_O_GRAFICO = Pattern.compile(
            "(?iu)(?<![\\p{L}])(?:la|las|esta|estas|el|los)\\s+(?:tablas?|gráficas?|gráficos?|cuadros?)(?![\\p{L}])");

    /** Partes del documento que el enunciado menciona sin traer texto base. */
    public static List<String> referenciasSinTextoBase(Map<String, Object> reactivo) {
        if (reactivo.get(CAMPO) instanceof String s && !s.isBlank()) return List.of();
        Matcher m = REFERENCIA.matcher(String.valueOf(reactivo.getOrDefault("enunciado", "")));
        List<String> halladas = new ArrayList<>();
        while (m.find()) if (!halladas.contains(m.group())) halladas.add(m.group());
        return halladas;
    }

    /**
     * Quita las preguntas que remiten a una tabla, un gráfico o una experiencia de la ficha sin
     * texto base. En la corrida C9 quedaron "Según los datos de la tabla..." y "...basándose en la
     * experiencia de las varillas" sin el texto: nadie puede responderlas. No se intenta agregar
     * el pasaje, como con las personas: las tablas del PDF llegan como texto desordenado y la
     * primera mención de "varillas" en la ficha de 4.° es una pregunta, no la presentación de la
     * experiencia. Descartarlas es lo seguro: el banco repone y la charla en vivo pide de más.
     *
     * @return cuántas preguntas se quitaron
     */
    @SuppressWarnings("unchecked")
    public static int descartarReferenciasSueltas(List<Object> preguntas) {
        if (preguntas == null) return 0;
        int antes = preguntas.size();
        preguntas.removeIf(p -> p instanceof Map<?, ?> m && remiteSinMostrar((Map<String, Object>) m));
        return antes - preguntas.size();
    }

    /**
     * Remisiones explícitas a algo "indicado", "planteado" o "a seguir": "tal como se indica en el
     * procedimiento", "siguiendo la fórmula", "según las definiciones planteadas". Grupo con
     * nombre: lo remitido.
     *
     * POR QUÉ OTRA FORMA. En C17 pasaron tres así, una de ellas en una alternativa, que además
     * delataba la clave. La lista de frases de {@link #REFERENCIA} mira el sustantivo ("la
     * tabla"); estas se reconocen por el verbo que remite, sea cual sea el sustantivo.
     */
    private static final Pattern REMISION = Pattern.compile(
            "(?iu)(?<![\\p{L}])(?:"
                    + "como\\s+(?:se\\s+)?(?:indica|indican|describe|describen|señala|señalan|muestra|muestran|plantea|plantean"
                    + "|explica|explican|menciona|mencionan|detalla|detallan|establece|establecen)\\s+en\\s+(?:el|la|los|las)\\s+(?<a>\\p{L}{4,})"
                    + "|siguiendo\\s+(?:el|la|los|las|este|esta|estos|estas)\\s+(?<b>fórmula|formula|ecuación|ecuacion|procedimiento|pasos"
                    + "|instrucciones|secuencia|indicaciones|esquema|método|metodo)"
                    + "|según\\s+(?:el|la|los|las)\\s+(?<c>definiciones|definición|definicion|conceptos|información|informacion|datos|resultados"
                    + "|indicaciones|pasos)\\s+(?:planteados?|planteadas?|presentados?|presentadas?|descritos?|descritas?|dados?|dadas?"
                    + "|vistos?|vistas?|mostrados?|mostradas?|anteriores|indicados?|indicadas?)"
                    + ")(?![\\p{L}])");

    /**
     * Remite a algo que el alumno no tiene: en el enunciado o en una alternativa, y lo remitido no
     * aparece en el texto base (o no hay texto base). "Como se indica en la tabla" con la tabla en
     * el texto base sí se entiende.
     */
    static boolean remisionAusente(Map<String, Object> reactivo) {
        StringBuilder visible = new StringBuilder(String.valueOf(reactivo.getOrDefault("enunciado", "")));
        if (reactivo.get("opciones_o_respuesta") instanceof List<?> ops) for (Object o : ops) visible.append('\n').append(o);
        Matcher m = REMISION.matcher(visible);
        String base = reactivo.get(CAMPO) instanceof String s ? String.join(" ", palabras(s)) : "";
        while (m.find()) {
            String cosa = m.group("a") != null ? m.group("a") : m.group("b") != null ? m.group("b") : m.group("c");
            String[] w = palabras(cosa);
            if (w.length == 0) continue;
            String raiz = w[0].length() > 6 ? w[0].substring(0, 6) : w[0];
            if (!base.contains(raiz)) return true;
        }
        return false;
    }

    /**
     * Para revisar la pregunta ya terminada. El redactor reescribe el enunciado después de la
     * primera revisión, y en la corrida C13 dejó pasar "¿Cómo se diferencian una herramienta y un
     * instrumento según el texto?". El banco y la charla vuelven a mirar con esto antes de usarla.
     */
    public static boolean remiteSinMostrar(Map<String, Object> reactivo) {
        return !referenciasSinTextoBase(reactivo).isEmpty() || tablaAusente(reactivo) || remisionAusente(reactivo);
    }

    /**
     * Pide una tabla o un gráfico y su texto base no la trae. En la corrida C12, "¿Qué conclusión
     * se obtiene al comparar la hipótesis de Alexander con los datos numéricos obtenidos en la
     * tabla?" recibió el pasaje que presenta a Alexander, que no tiene la tabla.
     */
    static boolean tablaAusente(Map<String, Object> reactivo) {
        if (!(reactivo.get(CAMPO) instanceof String base) || base.isBlank()) return false;
        String enunciado = String.valueOf(reactivo.getOrDefault("enunciado", ""));
        if (!TABLA_O_GRAFICO.matcher(enunciado).find()) return false;
        return !Pattern.compile("(?iu)(?<![\\p{L}])(?:tablas?|gráficos?|gráficas?|cuadros?)(?![\\p{L}])").matcher(base).find();
    }

    // ── Presentación del caso ───────────────────────────────────────────────────────

    /** Marca en el reactivo: el texto base lo puso la app, no el generador. No llega al alumno. */
    public static final String CAMPO_AUTOMATICO = "texto_base_automatico";
    static final int MAX_PALABRAS_PRESENTACION = 180;

    /**
     * Da texto base a las preguntas que nombran a una persona del documento sin traerlo.
     *
     * POR QUÉ. En la corrida C7 el generador nombró a Alexander o a Sebastián en 16 de 54
     * preguntas sin texto base, y el verificador las aceptó. Se copia el pasaje literal donde la
     * persona aparece por primera vez: ahí la ficha la presenta (quién es, qué quiere comprobar,
     * con qué materiales). No se elige el pasaje más parecido a la pregunta: en la ficha de 2.° ese
     * resultó ser la conclusión equivocada de Alexander, que además respondía la pregunta.
     * Después el verificador revisa la pregunta con este texto: si lo regala o si aun así le faltan
     * datos, la pregunta se descarta.
     *
     * @return cuántas preguntas recibieron texto base
     */
    @SuppressWarnings("unchecked")
    public static int completarCasos(List<Object> preguntas, String material) {
        if (preguntas == null || preguntas.isEmpty()) return 0;
        Set<String> nombres = null;
        String literal = null;
        int completadas = 0;
        for (Object p : preguntas) {
            if (!(p instanceof Map<?, ?> m)) continue;
            Map<String, Object> r = (Map<String, Object>) m;
            if (r.get(CAMPO) instanceof String s && !s.isBlank()) continue;
            if (nombres == null) {
                literal = soloLiteral(material);
                nombres = nombresDelMaterial(material);
            }
            List<String> candidatos = new ArrayList<>(casosSinTextoBase(r, nombres));
            // Sin nombre pero con "la experiencia" o "el experimento": se usa el caso principal de la ficha.
            if (candidatos.isEmpty() && mencionaCasoSinNombre(r)) {
                String principal = casoMasCercano(String.valueOf(r.getOrDefault("enunciado", "")), nombres, literal);
                if (principal != null) candidatos.add(principal);
            }
            boolean completada = false;
            for (String nombre : candidatos) {
                String presentacion = presentacionDe(nombre, literal);
                if (palabras(presentacion).length >= MIN_PALABRAS) {
                    r.put(CAMPO, presentacion);
                    r.put(CAMPO_AUTOMATICO, true);
                    completadas++;
                    completada = true;
                    break;
                }
            }
            // Lecturas: "el autor", "el narrador", "el protagonista" no nombran a nadie, pero la pregunta
            // trata de lo que dice un texto que el alumno no tiene a la mano.
            if (!completada && mencionaLectura(r)) {
                // Con la clave: el pasaje tiene que traer el dato que responde. En C27 (1834) se eligió
                // solo por la pregunta y el pasaje era otro párrafo de la entrevista. En una lectura,
                // que el fragmento contenga la respuesta es lo que se busca (ver el verificador).
                String pasaje = pasajeMasCercano(r.getOrDefault("enunciado", "") + " "
                        + r.getOrDefault("respuesta_correcta", ""), literal);
                if (palabras(pasaje).length >= MIN_PALABRAS) {
                    r.put(CAMPO, pasaje);
                    r.put(CAMPO_AUTOMATICO, true);
                    completadas++;
                }
            }
        }
        return completadas;
    }

    /**
     * Preguntas sobre lo que dice una lectura. L1 (02/12/2026, ficha 3 de Comunicación 2.° de
     * secundaria): 25 de 30 preguntas descartadas por el Lector del alumno decían "el autor", "el
     * narrador" o "el protagonista" sin fragmento: el texto base solo se agregaba a casos con nombre.
     */
    private static final Pattern LECTURA = Pattern.compile(
            "(?iu)(?<![\\p{L}])(?:el|la|del|al|los|las|este|esta)\\s+(?:autor(?:a|es)?|narrador(?:a)?|protagonista|personajes?"
                    + "|texto|lectura|cuento|relato|poema|novela|artículo|fragmento|escritor(?:a)?)(?![\\p{L}])");

    public static boolean mencionaLectura(Map<String, Object> reactivo) {
        return LECTURA.matcher(String.valueOf(reactivo.getOrDefault("enunciado", ""))).find();
    }

    /**
     * El fragmento de la lectura que más palabras comparte con la pregunta: desde la oración anterior
     * a la más parecida, hasta 180 palabras sin cortar oraciones. Vacío si ninguna comparte al menos
     * dos palabras. Después el verificador revisa si el fragmento regala la respuesta.
     */
    static String pasajeMasCercano(String enunciado, String literal) {
        if (literal == null || literal.isBlank()) return "";
        Set<String> clave = new HashSet<>();
        for (String w : palabras(enunciado)) if (w.length() >= 5) clave.add(w);
        String texto = sinRuidoDePdf(literal.replace(SEPARADOR, "\n\n").replaceAll("_{3,}", " ").replaceAll("[ \\t]+", " "));
        // No se corta tras "6." al inicio de una línea: es el número de una actividad, no un fin de oración.
        String[] oraciones = texto.split("(?<!(?:^|\\s)\\d{1,2}\\.)(?<=[.?!])\\s+");
        int mejor = -1, mejorPuntaje = 1;
        for (int i = 0; i < oraciones.length; i++) {
            // El centro del fragmento no es una pregunta: en la ficha casi siempre es una actividad.
            if (esConsigna(oraciones[i]) || oraciones[i].contains("¿")) continue;
            int puntaje = 0;
            for (String w : new HashSet<>(List.of(palabras(oraciones[i])))) if (clave.contains(w)) puntaje++;
            if (puntaje > mejorPuntaje) {
                mejorPuntaje = puntaje;
                mejor = i;
            }
        }
        if (mejor < 0) return "";
        StringBuilder salida = new StringBuilder();
        int cuenta = 0;
        for (int i = Math.max(0, mejor - 1); i < oraciones.length; i++) {
            String o = oraciones[i].replaceAll("\\s+", " ").trim();
            int n = o.isEmpty() ? 0 : o.split(" ").length;
            if (cuenta > 0 && cuenta + n > MAX_PALABRAS_PRESENTACION) break;
            if (n == 0 || esConsigna(o)) continue;
            salida.append(salida.length() == 0 ? "" : " ").append(o);
            cuenta += n;
        }
        return salida.toString();
    }

    /**
     * Restos de la maqueta del PDF que no son parte de la lectura. C27 (02/12/2026): el pasaje
     * pegado traía "Ficha Aprendizaje Comunicacion 2 Secundaria.indd 71 2/09/24 14:36", la cabecera
     * "72 2.° grado de secundaria Ficha 3" y el rótulo "[Fuente: ficha.pdf]".
     */
    private static final Pattern RUIDO_DE_PDF = Pattern.compile(
            "(?iu)\\[Fuente:[^\\]]*\\]"
                    + "|(?:Fichas?\\s+(?:de\\s+)?Aprendizaje[^\\n]{0,60}?)?\\S*\\.indd\\s*\\d*"
                    + "|\\d{1,2}/\\d{1,2}/\\d{2,4}\\s+\\d{1,2}:\\d{2}(?:\\s*[AP]M)?"
                    + "|\\b\\d{1,3}\\s*Ficha\\s*\\d\\s*\\d\\.°\\s*grado\\s+de\\s+secundaria"
                    + "|\\b\\d{1,3}\\s*\\d\\.°\\s*grado\\s+de\\s+secundaria\\s*Ficha\\s*\\d");

    /**
     * Recuadro lateral de la ficha que la extracción pega a mitad de la lectura. C28 (1865): "...nos va
     * dando su Recuerda Durante la lectura puedes subrayar... ¿qué es lo más importante que me dice
     * este párrafo? luz?". Se reconoce por "Recuerda" seguido de mayúscula y su pregunta final.
     */
    private static final Pattern RECUADRO_RECUERDA = Pattern.compile("\\bRecuerda\\s+(?=\\p{Lu})[^?¿]{0,300}¿[^?]{0,120}\\?");

    static String sinRuidoDePdf(String texto) {
        String sinRecuadro = RECUADRO_RECUERDA.matcher(texto).replaceAll(" ");
        return RUIDO_DE_PDF.matcher(sinRecuadro).replaceAll(" ").replaceAll("[ \\t]{2,}", " ");
    }

    /**
     * Actividades de la ficha ("6. En el texto... ¿qué nos quiere decir?", "Responde en tu cuaderno"):
     * no son la lectura. Una pregunta suelta sí puede serlo (la del entrevistador), por eso no basta "¿".
     */
    private static final Pattern ACTIVIDAD_DE_FICHA = Pattern.compile(
            "(?iu)^\\s*(?:\\d{1,2}[.)]|[a-e]\\)|•)\\s|\\b(?:responde|escribe|explícalo|en tu cuaderno|realiza las siguientes)\\b");

    static boolean esConsigna(String oracion) {
        return ACTIVIDAD_DE_FICHA.matcher(oracion).find();
    }

    /** "En la experiencia", "el experimento"... sin tabla ni gráfico, que el pasaje no traería. */
    static boolean mencionaCasoSinNombre(Map<String, Object> reactivo) {
        String enunciado = String.valueOf(reactivo.getOrDefault("enunciado", ""));
        return CASO_SIN_NOMBRE.matcher(enunciado).find() && !TABLA_O_GRAFICO.matcher(enunciado).find();
    }

    /**
     * El caso cuya presentación comparte más palabras con la pregunta. En la corrida C12, elegir a
     * la persona más nombrada dio Nicolás en la ficha de 2.°: él solo introduce el tema, y las
     * preguntas sobre "la botella 2" recibieron un pasaje que no las explicaba. La presentación de
     * Alexander nombra el vinagre, el bicarbonato y las botellas. Empate: la persona más nombrada.
     */
    static String casoMasCercano(String enunciado, Set<String> nombres, String literal) {
        Set<String> clave = new HashSet<>();
        for (String w : palabras(enunciado)) if (w.length() >= 5) clave.add(w);
        String mejor = null;
        int mejorPuntaje = -1, mejorLargo = Integer.MAX_VALUE;
        for (String nombre : nombres) {
            String presentacion = presentacionDe(nombre, literal);
            int largo = palabras(presentacion).length;
            if (largo < MIN_PALABRAS) continue;
            int puntaje = 0;
            for (String w : new HashSet<>(List.of(palabras(presentacion)))) if (clave.contains(w)) puntaje++;
            // Empate: el pasaje más corto. El de quien aparece antes puede seguir de largo y
            // contener el del otro caso; el más corto es el que trata de lo que pregunta.
            if (puntaje > mejorPuntaje || (puntaje == mejorPuntaje && largo < mejorLargo)) {
                mejorPuntaje = puntaje;
                mejorLargo = largo;
                mejor = nombre;
            }
        }
        return mejor == null ? nombrePrincipal(nombres, literal) : mejor;
    }

    /** La persona que más aparece en el documento: la protagonista del caso (Sebastián, Alexander). */
    static String nombrePrincipal(Set<String> nombres, String literal) {
        String mejor = null;
        int maximo = 0;
        for (String nombre : nombres) {
            Matcher m = Pattern.compile("(?<![\\p{L}])" + Pattern.quote(nombre) + "(?![\\p{L}])").matcher(literal);
            int n = 0;
            while (m.find()) n++;
            if (n > maximo) {
                maximo = n;
                mejor = nombre;
            }
        }
        return mejor;
    }

    /**
     * Desde la primera oración que trata de la persona ("Alexander es un estudiante...", "en la
     * escuela de Nicolás se organizó..."), hasta 180 palabras sin cortar oraciones. Cuenta una
     * oración donde la persona está entre sus primeras 10 palabras. Una comparación de paso
     * ("Así como Alexander, analizo mis datos", corrida C8) no presenta el caso. Si no hay ninguna,
     * no se agrega nada y decide el verificador.
     */
    static String presentacionDe(String nombre, String literal) {
        Matcher m = Pattern.compile("(?<![\\p{L}])" + Pattern.quote(nombre) + "(?![\\p{L}])").matcher(literal);
        boolean hallada = false;
        while (m.find()) {
            int inicio = m.start();
            while (inicio > 0 && ".?!]".indexOf(literal.charAt(inicio - 1)) < 0) inicio--;
            String antes = literal.substring(inicio, m.start()).trim();
            String[] previas = antes.isEmpty() ? new String[0] : antes.split("\\s+");
            boolean comparacion = previas.length > 0 && previas[previas.length - 1].equalsIgnoreCase("como");
            if (previas.length < 10 && !comparacion) {
                hallada = true;
                break;
            }
        }
        if (!hallada) return "";
        int inicioFragmento = literal.lastIndexOf(SEPARADOR, m.start());
        inicioFragmento = inicioFragmento < 0 ? 0 : inicioFragmento + SEPARADOR.length();
        int finFragmento = literal.indexOf(SEPARADOR, m.start());
        String fragmento = literal.substring(inicioFragmento, finFragmento < 0 ? literal.length() : finFragmento);
        // Hacia atrás hasta el final de la oración anterior, un párrafo en blanco o el rótulo del fragmento.
        int inicioOracion = m.start() - inicioFragmento;
        while (inicioOracion > 0) {
            char antes = fragmento.charAt(inicioOracion - 1);
            if (".?!]".indexOf(antes) >= 0) break;
            if (antes == '\n' && inicioOracion > 1 && fragmento.charAt(inicioOracion - 2) == '\n') break;
            inicioOracion--;
        }
        // Sin las rayas de los espacios para escribir que traen las fichas.
        String resto = fragmento.substring(inicioOracion).replaceAll("_{3,}", " ").replaceAll("\\s+", " ").trim();
        StringBuilder salida = new StringBuilder();
        int cuenta = 0;
        for (String oracion : resto.split("(?<=[.?!:])\\s+")) {
            int n = oracion.split(" ").length;
            if (cuenta > 0 && cuenta + n > MAX_PALABRAS_PRESENTACION) break;
            if (cuenta == 0 && n > MAX_PALABRAS_PRESENTACION) break;
            if (salida.length() > 0) salida.append(' ');
            salida.append(oracion);
            cuenta += n;
        }
        return limpiarConsignas(salida.toString());
    }

    // ── Comparación ──────────────────────────────────────────────────────────────────

    /** Fracción del texto más corto que está en el otro desde la que dos fragmentos son el mismo pasaje. */
    static final double SOLAPAMIENTO_MISMO_PASAJE = 0.5;

    /** Dos textos base que son, en su mayor parte, el mismo pasaje de la lectura. */
    public static boolean mismoPasaje(String a, String b) {
        if (a == null || b == null || a.isBlank() || b.isBlank()) return false;
        Set<String> ta = trigramas(a), tb = trigramas(b);
        if (ta.isEmpty() || tb.isEmpty()) return false;
        return Math.max(fidelidad(ta, tb), fidelidad(tb, ta)) >= SOLAPAMIENTO_MISMO_PASAJE;
    }

    static double fidelidad(String texto, String material) {
        return fidelidad(trigramas(texto), trigramas(material));
    }

    private static double fidelidad(Set<String> delTexto, Set<String> delMaterial) {
        if (delTexto.isEmpty()) return 0;
        long presentes = delTexto.stream().filter(delMaterial::contains).count();
        return (double) presentes / delTexto.size();
    }

    private static Set<String> trigramas(String s) {
        String[] w = palabras(s);
        Set<String> salida = new HashSet<>();
        for (int i = 0; i + 2 < w.length; i++) salida.add(w[i] + ' ' + w[i + 1] + ' ' + w[i + 2]);
        return salida;
    }

    /** Minúsculas, sin tildes ni signos: el PDF y el modelo no siempre puntúan igual. */
    private static String[] palabras(String s) {
        if (s == null || s.isBlank()) return new String[0];
        String n = Normalizer.normalize(s.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
        return n.isEmpty() ? new String[0] : n.split(" ");
    }
}
