package com.example.tallerintegrador.service.academico;

import com.example.tallerintegrador.service.rag.IngestaAsincronaService;
import com.example.tallerintegrador.service.rag.SegmentadorDocumentoService;
import com.example.tallerintegrador.service.rag.TikaExtractorService;
import com.example.tallerintegrador.service.util.ByteArrayMultipartFile;
import com.example.tallerintegrador.service.util.PdfLiviano;
import com.example.tallerintegrador.service.util.IdHasher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Un libro o cuaderno completo, repartido en semanas.
 *
 * EL PROBLEMA. Si el docente sube un libro entero a una semana, Aria prepara mapa, banco y clase de
 * todo el libro a la vez: preguntas repartidas entre decenas de temas y mucha IA gastada en
 * capítulos que quizá nunca se usen.
 *
 * EL FLUJO. (1) El docente sube el libro y Aria detecta sus capítulos, unidades, fichas o sesiones.
 * (2) El docente elige cuáles guardar, ajusta las páginas y asigna cada uno a una semana, existente o
 * nueva; varios capítulos pueden ir a la misma semana. (3) El PDF se corta por páginas, conservando
 * imágenes, y cada semana recibe solo su parte como un material más, con su propia preparación.
 *
 * El libro original no se guarda: solo se conservan las partes elegidas. Mientras el docente decide,
 * el análisis vive en memoria unas horas.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LibroService {

    private final TikaExtractorService tika;
    private final SegmentadorDocumentoService segmentador;
    private final SemanaService semanas;
    private final IngestaAsincronaService ingesta;
    private final IdHasher idHasher;

    static final int HORAS_DE_VIGENCIA = 3;
    static final int PAGINAS_POR_PARTE = 10;
    static final int MAX_CAPITULOS = 80;
    static final int LINEAS_DE_CABECERA = 6;

    /** De lo más grueso a lo más fino: se usa el primer nivel que parta el libro en dos o más. */
    static final List<Pattern> NIVELES = List.of(
            Pattern.compile("(?iu)^\\s*(unidad|cap[ií]tulo|bloque|m[oó]dulo)\\s*(n\\.?\\s*[°º]?\\s*)?(\\d+|[ivxlc]+)\\b.*"),
            Pattern.compile("(?iu)^\\s*(experiencia\\s+de\\s+aprendizaje|ficha|sesi[oó]n|lecci[oó]n|semana|tema)\\s*(n\\.?\\s*[°º]?\\s*)?(\\d+)\\b.*"));

    public record Capitulo(int indice, String titulo, int desde, int hasta, String muestra) {}

    public record Analisis(String libroId, String nombre, boolean esPdf, int paginas, String metodo, List<Capitulo> capitulos) {}

    /** Una semana destino con los capítulos que recibe. semanaId null crea una semana nueva. */
    /**
     * Qué va a una semana. Con {@code rangos} el docente fijó las páginas a mano (corrigió lo que
     * detectó Aria o agregó una parte): mandan esas páginas y {@code capitulos} solo da el nombre.
     */
    public record Asignacion(List<Integer> capitulos, String semanaId, String nombreTema, List<Rango> rangos) {
        public Asignacion(List<Integer> capitulos, String semanaId, String nombreTema) {
            this(capitulos, semanaId, nombreTema, null);
        }
    }

    /** Páginas de la 1 en adelante, ambas incluidas. */
    public record Rango(int desde, int hasta) {}

    public record Parte(String semanaId, String nombreArchivo, String ingestaId, int paginas) {}

    /** El PDF original queda en un archivo temporal, no en memoria: un cuaderno pesa más de 100 MB. */
    private record Libro(Analisis analisis, java.nio.file.Path archivo, String tipo, Long cursoId, List<String> textos, Instant creado) {}

    private final Map<String, Libro> libros = new ConcurrentHashMap<>();

    /**
     * Como máximo dos libros se analizan a la vez: el backend del servidor tiene 1,5 GB y un
     * cuaderno grande, aun leído desde disco, ocupa memoria mientras se recorre.
     */
    private final java.util.concurrent.Semaphore analizando = new java.util.concurrent.Semaphore(2);

    /**
     * Tope de cada parte guardada. Los archivos se guardan en MongoDB como un solo documento, y un
     * documento no puede pasar de 16 MB. Se avisa antes de crear las semanas.
     */
    static final long MAX_BYTES_POR_PARTE = 15L * 1024 * 1024;

    /** Lee el PDF desde el disco, usando archivos temporales en vez de memoria. */
    private static PDDocument abrir(java.nio.file.Path archivo) throws IOException {
        return PDDocument.load(archivo.toFile(), MemoryUsageSetting.setupTempFileOnly());
    }

    private void olvidar(Libro l) {
        if (l != null && l.archivo() != null) {
            try {
                java.nio.file.Files.deleteIfExists(l.archivo());
            } catch (IOException e) {
                log.debug("[LIBRO] No se pudo borrar el temporal {}: {}", l.archivo(), e.getMessage());
            }
        }
    }

    // ── 1. Analizar ─────────────────────────────────────────────────────────────────

    public Analisis analizar(MultipartFile archivo, Long cursoId) throws IOException {
        libros.entrySet().removeIf(e -> {
            boolean vencido = e.getValue().creado().isBefore(Instant.now().minusSeconds(HORAS_DE_VIGENCIA * 3600L));
            if (vencido) olvidar(e.getValue());
            return vencido;
        });
        boolean turno;
        try {
            turno = analizando.tryAcquire(90, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Se interrumpió la lectura del libro.");
        }
        if (!turno) throw new IOException("Hay otros libros en lectura; inténtalo en un minuto.");
        try {
            return analizarConTurno(archivo, cursoId);
        } finally {
            analizando.release();
        }
    }

    private Analisis analizarConTurno(MultipartFile archivo, Long cursoId) throws IOException {
        java.nio.file.Path temporal = null;
        String nombre = Optional.ofNullable(archivo.getOriginalFilename()).orElse("libro");
        boolean esPdf = nombre.toLowerCase(Locale.ROOT).endsWith(".pdf") || "application/pdf".equals(archivo.getContentType());
        String id = UUID.randomUUID().toString();
        Analisis analisis;
        List<String> textos = List.of();
        if (esPdf) {
            temporal = java.nio.file.Files.createTempFile("libro-", ".pdf");
            archivo.transferTo(temporal);
            try (PDDocument doc = abrir(temporal)) {
                analisis = analizarPdf(doc, id, nombre);
            } catch (IOException | RuntimeException e) {
                java.nio.file.Files.deleteIfExists(temporal);
                throw e;
            }
        } else {
            String texto;
            try {
                texto = tika.extractText(archivo);
            } catch (Exception e) {
                throw new IOException("No se pudo leer el archivo: " + e.getMessage(), e);
            }
            var secciones = segmentador.segmentar(texto).secciones();
            List<Capitulo> caps = new ArrayList<>();
            List<String> partes = new ArrayList<>();
            for (int i = 0; i < secciones.size() && caps.size() < MAX_CAPITULOS; i++) {
                var s = secciones.get(i);
                caps.add(new Capitulo(caps.size(), s.titulo() == null || s.titulo().isBlank() ? "Parte " + (i + 1) : s.titulo(), i + 1, i + 1, muestra(s.texto())));
                partes.add(s.texto());
            }
            analisis = new Analisis(id, nombre, false, secciones.size(), "secciones", caps);
            textos = partes;
        }
        libros.put(id, new Libro(analisis, temporal, archivo.getContentType(), cursoId, textos, Instant.now()));
        log.info("[LIBRO] '{}' · {} páginas · {} capítulos por {}", nombre, analisis.paginas(), analisis.capitulos().size(), analisis.metodo());
        return analisis;
    }

    Analisis analizarPdf(PDDocument doc, String id, String nombre) throws IOException {
        int paginas = doc.getNumberOfPages();
        PDFTextStripper lector = new PDFTextStripper();
        List<String> textoDePagina = new ArrayList<>();
        for (int p = 1; p <= paginas; p++) {
            lector.setStartPage(p);
            lector.setEndPage(p);
            textoDePagina.add(lector.getText(doc));
        }
        // 1) Los marcadores del PDF, si el autor los puso: son la estructura más fiable.
        List<int[]> inicios = new ArrayList<>();
        List<String> titulos = new ArrayList<>();
        var indice = doc.getDocumentCatalog().getDocumentOutline();
        if (indice != null) {
            for (PDOutlineItem item : indice.children()) {
                try {
                    var pagina = item.findDestinationPage(doc);
                    if (pagina == null) continue;
                    int n = doc.getPages().indexOf(pagina) + 1;
                    if (n > 0 && (inicios.isEmpty() || n > inicios.get(inicios.size() - 1)[0])) {
                        inicios.add(new int[]{n});
                        titulos.add(item.getTitle());
                    }
                } catch (IOException ignorado) {
                    // marcador roto: se ignora
                }
            }
        }
        String metodo = "marcadores del PDF";
        // 1b) El índice impreso del libro: los cuadernos del Minedu no traen marcadores y dibujan el
        // título de cada unidad como imagen, pero su índice dice en qué página empieza cada una.
        if (inicios.size() < 2) {
            List<Entrada> indice2 = indiceDelLibro(textoDePagina);
            if (indice2.size() >= 2) {
                inicios.clear();
                titulos.clear();
                metodo = "índice del libro";
                for (Entrada e : indice2) {
                    inicios.add(new int[]{e.pagina()});
                    titulos.add(e.titulo());
                }
            }
        }
        // 2) Los títulos que abren cada página ("Unidad 2", "Ficha 5", "Sesión 3").
        if (inicios.size() < 2) {
            inicios.clear();
            titulos.clear();
            metodo = "títulos de las páginas";
            for (Pattern nivel : NIVELES) {
                List<int[]> hallados = new ArrayList<>();
                List<String> nombres = new ArrayList<>();
                String ultimaClave = null;
                for (int p = 0; p < textoDePagina.size(); p++) {
                    String titulo = tituloDePagina(textoDePagina.get(p), nivel);
                    if (titulo == null) continue;
                    // "Unidad 1 (continuación)" en la página siguiente es la misma unidad, no otra.
                    String claveTitulo = claveDe(titulo, nivel);
                    if (claveTitulo.equals(ultimaClave)) continue;
                    ultimaClave = claveTitulo;
                    hallados.add(new int[]{p + 1});
                    nombres.add(titulo);
                }
                if (hallados.size() >= 2 && hallados.size() <= MAX_CAPITULOS) {
                    inicios = hallados;
                    titulos = nombres;
                    break;
                }
            }
        }
        // 3) Si no hay estructura, partes de igual tamaño que el docente puede ajustar.
        if (inicios.size() < 2) {
            metodo = "partes de " + PAGINAS_POR_PARTE + " páginas";
            inicios.clear();
            titulos.clear();
            for (int p = 1; p <= paginas; p += PAGINAS_POR_PARTE) {
                inicios.add(new int[]{p});
                titulos.add("Páginas " + p + " a " + Math.min(paginas, p + PAGINAS_POR_PARTE - 1));
            }
        }
        List<Capitulo> caps = new ArrayList<>();
        if (inicios.get(0)[0] > 1) {
            int fin = inicios.get(0)[0] - 1;
            caps.add(new Capitulo(0, "Presentación (páginas 1 a " + fin + ")", 1, fin, muestra(String.join(" ", textoDePagina.subList(0, fin)))));
        }
        for (int i = 0; i < inicios.size(); i++) {
            int desde = inicios.get(i)[0];
            int hasta = i + 1 < inicios.size() ? inicios.get(i + 1)[0] - 1 : paginas;
            String titulo = titulos.get(i);
            // Marcadores con nombre de archivo ("Pag 5-24 comunicacion 6to OK_WEB"): el título real está en la página.
            if (esNombreDeArchivo(titulo)) {
                String dePagina = tituloDeRespaldo(textoDePagina.get(desde - 1));
                if (dePagina != null) titulo = dePagina;
            }
            caps.add(new Capitulo(caps.size(), recortar(titulo, 120), desde, hasta,
                    muestra(String.join(" ", textoDePagina.subList(desde - 1, hasta)))));
        }
        return new Analisis(id, nombre, true, paginas, metodo, caps);
    }

    // ── Índice impreso ──────────────────────────────────────────────────────────────

    record Entrada(String titulo, int pagina) {}

    /** "Compartimos juegos divertidos ........ 6" */
    private static final Pattern CON_PUNTOS = Pattern.compile("^(.{3,100}?)\\s*(?:\\.\\s*){4,}\\s*(\\d{1,3})\\s*$");
    private static final Pattern TITULO_DE_INDICE = Pattern.compile("(?iu)^\\s*(índice|indice|contenido|contenidos|¿qué contiene.*|sumario)\\s*$");
    private static final Pattern NUMERO = Pattern.compile("^\\d{1,3}$");
    private static final Pattern RELLENO = Pattern.compile("(?iu)^(unidad|\\.indd|.*\\.indd.*)$");
    static final int PAGINAS_DONDE_BUSCAR_INDICE = 15;

    /**
     * Unidades según el índice impreso, con la página del PDF donde empieza cada una. Entiende los
     * dos formatos de los cuadernos del Minedu: líneas con puntos ("Título .... 26") y la lista de
     * títulos seguida de la lista de números. Las secciones que se repiten en cada unidad ("Leemos",
     * "Escribimos") se descartan: quedan las unidades. Lista vacía si no hay un índice claro.
     */
    static List<Entrada> indiceDelLibro(List<String> textoDePagina) {
        List<String[]> crudas = new ArrayList<>(); // {titulo, numeroImpreso}
        int paginaIndice = -1;
        for (int p = 0; p < Math.min(PAGINAS_DONDE_BUSCAR_INDICE, textoDePagina.size()); p++) {
            List<String> lineas = Arrays.stream(textoDePagina.get(p).split("\\R")).map(String::strip).filter(l -> !l.isEmpty()).toList();
            List<String[]> deEstaPagina = new ArrayList<>();
            // Formato 1: con puntos.
            for (String l : lineas) {
                Matcher m = CON_PUNTOS.matcher(l);
                if (m.matches()) deEstaPagina.add(new String[]{m.group(1).strip(), m.group(2)});
            }
            if (deEstaPagina.size() < 3) {
                // Formato 2: títulos y números por separado, en una página que dice "Índice" o que
                // sigue a una que lo decía.
                boolean esIndice = lineas.stream().anyMatch(l -> TITULO_DE_INDICE.matcher(l).matches()) || (paginaIndice >= 0 && p == paginaIndice + 1);
                deEstaPagina = esIndice ? listasSeparadas(lineas) : List.of();
            }
            if (deEstaPagina.size() >= 2 || (paginaIndice >= 0 && p == paginaIndice + 1 && !deEstaPagina.isEmpty())) {
                crudas.addAll(deEstaPagina);
                paginaIndice = p;
            } else if (paginaIndice >= 0) {
                break;
            }
        }
        if (crudas.size() < 2) return List.of();
        // Las secciones que se repiten en cada unidad no son unidades.
        Map<String, Long> veces = new HashMap<>();
        crudas.forEach(c -> veces.merge(clave(c[0]), 1L, Long::sum));
        List<String[]> unidades = crudas.stream().filter(c -> veces.get(clave(c[0])) == 1).toList();
        if (unidades.size() < 2) unidades = crudas;
        int desfase = desfase(textoDePagina, unidades, paginaIndice);
        List<Entrada> salida = new ArrayList<>();
        int anterior = 0;
        for (String[] u : unidades) {
            int pagina = Integer.parseInt(u[1]) + desfase;
            if (pagina <= anterior || pagina > textoDePagina.size() || pagina <= paginaIndice + 1) continue;
            salida.add(new Entrada(u[0], pagina));
            anterior = pagina;
        }
        return salida;
    }

    /** Formato 2: se juntan los títulos partidos en varias líneas y se emparejan con los números. */
    private static List<String[]> listasSeparadas(List<String> lineas) {
        List<String> titulos = new ArrayList<>();
        List<Integer> numeros = new ArrayList<>();
        StringBuilder actual = new StringBuilder();
        for (int i = 0; i < lineas.size(); i++) {
            String l = lineas.get(i);
            boolean trasUnidad = i > 0 && lineas.get(i - 1).equalsIgnoreCase("unidad");
            if (NUMERO.matcher(l).matches()) {
                // El primer número es el de la página; el que sigue a "UNIDAD" es el de la unidad.
                if (i > 0 && !trasUnidad) numeros.add(Integer.parseInt(l));
                if (actual.length() > 0) { titulos.add(actual.toString().strip()); actual.setLength(0); }
                continue;
            }
            if (TITULO_DE_INDICE.matcher(l).matches() || RELLENO.matcher(l).matches() || l.matches("(?iu)unidad\\s*\\d*")) {
                if (actual.length() > 0) { titulos.add(actual.toString().strip()); actual.setLength(0); }
                continue;
            }
            // Una línea que empieza en minúscula continúa la entrada anterior ("Leemos y escribimos" /
            // "nuestra ficha personal"); una que empieza en mayúscula o con signo es otra.
            boolean sigue = actual.length() > 0 && Character.isLowerCase(l.charAt(0));
            if (actual.length() > 0 && !sigue) { titulos.add(actual.toString().strip()); actual.setLength(0); }
            actual.append(actual.length() > 0 ? " " : "").append(l);
        }
        if (actual.length() > 0) titulos.add(actual.toString().strip());
        List<String[]> salida = new ArrayList<>();
        if (titulos.size() != numeros.size()) return salida;
        for (int i = 0; i < titulos.size(); i++) {
            if (i > 0 && numeros.get(i) <= numeros.get(i - 1)) return List.of();
            salida.add(new String[]{titulos.get(i), String.valueOf(numeros.get(i))});
        }
        return salida;
    }

    /**
     * Diferencia entre el número impreso y la página del PDF (la carátula y las primeras páginas no
     * se numeran). Primero, por el número que muchas páginas traen en su primera línea; si no, por
     * la página donde aparece el título de cada unidad.
     */
    private static int desfase(List<String> textoDePagina, List<String[]> unidades, int paginaIndice) {
        Map<Integer, Integer> votos = new HashMap<>();
        for (int p = paginaIndice + 1; p < textoDePagina.size(); p++) {
            String primera = Arrays.stream(textoDePagina.get(p).split("\\R")).map(String::strip).filter(l -> !l.isEmpty()).findFirst().orElse("");
            if (NUMERO.matcher(primera).matches()) votos.merge(p + 1 - Integer.parseInt(primera), 1, Integer::sum);
        }
        var porNumero = votos.entrySet().stream().max(Map.Entry.comparingByValue());
        if (porNumero.isPresent() && porNumero.get().getValue() >= 3) return porNumero.get().getKey();
        votos.clear();
        for (String[] u : unidades) {
            String buscado = clave(u[0]);
            if (buscado.length() < 8) continue;
            String corto = buscado.substring(0, Math.min(28, buscado.length()));
            for (int p = paginaIndice + 1; p < textoDePagina.size(); p++) {
                if (clave(textoDePagina.get(p)).contains(corto)) { votos.merge(p + 1 - Integer.parseInt(u[1]), 1, Integer::sum); break; }
            }
        }
        return votos.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(0);
    }

    private static String clave(String s) {
        return java.text.Normalizer.normalize(s.toLowerCase(Locale.ROOT), java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replaceAll("[^a-z0-9]+", " ").strip();
    }

    /** El título de la página si una de sus primeras líneas abre un capítulo de ese nivel. */
    /**
     * Cabecera de las fichas del Minedu, pegada al número de página y al grado (02/12/2026, fichas de
     * Comunicación 2 y 4 de secundaria): "5Ficha 1 2.° grado de secundaria", "6 2.° grado de
     * secundaria Ficha 1", "4.° grado de secundariaFicha 1", "Ficha 24.° grado de secundaria". Sin
     * quitarlas, ninguna línea empieza con "Ficha" y el libro se partía en bloques de 10 páginas.
     */
    private static final Pattern NUMERO_DE_PAGINA = Pattern.compile("^\\d{1,3}(?=\\s|\\p{L})\\s*");
    private static final Pattern CABECERA_DE_GRADO = Pattern.compile("(?iu)\\d\\s*\\.?\\s*[°º]\\s*grado\\s+de\\s+(primaria|secundaria)");

    static String sinCabecera(String linea) {
        String l = NUMERO_DE_PAGINA.matcher(linea.trim()).replaceFirst("");
        return CABECERA_DE_GRADO.matcher(l).replaceAll(" ").replaceAll("\\s+", " ").trim();
    }

    static String tituloDePagina(String texto, Pattern nivel) {
        String[] lineas = texto.split("\\R");
        int vistas = 0;
        for (int i = 0; i < lineas.length && vistas < LINEAS_DE_CABECERA; i++) {
            String l = sinCabecera(lineas[i]);
            if (l.isEmpty()) continue;
            // La página del índice nombra todas las fichas: no es el inicio de ninguna.
            if (TITULO_DE_INDICE.matcher(l).matches()) return null;
            vistas++;
            Matcher m = nivel.matcher(l);
            if (m.matches() && l.length() <= 90) {
                // Si la línea es solo "Unidad 2", el nombre suele venir en la siguiente.
                String siguiente = i + 1 < lineas.length ? lineas[i + 1].trim() : "";
                boolean soloNumero = m.groupCount() >= 3 && m.group(3) != null
                        && l.substring(m.end(3)).replaceAll("[\\s.:\\-]", "").isEmpty();
                return soloNumero && !siguiente.isEmpty() && siguiente.length() <= 80 ? l + ": " + siguiente : l;
            }
        }
        return null;
    }

    private static final Pattern NOMBRE_DE_ARCHIVO = Pattern.compile(
            "(?iu).*(_web|\\.indd|\\.pdf|\\bok\\b|\\bpag\\.?\\s*\\d+\\s*-\\s*\\d+|^\\s*(car[aá]tula|untitled|sin t[ií]tulo)).*");
    /** "Unidad" aunque la maqueta la parta en letras o líneas ("UN" / "IDADFortalecemos…"). */
    private static final Pattern NIVEL_PARTIDO = Pattern.compile(
            "(?iu)(?:^|\\n)(?:(\\d{1,3})\\s*\\n)?\\s*(u\\s*n\\s*i\\s*d\\s*a\\s*d|c\\s*a\\s*p\\s*[ií]\\s*t\\s*u\\s*l\\s*o|f\\s*i\\s*c\\s*h\\s*a|s\\s*e\\s*s\\s*i\\s*[oó]\\s*n)[ \\t]*(\\d{1,3})?([^\\n]*)");

    static boolean esNombreDeArchivo(String titulo) {
        return titulo == null || titulo.isBlank() || NOMBRE_DE_ARCHIVO.matcher(titulo).matches();
    }

    /**
     * Título leído de la página cuando el marcador no sirve. Los cuadernos maquetados suelen traer
     * "U N I D A D" letra por letra y el número aparte; se juntan antes de buscar. Si la página no
     * dice "Unidad", se usa su primera frase con aspecto de título.
     */
    static String tituloDeRespaldo(String texto) {
        List<String> lineas = new ArrayList<>();
        for (String l : texto.split("\\R")) {
            String t = l.trim();
            if (!t.isEmpty()) lineas.add(t);
            if (lineas.size() >= 16) break;
        }
        Matcher m = NIVEL_PARTIDO.matcher(String.join("\n", lineas));
        if (m.find()) {
            String palabra = m.group(2).replaceAll("\\s+", "");
            palabra = Character.toUpperCase(palabra.charAt(0)) + palabra.substring(1).toLowerCase(Locale.ROOT);
            String numero = m.group(1) != null ? m.group(1) : m.group(3);
            String nombre = m.group(4).replaceAll("^[\\s.:\\-]+", "").trim();
            if (nombre.isEmpty() || nombre.matches("\\d+")) {
                // El nombre viene en las líneas siguientes, después del número de página.
                String resto = String.join("\n", lineas).substring(m.end());
                nombre = "";
                for (String l : resto.split("\n")) {
                    if (l.isBlank() || l.trim().matches("\\d{1,3}")) continue;
                    nombre = l.trim();
                    break;
                }
            }
            if (nombre.length() > 90) nombre = "";
            return palabra + (numero != null ? " " + numero : "") + (nombre.isEmpty() ? "" : ": " + nombre);
        }
        for (String l : lineas) {
            if (l.length() >= 12 && l.length() <= 90 && l.split("\\s+").length >= 3 && Character.isUpperCase(l.charAt(0))) return l;
        }
        return null;
    }

    /** "unidad|1" tanto para "Unidad 1: Nos comunicamos" como para "UNIDAD 1 (continuación)". */
    static String claveDe(String titulo, Pattern nivel) {
        Matcher m = nivel.matcher(titulo);
        if (!m.matches()) return titulo.toLowerCase(Locale.ROOT);
        String numero = m.groupCount() >= 3 && m.group(3) != null ? m.group(3) : "";
        return m.group(1).toLowerCase(Locale.ROOT).replaceAll("\\s+", " ") + "|" + numero.toLowerCase(Locale.ROOT);
    }

    private static String muestra(String texto) {
        String t = texto == null ? "" : texto.replaceAll("\\s+", " ").trim();
        return recortar(t, 220);
    }

    private static String recortar(String s, int n) {
        return s == null ? "" : s.length() > n ? s.substring(0, n).trim() + "…" : s;
    }

    // ── 2. Repartir ─────────────────────────────────────────────────────────────────

    public List<Parte> repartir(String libroId, Long cursoId, List<Asignacion> asignaciones) throws IOException {
        Libro libro = libros.get(libroId);
        if (libro == null) throw new IllegalArgumentException("El análisis del libro caducó; vuelve a subirlo.");
        if (!Objects.equals(libro.cursoId(), cursoId)) throw new IllegalArgumentException("El libro se analizó para otro curso.");
        if (asignaciones == null || asignaciones.isEmpty()) throw new IllegalArgumentException("Elige al menos un capítulo.");
        Map<Integer, Capitulo> porIndice = new HashMap<>();
        libro.analisis().capitulos().forEach(c -> porIndice.put(c.indice(), c));
        record Preparada(Asignacion a, String nombreTema, MultipartFile archivo, int paginas) {}
        List<Preparada> preparadas = new ArrayList<>();
        String base = libro.analisis().nombre().replaceAll("(?i)\\.(pdf|docx?|txt)$", "");
        // Primero se cortan y miden todas las partes; las semanas se crean solo si todas caben.
        for (Asignacion a : asignaciones) {
            List<Capitulo> elegidos = a.capitulos() == null ? List.of() : a.capitulos().stream().distinct().sorted()
                    .map(porIndice::get).filter(Objects::nonNull).toList();
            boolean aMano = libro.analisis().esPdf() && a.rangos() != null && !a.rangos().isEmpty();
            if (elegidos.isEmpty() && !aMano) continue;
            Set<Integer> numeros = new TreeSet<>();
            if (aMano) {
                for (Rango r : a.rangos()) numeros.addAll(paginasDe(r, libro.analisis().paginas()));
            } else {
                for (Capitulo c : elegidos) for (int p = c.desde(); p <= c.hasta(); p++) numeros.add(p);
            }
            String titulo = !elegidos.isEmpty()
                    ? (elegidos.size() == 1 ? elegidos.get(0).titulo() : elegidos.get(0).titulo() + " y " + (elegidos.size() - 1) + " más")
                    : a.nombreTema() != null && !a.nombreTema().isBlank() ? a.nombreTema().trim() : describir(numeros);
            String nombreTema = a.nombreTema() != null && !a.nombreTema().isBlank() ? a.nombreTema().trim() : titulo;
            MultipartFile archivo;
            int paginas;
            String nombreArchivo = limpiar(base + " - " + titulo);
            if (libro.analisis().esPdf()) {
                byte[] pdf = cortarPdf(libro.archivo(), numeros);
                if (pdf.length > MAX_BYTES_POR_PARTE) {
                    // Primero se intenta achicar sus imágenes; solo si aun así no cabe, se rechaza.
                    long antes = pdf.length;
                    pdf = PdfLiviano.comprimir(pdf);
                    log.info("[LIBRO] «{}» comprimido de {} a {} MB", titulo, Math.round(antes / 1048576.0), Math.round(pdf.length / 1048576.0));
                }
                if (pdf.length > MAX_BYTES_POR_PARTE) {
                    throw new IllegalArgumentException("«" + titulo + "» pesa " + Math.round(pdf.length / 1048576.0)
                            + " MB aun después de comprimirlo, y cada semana admite hasta 15 MB. Reparte esas páginas en más semanas.");
                }
                archivo = new ByteArrayMultipartFile(pdf, nombreArchivo + ".pdf", "application/pdf");
                paginas = numeros.size();
            } else {
                StringBuilder sb = new StringBuilder();
                for (Capitulo c : elegidos) sb.append(c.titulo()).append("\n\n").append(libro.textos().get(c.indice())).append("\n\n");
                archivo = new ByteArrayMultipartFile(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8), nombreArchivo + ".txt", "text/plain");
                paginas = elegidos.size();
            }
            preparadas.add(new Preparada(a, nombreTema, archivo, paginas));
        }
        List<Parte> partes = new ArrayList<>();
        for (Preparada x : preparadas) {
            Long semanaId = x.a().semanaId() == null || x.a().semanaId().isBlank()
                    ? idHasher.decode(semanas.crearSemana(cursoId, x.nombreTema()).getId())
                    : idHasher.decode(x.a().semanaId());
            String ingestaId = ingesta.lanzar(semanaId, List.of(x.archivo()));
            partes.add(new Parte(idHasher.encode(semanaId), x.archivo().getOriginalFilename(), ingestaId, x.paginas()));
        }
        olvidar(libros.remove(libroId));
        log.info("[LIBRO] '{}' repartido en {} semanas", libro.analisis().nombre(), partes.size());
        return partes;
    }

    /** Las páginas de un rango que puso el docente, validadas contra el largo del libro. */
    static List<Integer> paginasDe(Rango r, int total) {
        if (r == null || r.desde() < 1 || r.hasta() < r.desde() || r.hasta() > total) {
            throw new IllegalArgumentException("Las páginas " + (r == null ? "" : r.desde() + " a " + r.hasta())
                    + " no son válidas: el libro va de la 1 a la " + total + ".");
        }
        List<Integer> l = new ArrayList<>();
        for (int p = r.desde(); p <= r.hasta(); p++) l.add(p);
        return l;
    }

    /** "Páginas 7 a 27" o "Páginas 7 a 12 y 20 a 25", para nombrar una parte sin título. */
    static String describir(Set<Integer> numeros) {
        List<String> tramos = new ArrayList<>();
        Integer inicio = null, previo = null;
        for (int p : numeros) {
            if (inicio == null) { inicio = p; previo = p; continue; }
            if (p == previo + 1) { previo = p; continue; }
            tramos.add(inicio.equals(previo) ? String.valueOf(inicio) : inicio + " a " + previo);
            inicio = p; previo = p;
        }
        if (inicio != null) tramos.add(inicio.equals(previo) ? String.valueOf(inicio) : inicio + " a " + previo);
        return (numeros.size() == 1 ? "Página " : "Páginas ") + String.join(", ", tramos);
    }

    /** Copia solo esas páginas, con sus imágenes, a un PDF nuevo. */
    static byte[] cortarPdf(byte[] original, Set<Integer> paginas) throws IOException {
        try (PDDocument fuente = PDDocument.load(original)) {
            return cortar(fuente, paginas);
        }
    }

    static byte[] cortarPdf(java.nio.file.Path original, Set<Integer> paginas) throws IOException {
        try (PDDocument fuente = abrir(original)) {
            return cortar(fuente, paginas);
        }
    }

    private static byte[] cortar(PDDocument fuente, Set<Integer> paginas) throws IOException {
        try (PDDocument nuevo = new PDDocument()) {
            for (int p : paginas) {
                if (p >= 1 && p <= fuente.getNumberOfPages()) nuevo.importPage(fuente.getPage(p - 1));
            }
            ByteArrayOutputStream salida = new ByteArrayOutputStream();
            nuevo.save(salida);
            return salida.toByteArray();
        }
    }

    private static String limpiar(String s) {
        return recortar(s.replaceAll("[\\\\/:*?\"<>|]", " ").replaceAll("\\s+", " ").trim(), 140).replace("…", "");
    }

    public Long cursoDe(String libroId) {
        Libro l = libros.get(libroId);
        return l == null ? null : l.cursoId();
    }
}
