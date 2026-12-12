package com.example.tallerintegrador.service.repaso;

import com.example.tallerintegrador.agents.repaso.ConstructorMapa;
import com.example.tallerintegrador.entidades.postgres.MapaConceptual;
import com.example.tallerintegrador.repository.MapaConceptualRepository;
import com.example.tallerintegrador.service.academico.ArchivoService;
import com.example.tallerintegrador.service.rag.SegmentadorDocumentoService;
import com.example.tallerintegrador.service.rag.TikaExtractorService;
import com.example.tallerintegrador.service.util.ByteArrayMultipartFile;
import com.example.tallerintegrador.service.util.NormalizadorConcepto;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Mapa conceptual completo del material, armado al subirlo y revisado por el docente.
 *
 * CÓMO SE ARMA. Se lee el documento entero y se parte en bloques de secciones. Cada bloque produce
 * un mapa parcial y los parciales se unen por nombre de concepto. Un material de 40 páginas son
 * dos o tres bloques; una obra de 600, unos ciento cincuenta. Así ninguna parte se lee de pasada.
 *
 * CÓMO SE CONTROLA. Cada nodo trae una cita del material y aquí se comprueba que esa cita exista
 * de verdad en el texto. Los nodos sin respaldo se marcan; si pasan del 10 %, el mapa queda en
 * borrador para el docente en lugar de publicarse. Se mide además qué proporción de las secciones
 * quedó con al menos un nodo: si a Aria se le escapa una parte, se ve.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MapaConceptualService {

    private final MapaConceptualRepository mapas;
    private final ArchivoService archivos;
    private final TikaExtractorService tika;
    private final SegmentadorDocumentoService segmentador;
    private final ConstructorMapa constructor;
    private final TrabajoDeFondo fondo;
    private final MaterialDelCurso delCurso;
    private final ObjectMapper mapper = new ObjectMapper();

    @Value("${app.mapa.habilitado:true}")
    private boolean habilitado;

    /** Caracteres por bloque leído en una llamada. */
    static final int CARACTERES_POR_BLOQUE = 12_000;
    /** Tope de bloques: unas 600 páginas. Más allá, el docente debería subir el material por capítulos. */
    @Value("${app.mapa.max-bloques:150}")
    private int maxBloques = 150;
    /** Proporción de nodos sin respaldo a partir de la cual el mapa espera al docente. */
    static final double MAXIMO_SIN_EVIDENCIA = 0.10;
    static final List<String> IMPORTANCIAS = List.of("ESENCIAL", "APOYO", "ACCESORIO");

    // ── Programación ────────────────────────────────────────────────────────────────

    public void programar(Long materialId) {
        if (!habilitado || materialId == null) return;
        MaterialDelCurso.Origen o = delCurso.origen(materialId);
        if (o != null) fondo.encolar("mapa:" + materialId, () -> generar(o));
    }

    public boolean preparando(Long materialId) {
        return fondo.pendiente("mapa:" + materialId);
    }

    // ── Construcción ────────────────────────────────────────────────────────────────

    void generar(MaterialDelCurso.Origen o) {
        var archivo = archivos.buscar(o.mongoId()).orElse(null);
        if (archivo == null || archivo.getArchivoFisico() == null) return;
        String texto;
        try {
            texto = tika.extractText(new ByteArrayMultipartFile(archivo.getArchivoFisico(), archivo.getNombre(), archivo.getTipo()));
        } catch (Exception e) {
            log.warn("[MAPA] No se pudo leer el material {}: {}", o.materialId(), e.getMessage());
            return;
        }
        List<SegmentadorDocumentoService.Seccion> secciones = segmentador.segmentar(texto).secciones();
        List<String> bloques = bloques(secciones, CARACTERES_POR_BLOQUE, maxBloques);
        List<ConstructorMapa.MapaParcial> parciales = new ArrayList<>();
        for (String bloque : bloques) {
            try {
                parciales.add(constructor.construir(bloque).content());
            } catch (Exception e) {
                log.warn("[MAPA] Un bloque del material {} no se pudo leer: {}", o.materialId(), e.getMessage());
            }
        }
        if (parciales.isEmpty()) return;
        Map<String, Object> mapa = fusionar(parciales, texto, secciones);

        MapaConceptual m = mapas.findFirstByMaterialIdOrderByIdDesc(o.materialId())
                .filter(previo -> !MapaConceptual.APROBADO.equals(previo.getEstado()))
                .orElseGet(MapaConceptual::new);
        if (m.getId() == null && mapas.findFirstByMaterialIdOrderByIdDesc(o.materialId()).isPresent()) {
            log.info("[MAPA] El material {} ya tiene un mapa aprobado por el docente; no se reemplaza", o.materialId());
            return;
        }
        int nodos = ((List<?>) mapa.get("nodos")).size();
        int sinEvidencia = (int) mapa.get("nodosSinEvidencia");
        m.setMaterialId(o.materialId());
        m.setSemanaId(o.semanaId());
        m.setContenidoJson(json(mapa));
        m.setNodos(nodos);
        m.setNodosSinEvidencia(sinEvidencia);
        m.setSeccionesCubiertas((int) mapa.get("seccionesCubiertas"));
        m.setSeccionesTotal(secciones.size());
        m.setEstado(nodos >= 3 && sinEvidencia <= nodos * MAXIMO_SIN_EVIDENCIA ? MapaConceptual.PUBLICADO : MapaConceptual.BORRADOR);
        m.setGeneradoEn(LocalDateTime.now());
        mapas.save(m);
        log.info("[MAPA] Material {} · {} bloques · {} nodos · {} sin respaldo · {}/{} secciones cubiertas · {}",
                o.materialId(), bloques.size(), nodos, sinEvidencia, m.getSeccionesCubiertas(), secciones.size(), m.getEstado());
    }

    /** Agrupa secciones enteras en bloques; una sección más larga que el bloque se parte. */
    static List<String> bloques(List<SegmentadorDocumentoService.Seccion> secciones, int tope, int maximo) {
        List<String> salida = new ArrayList<>();
        StringBuilder actual = new StringBuilder();
        for (var s : secciones) {
            String cuerpo = "SECCIÓN: " + (s.titulo() == null ? "(sin título)" : s.titulo()) + "\n" + s.texto() + "\n\n";
            for (int i = 0; i < cuerpo.length(); i += tope) {
                String parte = cuerpo.substring(i, Math.min(cuerpo.length(), i + tope));
                if (actual.length() + parte.length() > tope && actual.length() > 0) {
                    salida.add(actual.toString());
                    actual.setLength(0);
                }
                actual.append(parte);
            }
        }
        if (actual.length() > 0) salida.add(actual.toString());
        return salida.size() > maximo ? salida.subList(0, maximo) : salida;
    }

    /** Une los mapas parciales por nombre de concepto y comprueba cada cita contra el material. */
    static Map<String, Object> fusionar(List<ConstructorMapa.MapaParcial> parciales, String material,
                                        List<SegmentadorDocumentoService.Seccion> secciones) {
        String fuente = normalizar(material);
        Map<String, Map<String, Object>> porNombre = new LinkedHashMap<>();
        Map<String, String> idPorNombre = new HashMap<>();
        List<String> preguntas = new ArrayList<>();
        for (var p : parciales) {
            for (var n : nulos(p.nodos())) {
                if (n.nombre() == null || n.nombre().isBlank()) continue;
                String clave = NormalizadorConcepto.canonizar(n.nombre());
                Map<String, Object> nodo = porNombre.get(clave);
                String importancia = IMPORTANCIAS.contains(n.importancia()) ? n.importancia() : "APOYO";
                if (nodo == null) {
                    String id = "n" + (porNombre.size() + 1);
                    nodo = new LinkedHashMap<>();
                    nodo.put("id", id);
                    nodo.put("nombre", n.nombre().trim());
                    nodo.put("tipo", n.tipo());
                    nodo.put("importancia", importancia);
                    nodo.put("definicion", n.definicion());
                    nodo.put("evidencia", n.evidencia());
                    nodo.put("seccion", n.seccion());
                    nodo.put("conEvidencia", citaEnMaterial(n.evidencia(), fuente));
                    porNombre.put(clave, nodo);
                    idPorNombre.put(clave, id);
                } else {
                    // La importancia más alta gana: si en una parte es esencial, lo es.
                    if (IMPORTANCIAS.indexOf(importancia) < IMPORTANCIAS.indexOf(String.valueOf(nodo.get("importancia")))) {
                        nodo.put("importancia", importancia);
                    }
                    if (!Boolean.TRUE.equals(nodo.get("conEvidencia")) && citaEnMaterial(n.evidencia(), fuente)) {
                        nodo.put("evidencia", n.evidencia());
                        nodo.put("conEvidencia", true);
                    }
                }
            }
            for (String q : nulos(p.preguntasDelMaterial())) if (q != null && !q.isBlank() && !preguntas.contains(q.trim())) preguntas.add(q.trim());
        }
        List<Map<String, Object>> relaciones = new ArrayList<>();
        Set<String> vistas = new HashSet<>();
        for (var p : parciales) {
            for (var r : nulos(p.relaciones())) {
                String desde = idPorNombre.get(NormalizadorConcepto.canonizar(String.valueOf(r.desde())));
                String hacia = idPorNombre.get(NormalizadorConcepto.canonizar(String.valueOf(r.hacia())));
                if (desde == null || hacia == null || desde.equals(hacia) || !vistas.add(desde + ">" + hacia)) continue;
                relaciones.add(new LinkedHashMap<>(Map.of("desde", desde, "hacia", hacia, "etiqueta", r.etiqueta() == null ? "" : r.etiqueta())));
            }
        }
        // Un nodo que no se une a ningún otro no es parte del mapa: suelen ser palabras de la ficha
        // ("Material", "Instrumento"). Los esenciales se conservan aunque queden sueltos.
        Set<String> unidos = new HashSet<>();
        for (var r : relaciones) { unidos.add(String.valueOf(r.get("desde"))); unidos.add(String.valueOf(r.get("hacia"))); }
        porNombre.values().removeIf(n -> !relaciones.isEmpty() && !unidos.contains(String.valueOf(n.get("id")))
                && !"ESENCIAL".equals(n.get("importancia")));
        List<Map<String, Object>> nodos = new ArrayList<>(porNombre.values());
        // Una sección está cubierta si contiene la cita de al menos un nodo: se comprueba en el
        // texto, no en el título que el modelo le haya puesto.
        List<String> citas = nodos.stream().filter(n -> Boolean.TRUE.equals(n.get("conEvidencia")))
                .map(n -> String.valueOf(n.get("evidencia"))).toList();
        int cubiertas = (int) secciones.stream().map(sec -> normalizar(sec.texto()))
                .filter(t -> citas.stream().anyMatch(c -> citaEnMaterial(c, t))).count();
        Map<String, Object> mapa = new LinkedHashMap<>();
        mapa.put("nodos", nodos);
        mapa.put("relaciones", relaciones);
        mapa.put("preguntasDelMaterial", preguntas);
        mapa.put("secciones", secciones.stream().map(SegmentadorDocumentoService.Seccion::titulo).toList());
        mapa.put("nodosSinEvidencia", (int) nodos.stream().filter(n -> !Boolean.TRUE.equals(n.get("conEvidencia"))).count());
        mapa.put("seccionesCubiertas", cubiertas);
        mapa.put("contradicciones", contradicciones(parciales, fuente));
        return mapa;
    }

    static final Set<String> DECISIONES = Set.of("DATOS", "TEXTO", "NO_EVALUAR");

    /**
     * Contradicciones del material, una por tema. Solo valen si las dos citas están de verdad en el
     * material: una contradicción inventada cambiaría lo que se enseña sin motivo.
     */
    static List<Map<String, Object>> contradicciones(List<ConstructorMapa.MapaParcial> parciales, String fuente) {
        List<Map<String, Object>> salida = new ArrayList<>();
        Set<String> temas = new HashSet<>();
        for (var p : parciales) {
            for (var c : nulos(p.contradicciones())) {
                if (c == null || c.tema() == null || c.tema().isBlank()) continue;
                if (!citaEnMaterial(c.citaDatos(), fuente) || !citaEnMaterial(c.citaTexto(), fuente)) continue;
                if (!temas.add(NormalizadorConcepto.canonizar(c.tema()))) continue;
                String decision = c.seEnsena() == null ? "NO_EVALUAR" : c.seEnsena().trim().toUpperCase(Locale.ROOT);
                if (!DECISIONES.contains(decision)) decision = "NO_EVALUAR";
                if (!"NO_EVALUAR".equals(decision) && (c.versionCorrecta() == null || c.versionCorrecta().isBlank())) decision = "NO_EVALUAR";
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("tema", c.tema().trim());
                x.put("loQueMuestranLosDatos", c.loQueMuestranLosDatos());
                x.put("loQueAfirmaElTexto", c.loQueAfirmaElTexto());
                x.put("citaDatos", c.citaDatos());
                x.put("citaTexto", c.citaTexto());
                x.put("seEnsena", decision);
                x.put("versionCorrecta", "NO_EVALUAR".equals(decision) ? "" : c.versionCorrecta().trim());
                salida.add(x);
            }
        }
        return salida;
    }

    /**
     * Lo que todo generador debe saber antes de leer el material: dónde se contradice y qué se
     * decidió enseñar. Se antepone al material en el banco, la charla, la clase, las hojas y sus
     * verificadores; así todos siguen la misma versión. Vacío si el material no se contradice.
     */
    @SuppressWarnings("unchecked")
    static String aclaraciones(List<Map<String, Object>> contradicciones) {
        if (contradicciones == null || contradicciones.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("ACLARACIONES SOBRE EL MATERIAL (mandan sobre el texto que sigue):\n");
        for (var c : contradicciones) {
            sb.append("- Sobre «").append(c.get("tema")).append("», el material se contradice: los datos muestran que ")
                    .append(c.get("loQueMuestranLosDatos")).append(", pero el texto afirma que ").append(c.get("loQueAfirmaElTexto")).append(". ");
            switch (String.valueOf(c.get("seEnsena"))) {
                case "DATOS", "TEXTO" -> {
                    sb.append("Enseña y evalúa esto: ").append(c.get("versionCorrecta"))
                            .append(" No presentes la otra versión como verdadera. Puedes usar la contradicción en una pregunta de Razonar ")
                            .append("(por ejemplo, si la conclusión es coherente con los datos).");
                    if (Boolean.TRUE.equals(c.get("notaDelDocente")))
                        sb.append(" Es una aclaración escrita por el docente: cuando la enseñes, preséntala como tal (por ejemplo, «Tu docente aclara que…»).");
                }
                default -> sb.append("No preguntes ni afirmes nada sobre este punto.");
            }
            sb.append('\n');
        }
        return sb.append('\n').toString();
    }

    /** Aclaraciones de los mapas vigentes de la semana. */
    @SuppressWarnings("unchecked")
    public String aclaracionesDeSemana(Long semanaId) {
        if (semanaId == null) return "";
        List<Map<String, Object>> todas = new ArrayList<>();
        for (MapaConceptual m : mapas.findBySemanaIdOrderByIdAsc(semanaId)) {
            if (!m.visibleParaAlumno()) continue;
            todas.addAll((List<Map<String, Object>>) leer(m.getContenidoJson()).getOrDefault("contradicciones", List.of()));
        }
        return aclaraciones(todas);
    }

    /** Aclaraciones del mapa de un archivo (por su id en Mongo), para la charla en vivo. */
    @SuppressWarnings("unchecked")
    public String aclaracionesDeArchivo(String mongoId) {
        if (mongoId == null || mongoId.isBlank()) return "";
        try {
            return delCurso.materialPorMongo(mongoId)
                    .flatMap(id -> mapas.findFirstByMaterialIdOrderByIdDesc(id))
                    .filter(MapaConceptual::visibleParaAlumno)
                    .map(m -> aclaraciones((List<Map<String, Object>>) leer(m.getContenidoJson()).getOrDefault("contradicciones", List.of())))
                    .orElse("");
        } catch (Exception e) {
            log.debug("[MAPA] Sin aclaraciones para {}: {}", mongoId, e.getMessage());
            return "";
        }
    }

    /**
     * La cita aparece en el material. Se tolera que el modelo cambie una tilde, un signo o un
     * espacio: basta que seis palabras seguidas de la cita estén en el texto.
     */
    static boolean citaEnMaterial(String cita, String materialNormalizado) {
        if (cita == null || cita.isBlank()) return false;
        String c = normalizar(cita);
        if (c.length() >= 12 && materialNormalizado.contains(c)) return true;
        String[] palabras = c.split(" ");
        if (palabras.length < 6) return materialNormalizado.contains(c) && c.length() >= 8;
        for (int i = 0; i + 6 <= palabras.length; i++) {
            if (materialNormalizado.contains(String.join(" ", Arrays.copyOfRange(palabras, i, i + 6)))) return true;
        }
        return false;
    }

    static String normalizar(String s) {
        return Normalizer.normalize(s == null ? "" : s.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    // ── Lo que ven el docente, el alumno y el resto del sistema ──────────────────────

    public record Vista(Long id, Long materialId, String estado, Map<String, Object> contenido, Integer nodos,
                        Integer nodosSinEvidencia, Integer seccionesCubiertas, Integer seccionesTotal) {}

    public List<Vista> paraDocente(Long semanaId) {
        return mapas.findBySemanaIdOrderByIdAsc(semanaId).stream().map(this::vista).toList();
    }

    public List<Vista> paraAlumno(Long semanaId) {
        return mapas.findBySemanaIdOrderByIdAsc(semanaId).stream().filter(MapaConceptual::visibleParaAlumno).map(this::vista).toList();
    }

    /** Nodos del mapa vigente de la semana, de una o más importancias, en el orden del material. */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> nodosDeSemana(Long semanaId, Set<String> importancias) {
        List<Map<String, Object>> salida = new ArrayList<>();
        for (MapaConceptual m : mapas.findBySemanaIdOrderByIdAsc(semanaId)) {
            if (!m.visibleParaAlumno()) continue;
            for (Object n : (List<Object>) leer(m.getContenidoJson()).getOrDefault("nodos", List.of())) {
                Map<String, Object> nodo = (Map<String, Object>) n;
                if (importancias.contains(String.valueOf(nodo.get("importancia")))) salida.add(nodo);
            }
        }
        return salida;
    }

    /**
     * El docente corrige: cambia la importancia de nodos, quita los que sobran o cambia el estado.
     * Su versión manda desde entonces; un mapa aprobado no se rehace solo.
     */
    @SuppressWarnings("unchecked")
    public Vista revisar(Long id, Map<String, String> importancias, List<String> quitar, String estado, Long docenteId) {
        MapaConceptual m = mapas.findById(id).orElseThrow(() -> new IllegalArgumentException("Mapa no encontrado"));
        Map<String, Object> c = leer(m.getContenidoJson());
        List<Map<String, Object>> nodos = (List<Map<String, Object>>) (List<?>) c.getOrDefault("nodos", new ArrayList<>());
        if (importancias != null) {
            for (var n : nodos) {
                String nueva = importancias.get(String.valueOf(n.get("id")));
                if (nueva != null && IMPORTANCIAS.contains(nueva)) {
                    n.put("importancia", nueva);
                    n.put("marcadoPorDocente", true);
                }
            }
        }
        if (quitar != null && !quitar.isEmpty()) {
            nodos.removeIf(n -> quitar.contains(String.valueOf(n.get("id"))));
            List<Map<String, Object>> rel = (List<Map<String, Object>>) (List<?>) c.getOrDefault("relaciones", new ArrayList<>());
            rel.removeIf(r -> quitar.contains(String.valueOf(r.get("desde"))) || quitar.contains(String.valueOf(r.get("hacia"))));
        }
        m.setContenidoJson(json(c));
        m.setNodos(nodos.size());
        if (estado != null) {
            if (!List.of(MapaConceptual.APROBADO, MapaConceptual.OCULTO, MapaConceptual.BORRADOR).contains(estado)) {
                throw new IllegalArgumentException("Estado no válido: " + estado);
            }
            m.setEstado(estado);
        }
        m.setRevisadoPor(docenteId);
        m.setRevisadoEn(LocalDateTime.now());
        return vista(mapas.save(m));
    }

    static final int MAX_NODOS_EDITADOS = 150, MAX_NOMBRE = 80, MAX_DEFINICION = 500, MAX_ETIQUETA = 60;
    private static final java.util.regex.Pattern ID_VALIDO = java.util.regex.Pattern.compile("[A-Za-z0-9_-]{1,40}");

    /**
     * El docente edita el mapa en la pizarra: renombra, redefine, añade o quita conceptos y flechas.
     * Su versión reemplaza a la de Aria. Los conceptos que añade no tienen cita del material y quedan
     * marcados (agregadoPorDocente) para no confundirlos con los que Aria encontró en el texto.
     */
    @SuppressWarnings("unchecked")
    public Vista editar(Long id, List<Map<String, Object>> nodos, List<Map<String, Object>> relaciones, Long docenteId) {
        MapaConceptual m = mapas.findById(id).orElseThrow(() -> new IllegalArgumentException("Mapa no encontrado"));
        Map<String, Object> c = aplicarEdicionMapa(leer(m.getContenidoJson()), nodos, relaciones);
        List<Map<String, Object>> finales = (List<Map<String, Object>>) c.get("nodos");
        m.setContenidoJson(json(c));
        m.setNodos(finales.size());
        m.setNodosSinEvidencia((int) finales.stream()
                .filter(n -> !Boolean.TRUE.equals(n.get("conEvidencia")) && !Boolean.TRUE.equals(n.get("agregadoPorDocente"))).count());
        m.setRevisadoPor(docenteId);
        m.setRevisadoEn(LocalDateTime.now());
        return vista(mapas.save(m));
    }

    /** Aplica la edición de la pizarra sobre el contenido del mapa. Lanza IllegalArgumentException si algo no es válido. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> aplicarEdicionMapa(Map<String, Object> contenido, List<Map<String, Object>> nodos, List<Map<String, Object>> relaciones) {
        Map<String, Object> c = new LinkedHashMap<>(contenido);
        Map<String, Map<String, Object>> previos = new LinkedHashMap<>();
        for (var n : (List<Map<String, Object>>) (List<?>) c.getOrDefault("nodos", List.of())) previos.put(String.valueOf(n.get("id")), n);
        Map<String, String> ids = new HashMap<>(); // id que envió la pizarra -> id guardado
        List<Map<String, Object>> finales;
        if (nodos == null) {
            finales = new ArrayList<>(previos.values());
            for (String k : previos.keySet()) ids.put(k, k);
        } else {
            if (nodos.size() > MAX_NODOS_EDITADOS) throw new IllegalArgumentException("El mapa no puede tener más de " + MAX_NODOS_EDITADOS + " conceptos.");
            finales = new ArrayList<>();
            Set<String> nombres = new HashSet<>();
            for (var e : nodos) {
                if (e == null) continue;
                String nombre = texto(e.get("nombre"));
                if (nombre.isEmpty()) throw new IllegalArgumentException("Hay un concepto sin nombre.");
                if (nombre.length() > MAX_NOMBRE) throw new IllegalArgumentException("El nombre «" + nombre.substring(0, 30) + "…» es muy largo (máximo " + MAX_NOMBRE + " caracteres).");
                if (!nombres.add(nombre.toLowerCase(Locale.ROOT))) throw new IllegalArgumentException("Hay dos conceptos llamados «" + nombre + "».");
                String definicion = texto(e.get("definicion"));
                if (definicion.length() > MAX_DEFINICION) throw new IllegalArgumentException("La definición de «" + nombre + "» es muy larga (máximo " + MAX_DEFINICION + " caracteres).");
                String enviado = e.get("id") == null ? "" : String.valueOf(e.get("id"));
                Map<String, Object> previo = previos.get(enviado);
                Map<String, Object> n;
                if (previo != null) {
                    n = new LinkedHashMap<>(previo);
                    if (!nombre.equals(previo.get("nombre")) || !definicion.equals(texto(previo.get("definicion")))) n.put("editadoPorDocente", true);
                } else {
                    String nuevoId = ID_VALIDO.matcher(enviado).matches() && !previos.containsKey(enviado) && !ids.containsValue(enviado)
                            ? enviado : "docente-" + UUID.randomUUID().toString().substring(0, 8);
                    n = new LinkedHashMap<>();
                    n.put("id", nuevoId);
                    n.put("importancia", "APOYO");
                    n.put("conEvidencia", false);
                    n.put("agregadoPorDocente", true);
                    n.put("marcadoPorDocente", true);
                }
                n.put("nombre", nombre);
                if (definicion.isEmpty()) n.remove("definicion"); else n.put("definicion", definicion);
                String importancia = e.get("importancia") == null ? null : String.valueOf(e.get("importancia"));
                if (importancia != null && IMPORTANCIAS.contains(importancia) && !importancia.equals(n.get("importancia"))) {
                    n.put("importancia", importancia);
                    n.put("marcadoPorDocente", true);
                }
                if (e.get("pos") instanceof Map<?, ?> pos && pos.get("x") instanceof Number x && pos.get("y") instanceof Number y) {
                    n.put("pos", Map.of("x", Math.round(x.doubleValue()), "y", Math.round(y.doubleValue())));
                }
                ids.put(enviado.isEmpty() ? String.valueOf(n.get("id")) : enviado, String.valueOf(n.get("id")));
                finales.add(n);
            }
        }
        Set<String> vigentes = new HashSet<>();
        for (var n : finales) vigentes.add(String.valueOf(n.get("id")));
        List<Map<String, Object>> relFinales = new ArrayList<>();
        Set<String> pares = new HashSet<>();
        List<Map<String, Object>> fuenteRel = relaciones != null ? relaciones : (List<Map<String, Object>>) (List<?>) c.getOrDefault("relaciones", List.of());
        for (var r : fuenteRel) {
            if (r == null) continue;
            String desde = ids.get(String.valueOf(r.get("desde"))), hacia = ids.get(String.valueOf(r.get("hacia")));
            if (desde == null || hacia == null || !vigentes.contains(desde) || !vigentes.contains(hacia)) {
                if (relaciones != null) throw new IllegalArgumentException("Una flecha une un concepto que ya no está en el mapa.");
                continue;
            }
            if (desde.equals(hacia)) throw new IllegalArgumentException("Una flecha no puede unir un concepto consigo mismo.");
            String etiqueta = texto(r.get("etiqueta"));
            if (etiqueta.isEmpty()) throw new IllegalArgumentException("Cada flecha necesita su frase de enlace (por ejemplo, «es un tipo de»).");
            if (etiqueta.length() > MAX_ETIQUETA) throw new IllegalArgumentException("La frase «" + etiqueta.substring(0, 25) + "…» es muy larga (máximo " + MAX_ETIQUETA + " caracteres).");
            if (!pares.add(desde + " -> " + hacia)) continue;
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("desde", desde);
            x.put("hacia", hacia);
            x.put("etiqueta", etiqueta);
            relFinales.add(x);
        }
        c.put("nodos", finales);
        c.put("relaciones", relFinales);
        c.put("nodosSinEvidencia", (int) finales.stream()
                .filter(n -> !Boolean.TRUE.equals(n.get("conEvidencia")) && !Boolean.TRUE.equals(n.get("agregadoPorDocente"))).count());
        return c;
    }

    private static String texto(Object o) {
        return o == null ? "" : String.valueOf(o).strip();
    }

    /**
     * El docente corrige con sus palabras lo que Aria enseña donde el material se contradice.
     * Devuelve true si algo cambió: entonces se rehace lo que dependía de esa versión.
     */
    @SuppressWarnings("unchecked")
    public boolean corregirVersiones(Long id, Map<String, String> versiones, Long docenteId) {
        if (versiones == null || versiones.isEmpty()) return false;
        MapaConceptual m = mapas.findById(id).orElseThrow(() -> new IllegalArgumentException("Mapa no encontrado"));
        Map<String, Object> c = leer(m.getContenidoJson());
        boolean cambio = false;
        for (var x : (List<Map<String, Object>>) (List<?>) c.getOrDefault("contradicciones", List.of())) {
            String nueva = versiones.get(String.valueOf(x.get("tema")));
            if (nueva == null || "NO_EVALUAR".equals(x.get("seEnsena"))) continue;
            nueva = nueva.strip();
            if (nueva.isEmpty()) throw new IllegalArgumentException("Lo que Aria enseña no puede quedar vacío; si prefieres, elige «No evaluar este punto».");
            if (nueva.length() > MAX_DEFINICION) throw new IllegalArgumentException("El texto es muy largo (máximo " + MAX_DEFINICION + " caracteres).");
            if (nueva.equals(x.get("versionCorrecta"))) continue;
            x.put("versionCorrecta", nueva);
            x.put("decididoPorDocente", true);
            // La escribió el docente con sus palabras: Aria la presenta como aclaración suya.
            x.put("notaDelDocente", true);
            cambio = true;
        }
        if (!cambio) return false;
        m.setContenidoJson(json(c));
        m.setRevisadoPor(docenteId);
        m.setRevisadoEn(LocalDateTime.now());
        mapas.save(m);
        return true;
    }

    /**
     * El docente cambia qué se enseña en un punto donde el material se contradice. Devuelve true si
     * algo cambió: entonces el banco, la clase y las hojas se rehacen con la nueva decisión.
     */
    @SuppressWarnings("unchecked")
    public boolean decidir(Long id, Map<String, String> decisiones, Long docenteId) {
        if (decisiones == null || decisiones.isEmpty()) return false;
        MapaConceptual m = mapas.findById(id).orElseThrow(() -> new IllegalArgumentException("Mapa no encontrado"));
        Map<String, Object> c = leer(m.getContenidoJson());
        boolean cambio = false;
        for (var x : (List<Map<String, Object>>) (List<?>) c.getOrDefault("contradicciones", List.of())) {
            String nueva = decisiones.get(String.valueOf(x.get("tema")));
            if (nueva == null || !DECISIONES.contains(nueva) || nueva.equals(x.get("seEnsena"))) continue;
            x.put("seEnsena", nueva);
            x.put("versionCorrecta", switch (nueva) {
                case "DATOS" -> String.valueOf(x.get("loQueMuestranLosDatos"));
                case "TEXTO" -> String.valueOf(x.get("loQueAfirmaElTexto"));
                default -> "";
            });
            x.put("decididoPorDocente", true);
            // Elegir los datos o el texto reemplaza la nota que hubiera escrito.
            x.remove("notaDelDocente");
            cambio = true;
        }
        if (!cambio) return false;
        m.setContenidoJson(json(c));
        m.setRevisadoPor(docenteId);
        m.setRevisadoEn(LocalDateTime.now());
        mapas.save(m);
        return true;
    }

    /** Rehace el mapa del material, aunque estuviera aprobado: lo pidió el docente. */
    public void regenerar(Long id) {
        MapaConceptual m = mapas.findById(id).orElseThrow(() -> new IllegalArgumentException("Mapa no encontrado"));
        m.setEstado(MapaConceptual.BORRADOR);
        mapas.save(m);
        programar(m.getMaterialId());
    }

    public Long materialDe(Long id) {
        return mapas.findById(id).map(MapaConceptual::getMaterialId).orElseThrow(() -> new IllegalArgumentException("Mapa no encontrado"));
    }

    public Long semanaDe(Long id) {
        return mapas.findById(id).map(MapaConceptual::getSemanaId).orElseThrow(() -> new IllegalArgumentException("Mapa no encontrado"));
    }

    public void eliminarDeMaterial(Long materialId) {
        mapas.deleteByMaterialId(materialId);
    }

    private Vista vista(MapaConceptual m) {
        return new Vista(m.getId(), m.getMaterialId(), m.getEstado(), leer(m.getContenidoJson()), m.getNodos(),
                m.getNodosSinEvidencia(), m.getSeccionesCubiertas(), m.getSeccionesTotal());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> leer(String json) {
        try {
            return mapper.readValue(json, LinkedHashMap.class);
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    private String json(Object o) {
        try {
            return mapper.writeValueAsString(o);
        } catch (Exception e) {
            throw new IllegalStateException("No se pudo guardar el mapa", e);
        }
    }

    private static <T> List<T> nulos(List<T> l) {
        return l == null ? List.of() : l;
    }
}
