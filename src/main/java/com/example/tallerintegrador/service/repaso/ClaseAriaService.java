package com.example.tallerintegrador.service.repaso;

import com.example.tallerintegrador.agents.ImagenValidadorAgent;
import com.example.tallerintegrador.agents.repaso.GuionClase;
import com.example.tallerintegrador.agents.repaso.VerificadorHojaRepaso;
import com.example.tallerintegrador.entidades.postgres.ClaseAria;
import com.example.tallerintegrador.entidades.postgres.ImagenClase;
import com.example.tallerintegrador.entidades.postgres.Usuario;
import com.example.tallerintegrador.repository.ClaseAriaRepository;
import com.example.tallerintegrador.repository.ImagenClaseRepository;
import com.example.tallerintegrador.service.ia.GeminiService;
import com.example.tallerintegrador.service.ia.PerfilAudiencia;
import com.example.tallerintegrador.service.rag.RagRetrieverService;
import com.example.tallerintegrador.service.util.EnunciadoGuard;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Mini clase de Aria por semana y por grado: expone el mapa conceptual paso a paso, con una
 * pregunta corta tras cada paso y, si hace falta, una ilustración.
 *
 * CONTROL. El guion se escribe solo con el material, pasa por reglas fijas (una sola alternativa
 * correcta, sin referencias al documento) y por el verificador de las hojas de repaso. Si falla,
 * se reescribe una vez con los problemas; si sigue fallando, queda en borrador para el docente.
 *
 * ILUSTRACIONES. Se generan con un estilo por edad: con perritos y gatitos como personajes hasta
 * 1.° de secundaria, sobrio después. Un agente las valida contra el paso, pero ninguna llega al
 * alumno sin que el docente la apruebe: una imagen equivocada enseña algo falso con mucha fuerza.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ClaseAriaService {

    private final ClaseAriaRepository clases;
    private final ImagenClaseRepository imagenes;
    private final MapaConceptualService mapas;
    private final MaterialDelCurso delCurso;
    private final TrabajoDeFondo fondo;
    private final RagRetrieverService rag;
    private final GuionClase guion;
    private final VerificadorHojaRepaso verificador;
    private final GeminiService gemini;
    private final ImagenValidadorAgent validadorImagen;
    private final ObjectMapper mapper = new ObjectMapper();

    @Value("${app.clase.habilitada:true}")
    private boolean habilitada;

    @Value("${app.clase.imagenes:true}")
    private boolean conImagenes;

    static final int MAX_PASOS = 8;
    static final int MAX_IMAGENES = 3;

    /**
     * Primero se buscan las ilustraciones del propio material (ver ImagenesDelMaterial): elegir una
     * cuesta mucho menos que dibujarla y es el mismo dibujo del cuaderno del alumno. Solo si ninguna
     * sirve, y si la generación está encendida, se dibuja una.
     */
    @Value("${app.clase.imagenes-del-material:true}")
    private boolean delMaterial;

    /** Ilustraciones del material que se le muestran al validador de una vez, como mucho. */
    static final int CANDIDATAS_POR_PASO = 4;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ImagenesDelMaterial extractor;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.tallerintegrador.service.academico.ArchivoService archivos;
    static final int INTENTOS_IMAGEN = 2;
    static final int MAX_MATERIAL = 12_000;

    // ── Programación ────────────────────────────────────────────────────────────────

    public void programar(Long materialId) {
        if (!habilitada || materialId == null) return;
        MaterialDelCurso.Origen o = delCurso.origen(materialId);
        if (o == null) return;
        for (Long gradoId : delCurso.gradosDe(o)) {
            fondo.encolar("clase:" + o.semanaId() + ":" + gradoId, () -> generar(o, gradoId));
        }
    }

    public boolean preparando(Long semanaId, Long gradoId) {
        return fondo.pendiente("clase:" + semanaId + ":" + gradoId);
    }

    // ── Generación ──────────────────────────────────────────────────────────────────

    void generar(MaterialDelCurso.Origen o, Long gradoId) {
        List<Map<String, Object>> nodos = nodosParaLaClase(mapas.nodosDeSemana(o.semanaId(), Set.of("ESENCIAL", "APOYO")));
        if (nodos.isEmpty()) {
            log.info("[CLASE] Semana {} sin mapa publicado todavía; no hay clase que armar", o.semanaId());
            return;
        }
        List<ClaseAria> previas = gradoId == null ? clases.findBySemanaIdAndGradoIdIsNull(o.semanaId()) : clases.findBySemanaIdAndGradoId(o.semanaId(), gradoId);
        if (previas.stream().anyMatch(c -> ClaseAria.APROBADA.equals(c.getEstado()))) {
            log.info("[CLASE] La clase de la semana {} para el grado {} ya la aprobó el docente; no se reemplaza", o.semanaId(), gradoId);
            return;
        }
        PerfilAudiencia audiencia = delCurso.audienciaDe(gradoId, o.curso());
        String material = materialPara(o.mongoId(), nodos.stream().map(n -> String.valueOf(n.get("nombre"))).collect(Collectors.joining(", ")));
        String pedido = pedido(nodos, audiencia, material);

        GuionClase.Clase clase = guion.escribir(pedido).content();
        List<String> problemas = problemas(clase, material, audiencia);
        int intentos = 1;
        // Se reintenta mientras quede algo; solo lo que falta a la verdad impide publicar. Un
        // problema de forma (una clave algo larga) no deja a los alumnos sin clase.
        while (!problemas.isEmpty() && intentos < MAX_INTENTOS && (intentos < 2 || problemas.stream().anyMatch(ClaseAriaService::bloquea))) {
            intentos++;
            // El último intento, si sigue habiendo algo falso, lo escribe el modelo de razonamiento.
            GuionClase quien = intentos == MAX_INTENTOS && guionExperto != null && problemas.stream().anyMatch(ClaseAriaService::bloquea) ? guionExperto : guion;
            clase = quien.escribir(pedido + "\n\nUNA REVISIÓN ENCONTRÓ ESTOS PROBLEMAS EN TU VERSIÓN ANTERIOR. CORRÍGELOS:\n- "
                    + String.join("\n- ", problemas)).content();
            problemas = problemas(clase, material, audiencia);
        }
        boolean bloqueada = problemas.stream().anyMatch(ClaseAriaService::bloquea);
        ClaseAria c = previas.isEmpty() ? new ClaseAria() : previas.get(0);
        if (c.getId() != null) imagenes.deleteAll(imagenes.findByClaseIdOrderByPasoAsc(c.getId()));
        c.setSemanaId(o.semanaId());
        c.setGradoId(gradoId);
        c.setContenidoJson(json(clase));
        c.setEstado(bloqueada ? ClaseAria.BORRADOR : ClaseAria.PUBLICADA);
        c.setObservaciones(problemas.isEmpty() ? null : String.join("\n", problemas));
        c.setIntentos(intentos);
        c.setGeneradaEn(LocalDateTime.now());
        c = clases.save(c);
        log.info("[CLASE] Semana {} · grado {} · {} pasos · {} · {} intento(s)", o.semanaId(), gradoId, clase.pasos().size(), c.getEstado(), intentos);
        if (conImagenes || delMaterial) ilustrar(c, clase, audiencia, o.mongoId(), nodos);
    }

    /** Los esenciales en el orden del material; si son pocos, se completa con los de apoyo. */
    static List<Map<String, Object>> nodosParaLaClase(List<Map<String, Object>> nodos) {
        List<Map<String, Object>> esenciales = nodos.stream().filter(n -> "ESENCIAL".equals(n.get("importancia"))).toList();
        List<Map<String, Object>> salida = new ArrayList<>(esenciales.subList(0, Math.min(MAX_PASOS, esenciales.size())));
        for (var n : nodos) {
            if (salida.size() >= Math.max(3, Math.min(MAX_PASOS, esenciales.size()))) break;
            if (!salida.contains(n)) salida.add(n);
        }
        return salida;
    }

    static String pedido(List<Map<String, Object>> nodos, PerfilAudiencia audiencia, String material) {
        StringBuilder sb = new StringBuilder("ESTUDIANTE:\n").append(audiencia.instruccion()).append("\n\nNODOS DEL MAPA, EN ORDEN:\n");
        for (var n : nodos) sb.append("- ").append(n.get("nombre")).append(": ").append(n.get("definicion")).append('\n');
        return sb.append("\nMATERIAL:\n").append(material).toString();
    }

    /** Reglas fijas sobre las preguntas intercaladas, y el verificador sobre la verdad del guion. */
    List<String> problemas(GuionClase.Clase clase, String material, PerfilAudiencia audiencia) {
        List<String> problemas = new ArrayList<>(problemasDePreguntas(clase));
        try {
            VerificadorHojaRepaso.Revision r = verificador.revisar("ESTUDIANTE:\n" + audiencia.descripcion() + "\n\nMATERIAL:\n" + material
                    + "\n\nHOJA (es el guion de una clase):\n" + json(clase)).content();
            List<String> notas = r.problemas() == null ? List.of() : r.problemas();
            if (!r.aprobada()) {
                problemas.addAll(notas.isEmpty() ? List.of("El verificador no aprobó el guion.") : notas);
            } else if (Boolean.FALSE.equals(r.alternativasCreibles())) {
                // Distractores absurdos o mal escritos: se pide corregirlos, pero no dejan a los
                // alumnos sin clase (son problema de forma, no de verdad).
                List<String> deAlternativas = notas.stream().filter(x -> x.startsWith("Alternativas")).toList();
                (deAlternativas.isEmpty() ? List.of("Alternativas: hay distractores poco creíbles o mal escritos.") : deAlternativas)
                        .forEach(x -> problemas.add(DE_FORMA + x));
            }
        } catch (Exception e) {
            problemas.add("No se pudo verificar automáticamente; revísala antes de publicarla.");
        }
        return problemas;
    }

    static final int MAX_INTENTOS = 3;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @org.springframework.beans.factory.annotation.Qualifier("guionClaseExperto")
    private GuionClase guionExperto;
    /** Prefijo de los problemas de forma: se corrigen si se puede, pero no impiden publicar. */
    static final String DE_FORMA = "[forma] ";

    static boolean bloquea(String problema) {
        return problema == null || !problema.startsWith(DE_FORMA);
    }

    static List<String> problemasDePreguntas(GuionClase.Clase clase) {
        List<String> problemas = new ArrayList<>();
        if (clase == null || clase.pasos() == null || clase.pasos().isEmpty()) return List.of("El guion no trae pasos.");
        for (int i = 0; i < clase.pasos().size(); i++) {
            var p = clase.pasos().get(i).pregunta();
            String paso = "Paso " + (i + 1) + ": ";
            if (p == null || p.enunciado() == null || p.enunciado().isBlank()) { problemas.add(paso + "no tiene pregunta."); continue; }
            List<String> ops = p.opciones() == null ? List.of() : p.opciones();
            if (ops.size() < 2 || ops.size() > 4) problemas.add(paso + "la pregunta debe tener de 2 a 4 alternativas.");
            if (ops.stream().map(o -> o.trim().toLowerCase(Locale.ROOT)).distinct().count() != ops.size()) problemas.add(paso + "hay alternativas repetidas.");
            if (p.correcta() == null || ops.stream().noneMatch(o -> o.trim().equals(p.correcta().trim()))) {
                problemas.add(paso + "la respuesta correcta no coincide exactamente con ninguna alternativa.");
            }
            if (EnunciadoGuard.contieneReferenciaEstructural(p.enunciado())) problemas.add(paso + "la pregunta cita el documento.");
            if (com.example.tallerintegrador.service.util.ReactivoOpcionMultipleGuard.claveDelataPorLargo(ops, p.correcta())) {
                problemas.add(DE_FORMA + paso + com.example.tallerintegrador.service.util.ReactivoOpcionMultipleGuard.explicarLargo(ops, p.correcta()));
            }
        }
        return problemas;
    }

    private String aclaraciones(String mongoId) {
        try {
            return mapasConceptuales == null ? "" : mapasConceptuales.aclaracionesDeArchivo(mongoId);
        } catch (Exception e) {
            return "";
        }
    }

    @org.springframework.beans.factory.annotation.Autowired
    @org.springframework.context.annotation.Lazy
    private MapaConceptualService mapasConceptuales;

    private String materialPara(String mongoId, String consulta) {
        try {
            String texto = rag.recuperar(consulta, mongoId).stream().map(RagRetrieverService.ChunkRelevante::texto)
                    .filter(Objects::nonNull).collect(Collectors.joining("\n\n"));
            // Las aclaraciones van primero: el material se contradice ahí y ya se decidió qué enseñar.
            return aclaraciones(mongoId) + (texto.length() > MAX_MATERIAL ? texto.substring(0, MAX_MATERIAL) : texto);
        } catch (Exception e) {
            return "";
        }
    }

    // ── Ilustraciones ───────────────────────────────────────────────────────────────

    /** Con animales hasta 1.° de secundaria; sobrio después. */
    static String estiloPara(PerfilAudiencia a) {
        return a.esConocido() && (!a.secundaria() || a.grado() == 1) ? "ANIMALES" : "SOBRIO";
    }

    static String promptImagen(String estilo, GuionClase.Paso paso) {
        String base = "ANIMALES".equals(estilo)
                ? "Ilustración educativa para niños, estilo caricatura amable, colores suaves y fondo limpio. "
                  + "Cuando el tema lo permita, los personajes son perritos y gatitos, pero sin cambiar la ciencia del concepto: "
                  + "si algo se atrae, se dibuja atrayéndose; si algo se repele, se dibuja repeliéndose. "
                : "Ilustración educativa sobria, estilo libro de texto, colores planos y fondo limpio. ";
        return base + "Representa con exactitud: " + paso.ilustracion() + ". Idea que debe quedar clara: " + paso.explicacion()
                + " Sin texto, sin letras y sin números dentro de la imagen.";
    }

    private void ilustrar(ClaseAria c, GuionClase.Clase clase, PerfilAudiencia audiencia, String mongoId, List<Map<String, Object>> nodos) {
        String estilo = estiloPara(audiencia);
        // Las ilustraciones del material y el texto de cada página, una sola vez por clase.
        List<ImagenesDelMaterial.Candidata> candidatas = List.of();
        List<String> textos = List.of();
        if (delMaterial && extractor != null && archivos != null) {
            var archivo = archivos.buscar(mongoId).orElse(null);
            boolean esPdf = archivo != null && archivo.getArchivoFisico() != null
                    && ((archivo.getTipo() != null && archivo.getTipo().contains("pdf"))
                        || (archivo.getNombre() != null && archivo.getNombre().toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")));
            if (esPdf) {
                candidatas = extractor.extraer(archivo.getArchivoFisico());
                if (!candidatas.isEmpty()) textos = extractor.textoDePaginas(archivo.getArchivoFisico());
            }
        }
        Map<String, String> evidencia = new java.util.HashMap<>();
        for (var n : nodos) evidencia.put(String.valueOf(n.get("nombre")), String.valueOf(n.getOrDefault("evidencia", "")));
        java.util.Set<ImagenesDelMaterial.Candidata> usadas = new java.util.HashSet<>();
        int hechas = 0;
        for (int i = 0; i < clase.pasos().size() && hechas < MAX_IMAGENES; i++) {
            GuionClase.Paso paso = clase.pasos().get(i);
            if (paso.ilustracion() == null || paso.ilustracion().isBlank()) continue;
            ImagenClase img = candidatas.isEmpty() ? null
                    : delMaterial(c.getId(), i, paso, candidatas, textos, evidencia.get(paso.nodo()), usadas);
            if (img == null && conImagenes) img = dibujar(c.getId(), i, estilo, paso);
            if (img == null) continue;
            hechas++;
            imagenes.save(img);
        }
    }

    /**
     * La ilustración del material que mejor sirve para el paso: se buscan en la página donde está
     * la cita de su concepto (o en las vecinas) y el validador elige entre ellas en una sola llamada.
     * Null si ninguna sirve.
     */
    private ImagenClase delMaterial(Long claseId, int i, GuionClase.Paso paso, List<ImagenesDelMaterial.Candidata> candidatas,
                                   List<String> textos, String cita, java.util.Set<ImagenesDelMaterial.Candidata> usadas) {
        List<Integer> paginas = ImagenesDelMaterial.paginasDe(cita, textos);
        List<ImagenesDelMaterial.Candidata> opciones = candidatas.stream()
                .filter(x -> !usadas.contains(x) && paginas.contains(x.pagina())).toList();
        if (opciones.isEmpty()) {
            opciones = candidatas.stream().filter(x -> !usadas.contains(x)
                    && paginas.stream().anyMatch(p -> Math.abs(p - x.pagina()) == 1)).toList();
        }
        // Un material corto: se pueden mirar todas.
        if (opciones.isEmpty() && candidatas.size() <= CANDIDATAS_POR_PASO) {
            opciones = candidatas.stream().filter(x -> !usadas.contains(x)).toList();
        }
        if (opciones.isEmpty()) return null;
        opciones = opciones.subList(0, Math.min(CANDIDATAS_POR_PASO, opciones.size()));
        String pregunta = paso.pregunta() == null ? "" : paso.pregunta().enunciado();
        ImagenValidadorAgent.Eleccion e = validadorImagen.elegirDelMaterial(paso.ilustracion(), paso.explicacion(), pregunta,
                opciones.stream().map(ImagenesDelMaterial.Candidata::jpeg).toList());
        if (e.elegida() <= 0) {
            log.info("[CLASE] Paso {} de la clase {}: ninguna ilustración del material sirve ({})", i + 1, claseId, e.motivo());
            return null;
        }
        ImagenesDelMaterial.Candidata elegida = opciones.get(e.elegida() - 1);
        usadas.add(elegida);
        ImagenClase img = new ImagenClase();
        img.setClaseId(claseId);
        img.setPaso(i);
        img.setEstilo(ESTILO_MATERIAL);
        img.setPrompt("Ilustración del material, página " + elegida.pagina() + (elegida.vectorial() ? " (recorte del dibujo)" : ""));
        img.setCreadaEn(LocalDateTime.now());
        img.setDatos(elegida.jpeg());
        img.setValidacion(e.motivo());
        // Como las generadas, espera a que el docente la apruebe.
        img.setEstado(ImagenClase.PENDIENTE);
        log.info("[CLASE] Imagen del paso {} de la clase {} · del material, página {}", i + 1, claseId, elegida.pagina());
        return img;
    }

    static final String ESTILO_MATERIAL = "MATERIAL";

    private ImagenClase dibujar(Long claseId, int i, String estilo, GuionClase.Paso paso) {
        ImagenClase img = new ImagenClase();
        img.setClaseId(claseId);
        img.setPaso(i);
        img.setEstilo(estilo);
        img.setPrompt(promptImagen(estilo, paso));
        img.setCreadaEn(LocalDateTime.now());
        try {
            boolean conAnimales = "ANIMALES".equals(estilo);
            String prompt = img.getPrompt();
            ImagenValidadorAgent.Veredicto v = null;
            String base64 = null;
            // Un segundo intento con el motivo del rechazo como corrección.
            for (int intento = 1; intento <= INTENTOS_IMAGEN; intento++) {
                base64 = gemini.generarImagenConImagen3(prompt);
                v = validadorImagen.validarIlustracion(paso.ilustracion(), paso.explicacion(), conAnimales, base64);
                if (v.valida()) break;
                prompt = img.getPrompt() + " Corrige esto de la versión anterior: " + v.motivo();
            }
            img.setPrompt(prompt);
            img.setDatos(com.example.tallerintegrador.service.util.ImagenLiviana.aJpeg(Base64.getDecoder().decode(base64)));
            img.setValidacion(v.motivo());
            // Aun validada, espera al docente; si el validador la rechaza, el docente puede pedir otra.
            img.setEstado(v.valida() ? ImagenClase.PENDIENTE : ImagenClase.FALLIDA);
        } catch (Exception e) {
            img.setEstado(ImagenClase.FALLIDA);
            img.setValidacion("No se pudo generar: " + e.getMessage());
        }
        log.info("[CLASE] Imagen del paso {} de la clase {} · {}", i + 1, claseId, img.getEstado());
        return img;
    }

    // ── Lo que ven el alumno y el docente ───────────────────────────────────────────

    /** La imagen no viaja en el JSON: se pide aparte por su `url`, que cambia si se vuelve a dibujar. */
    public record Imagen(Long id, int paso, String estado, String estilo, String validacion, String url) {}

    public record Vista(Long id, Long gradoId, String grado, String estado, Map<String, Object> contenido, String observaciones, List<Imagen> imagenes) {}

    public record ParaAlumno(Vista clase, boolean preparando) {}

    public ParaAlumno paraAlumno(Long semanaId, Usuario alumno) {
        Long gradoId = alumno != null && alumno.getGrado() != null ? alumno.getGrado().getId() : null;
        List<ClaseAria> suyas = gradoId == null ? clases.findBySemanaIdAndGradoIdIsNull(semanaId) : clases.findBySemanaIdAndGradoId(semanaId, gradoId);
        Vista v = suyas.stream().filter(ClaseAria::visibleParaAlumno).findFirst().map(c -> vista(c, false)).orElse(null);
        return new ParaAlumno(v, v == null && preparando(semanaId, gradoId));
    }

    public List<Vista> paraDocente(Long semanaId) {
        return clases.findBySemanaIdOrderByIdAsc(semanaId).stream().map(c -> vista(c, true)).toList();
    }

    public Vista revisar(Long claseId, String estado, Long docenteId) {
        ClaseAria c = clases.findById(claseId).orElseThrow(() -> new IllegalArgumentException("Clase no encontrada"));
        if (!List.of(ClaseAria.APROBADA, ClaseAria.OCULTA, ClaseAria.BORRADOR).contains(estado)) throw new IllegalArgumentException("Estado no válido: " + estado);
        c.setEstado(estado);
        c.setRevisadaPor(docenteId);
        c.setRevisadaEn(LocalDateTime.now());
        return vista(clases.save(c), true);
    }

    public void revisarImagen(Long imagenId, String estado, Long docenteId) {
        ImagenClase img = imagenes.findById(imagenId).orElseThrow(() -> new IllegalArgumentException("Imagen no encontrada"));
        if (!List.of(ImagenClase.APROBADA, ImagenClase.RECHAZADA).contains(estado)) throw new IllegalArgumentException("Estado no válido: " + estado);
        if (ImagenClase.APROBADA.equals(estado) && img.getDatos() == null) throw new IllegalArgumentException("Esa imagen no se pudo generar.");
        img.setEstado(estado);
        img.setRevisadaPor(docenteId);
        imagenes.save(img);
    }

    /** El docente pide otra imagen para ese paso; se dibuja en segundo plano. */
    public void otraImagen(Long imagenId) {
        ImagenClase img = imagenes.findById(imagenId).orElseThrow(() -> new IllegalArgumentException("Imagen no encontrada"));
        ClaseAria c = clases.findById(img.getClaseId()).orElseThrow(() -> new IllegalArgumentException("Clase no encontrada"));
        GuionClase.Paso paso = leer(c).pasos().get(img.getPaso());
        fondo.encolar("imagen:" + imagenId, () -> {
            ImagenClase nueva = dibujar(c.getId(), img.getPaso(), img.getEstilo(), paso);
            nueva.setId(img.getId());
            imagenes.save(nueva);
        });
    }

    public record Archivo(byte[] datos, String tipo) {}

    /**
     * Los bytes de una imagen. El alumno solo recibe las aprobadas. Las guardadas antes en PNG se
     * convierten a JPEG liviano la primera vez que se piden.
     */
    public Archivo archivo(Long imagenId, boolean docente) {
        ImagenClase img = imagenes.findById(imagenId).orElseThrow(() -> new IllegalArgumentException("Imagen no encontrada"));
        if (img.getDatos() == null || (!docente && !ImagenClase.APROBADA.equals(img.getEstado()))) {
            throw new IllegalArgumentException("Imagen no disponible");
        }
        if (!com.example.tallerintegrador.service.util.ImagenLiviana.esJpeg(img.getDatos())) {
            byte[] liviana = com.example.tallerintegrador.service.util.ImagenLiviana.aJpeg(img.getDatos());
            if (liviana != img.getDatos()) {
                img.setDatos(liviana);
                imagenes.save(img);
            }
        }
        return new Archivo(img.getDatos(), com.example.tallerintegrador.service.util.ImagenLiviana.tipo(img.getDatos()));
    }

    public Long semanaDe(Long claseId) {
        return clases.findById(claseId).map(ClaseAria::getSemanaId).orElseThrow(() -> new IllegalArgumentException("Clase no encontrada"));
    }

    public Long semanaDeImagen(Long imagenId) {
        return imagenes.findById(imagenId).map(ImagenClase::getClaseId).map(this::semanaDe)
                .orElseThrow(() -> new IllegalArgumentException("Imagen no encontrada"));
    }

    @SuppressWarnings("unchecked")
    private Vista vista(ClaseAria c, boolean docente) {
        Map<String, Object> contenido;
        try {
            contenido = mapper.readValue(c.getContenidoJson(), LinkedHashMap.class);
        } catch (Exception e) {
            contenido = Map.of();
        }
        List<Imagen> imgs = imagenes.findByClaseIdOrderByPasoAsc(c.getId()).stream()
                .filter(i -> docente || ImagenClase.APROBADA.equals(i.getEstado()))
                .map(i -> new Imagen(i.getId(), i.getPaso(), i.getEstado(), i.getEstilo(), docente ? i.getValidacion() : null,
                        i.getDatos() == null ? null : "/clases/imagen/" + i.getId() + "/archivo?v=" + i.getCreadaEn().toLocalTime().toSecondOfDay()))
                .toList();
        String grado = c.getGradoId() == null ? null : delCurso.grados().findById(c.getGradoId()).map(g -> g.getNombre()).orElse(null);
        return new Vista(c.getId(), c.getGradoId(), grado, c.getEstado(), contenido, docente ? c.getObservaciones() : null, imgs);
    }

    private GuionClase.Clase leer(ClaseAria c) {
        try {
            return mapper.readValue(c.getContenidoJson(), GuionClase.Clase.class);
        } catch (Exception e) {
            throw new IllegalStateException("La clase guardada no se puede leer", e);
        }
    }

    private String json(Object o) {
        try {
            return mapper.writeValueAsString(o);
        } catch (Exception e) {
            throw new IllegalStateException("No se pudo guardar la clase", e);
        }
    }
}
