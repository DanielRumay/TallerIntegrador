package com.example.tallerintegrador.service.repaso;

import com.example.tallerintegrador.agents.repaso.RedactorHojaRepaso;
import com.example.tallerintegrador.agents.repaso.VerificadorHojaRepaso;
import com.example.tallerintegrador.entidades.postgres.Grado;
import com.example.tallerintegrador.entidades.postgres.HojaRepaso;
import com.example.tallerintegrador.entidades.postgres.Material;
import com.example.tallerintegrador.entidades.postgres.Rol;
import com.example.tallerintegrador.entidades.postgres.Usuario;
import com.example.tallerintegrador.repository.GradoRepository;
import com.example.tallerintegrador.repository.HojaRepasoRepository;
import com.example.tallerintegrador.repository.MaterialRepository;
import com.example.tallerintegrador.repository.MatriculaRepository;
import com.example.tallerintegrador.service.academico.ArchivoService;
import com.example.tallerintegrador.service.academico.CuracionTemasService;
import com.example.tallerintegrador.service.ia.MarcoCneb;
import com.example.tallerintegrador.service.ia.PerfilAudiencia;
import com.example.tallerintegrador.service.metricas.MetricasEstandarizadasService;
import com.example.tallerintegrador.service.rag.RagRetrieverService;
import com.example.tallerintegrador.service.util.NormalizadorConcepto;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

/**
 * Hojas de repaso por tema y por grado, escritas por Aria a partir del material del docente.
 *
 * CUÁNDO SE GENERAN. En segundo plano, al subir el material, para cada grado con alumnos
 * matriculados en el curso. Si un alumno entra antes de que estén, se piden en ese momento.
 * Va en la fila de TrabajoDeFondo, detrás del mapa conceptual: no compite con las charlas.
 *
 * CÓMO SE CONTROLAN. Cada hoja se escribe solo con fragmentos del material y pasa por un
 * verificador. Si no lo pasa, se reescribe una vez con los problemas encontrados; si sigue sin
 * pasar, queda en BORRADOR y solo la ve el docente, con las observaciones. El docente puede
 * editar, aprobar u ocultar cualquier hoja.
 *
 * EL PUENTE A TEMAS DIFÍCILES. Si el tema supera lo esperado para el grado, la hoja trae una
 * ruta de ideas previas y una analogía que declara su límite (ver RedactorHojaRepaso).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HojaRepasoService {

    private final HojaRepasoRepository hojas;
    private final MaterialRepository materiales;
    private final MaterialDelCurso delCurso;
    private final TrabajoDeFondo fondo;
    private final ArchivoService archivoService;
    private final CuracionTemasService curacionTemas;
    private final RagRetrieverService rag;
    private final RedactorHojaRepaso redactor;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @org.springframework.beans.factory.annotation.Qualifier("redactorHojaRepasoExperto")
    private RedactorHojaRepaso redactorExperto;
    private final VerificadorHojaRepaso verificador;
    private final MetricasEstandarizadasService metricas;
    private final ObjectMapper mapper = new ObjectMapper();

    @Value("${app.hojas.habilitado:true}")
    private boolean habilitado;

    /** Temas por material: los primeros del documento, que suelen ser los centrales. */
    @Value("${app.hojas.max-temas:6}")
    private int maxTemas;

    static final int MAX_MATERIAL = 12_000;
    static final String TEMA_GLOBAL = "Resumen general";

    /** Lo que hace falta del material, leído dentro de una transacción. */
    public record Origen(Long materialId, String mongoId, Long semanaId, String curso, Long cursoId, Long gradoCurso) {
        static Origen de(MaterialDelCurso.Origen o) {
            return o == null ? null : new Origen(o.materialId(), o.mongoId(), o.semanaId(), o.curso(), o.cursoId(), o.gradoCurso());
        }
    }

    // ── Programación en segundo plano ────────────────────────────────────────────────

    /** Al subir un material: una tanda por cada grado matriculado en el curso. */
    public void programar(Long materialId) {
        if (!habilitado || materialId == null) return;
        MaterialDelCurso.Origen base = delCurso.origen(materialId);
        if (base == null) return;
        Origen o = Origen.de(base);
        for (Long gradoId : delCurso.gradosDe(base)) programar(o, gradoId);
    }

    /** Rehace todas las hojas del material, no solo las que faltan (cambió lo que se enseña). */
    public void rehacer(Long materialId) {
        if (!habilitado || materialId == null) return;
        MaterialDelCurso.Origen base = delCurso.origen(materialId);
        if (base == null) return;
        Origen o = Origen.de(base);
        // Se borran al empezar a rehacerlas, no antes: mientras esperan turno, siguen las anteriores.
        fondo.encolar("hojas-rehacer:" + materialId, () -> {
            eliminarDeMaterial(materialId);
            for (Long gradoId : delCurso.gradosDe(base)) generarFaltantes(o, gradoId);
        });
    }

    void programar(Origen o, Long gradoId) {
        fondo.encolar(clave(o.materialId(), gradoId), () -> generarFaltantes(o, gradoId));
    }

    private static String clave(Long materialId, Long gradoId) {
        return "hojas:" + materialId + ":" + gradoId;
    }

    public boolean preparando(Long materialId, Long gradoId) {
        return fondo.pendiente(clave(materialId, gradoId));
    }

    /** Temas del material que el docente no descartó, en el orden del documento. */
    List<String> temasDe(Origen o) {
        List<String> subtemas = archivoService.obtenerSubtemas(o.mongoId());
        if (subtemas == null) return List.of();
        Set<String> ocultos = curacionTemas.temasOcultosDe(List.of(o.materialId()));
        return subtemas.stream()
                .filter(t -> t != null && !t.isBlank() && !ocultos.contains(NormalizadorConcepto.canonizar(t)))
                .distinct().limit(maxTemas).toList();
    }

    void generarFaltantes(Origen o, Long gradoId) {
        List<HojaRepaso> existentes = gradoId == null ? hojas.findByMaterialIdAndGradoIdIsNull(o.materialId())
                : hojas.findByMaterialIdAndGradoId(o.materialId(), gradoId);
        Set<String> hechos = existentes.stream().map(h -> NormalizadorConcepto.canonizar(h.getTema())).collect(Collectors.toSet());
        PerfilAudiencia audiencia = delCurso.audienciaDe(gradoId, o.curso());
        List<String> temas = temasDe(o);
        List<String> pendientes = new ArrayList<>();
        if (!hechos.contains(NormalizadorConcepto.canonizar(TEMA_GLOBAL))) pendientes.add(TEMA_GLOBAL);
        temas.stream().filter(t -> !hechos.contains(NormalizadorConcepto.canonizar(t))).forEach(pendientes::add);
        for (String tema : pendientes) {
            // Un tema que falla no detiene los demás; se volverá a pedir cuando un alumno entre.
            try {
                hojas.save(generar(o, gradoId, audiencia, tema, TEMA_GLOBAL.equals(tema), temas));
            } catch (Exception e) {
                log.warn("[HOJAS] No se pudo escribir '{}' para el grado {}: {}", tema, gradoId, e.getMessage());
            }
        }
        log.info("[HOJAS] Material {} · grado {} · {} temas listos", o.materialId(), gradoId, temas.size() + 1);
    }

    // ── Generación y verificación ────────────────────────────────────────────────────

    /** Escribe, verifica y, si hace falta, reescribe una vez. Nunca publica lo que no pasó. */
    HojaRepaso generar(Origen o, Long gradoId, PerfilAudiencia audiencia, String tema, boolean global, List<String> temas) {
        String material = materialPara(o.mongoId(), global ? String.join(", ", temas) : tema);
        String pedido = pedido(material, tema, global, temas, audiencia);
        RedactorHojaRepaso.Hoja hoja = redactor.redactar(pedido).content();
        VerificadorHojaRepaso.Revision revision = revisar(material, hoja, audiencia);
        int intentos = 1;
        if (!revision.aprobada()) {
            intentos++;
            // La reescritura la hace el modelo de razonamiento: el de preparación ya falló una vez.
            hoja = (redactorExperto != null ? redactorExperto : redactor).redactar(pedido + "\n\nUNA REVISIÓN ENCONTRÓ ESTOS PROBLEMAS EN TU VERSIÓN ANTERIOR. CORRÍGELOS:\n- "
                    + String.join("\n- ", revision.problemas() == null ? List.of() : revision.problemas())).content();
            revision = revisar(material, hoja, audiencia);
        }
        HojaRepaso h = new HojaRepaso();
        h.setMaterialId(o.materialId());
        h.setSemanaId(o.semanaId());
        h.setGradoId(gradoId);
        h.setTema(tema.length() > 300 ? tema.substring(0, 300) : tema);
        h.setGlobal(global);
        h.setContenidoJson(json(hoja));
        h.setEstado(revision.aprobada() ? HojaRepaso.PUBLICADA : HojaRepaso.BORRADOR);
        h.setObservaciones(revision.problemas() == null || revision.problemas().isEmpty() ? null : String.join("\n", revision.problemas()));
        h.setConPuente(hoja.temaPorEncimaDelGrado() && hoja.antesDeEmpezar() != null && !hoja.antesDeEmpezar().isEmpty());
        h.setLegibilidad(Math.round(metricas.calcularPerspicuidadSzigriszt(String.join(" ", nulos(hoja.explicacion()))) * 10) / 10.0);
        h.setIntentos(intentos);
        h.setGeneradaEn(LocalDateTime.now());
        log.info("[HOJAS] '{}' · {} · {} intento(s) · legibilidad {} · puente {}", tema, h.getEstado(), intentos, h.getLegibilidad(), h.getConPuente());
        return h;
    }

    private VerificadorHojaRepaso.Revision revisar(String material, RedactorHojaRepaso.Hoja hoja, PerfilAudiencia audiencia) {
        try {
            return verificador.revisar("ESTUDIANTE:\n" + audiencia.descripcion() + "\n\nMATERIAL:\n" + material
                    + "\n\nHOJA:\n" + json(hoja)).content();
        } catch (Exception e) {
            // Sin revisión no se publica: queda para el docente.
            return new VerificadorHojaRepaso.Revision(false, false, false, false,
                    List.of("No se pudo verificar automáticamente; revísala antes de publicarla."));
        }
    }

    static String pedido(String material, String tema, boolean global, List<String> temas, PerfilAudiencia audiencia) {
        String tarea = global
                ? "Escribe un RESUMEN GENERAL de todo el material, que recorra estos temas en orden: " + String.join("; ", temas) + "."
                : "Escribe la hoja de repaso del tema: " + tema + ".";
        return "ESTUDIANTE:\n" + audiencia.instruccion() + "\n\nTAREA:\n" + tarea + "\n\nMATERIAL:\n" + material;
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
            log.warn("[HOJAS] No se pudo recuperar el material de '{}': {}", consulta, e.getMessage());
            return "";
        }
    }

    // ── Lo que ven el alumno y el docente ───────────────────────────────────────────

    public record Vista(Long id, String tema, boolean global, String estado, boolean conPuente,
                        Map<String, Object> contenido, String observaciones, Double legibilidad, Long gradoId, String grado) {}

    public record ParaAlumno(List<Vista> hojas, boolean preparando) {}

    /** Hojas publicadas de la semana para el grado del alumno; si faltan, se piden. */
    public ParaAlumno paraAlumno(Long semanaId, Usuario alumno) {
        Long gradoId = alumno != null && alumno.getGrado() != null ? alumno.getGrado().getId() : null;
        List<HojaRepaso> todas = hojas.findBySemanaIdOrderByGlobalDescIdAsc(semanaId);
        List<Material> visibles = materiales.findBySemanaId(semanaId).stream().filter(Material::isVisible).toList();
        Set<Long> idsVisibles = visibles.stream().map(Material::getId).collect(Collectors.toSet());
        List<Vista> suyas = todas.stream().filter(h -> Objects.equals(h.getGradoId(), gradoId) && h.visibleParaAlumno()
                        && idsVisibles.contains(h.getMaterialId()))
                .map(h -> vista(h, false)).toList();
        boolean preparando = false;
        if (habilitado) {
            for (Material m : visibles) {
                boolean tiene = todas.stream().anyMatch(h -> h.getMaterialId().equals(m.getId()) && Objects.equals(h.getGradoId(), gradoId));
                if (!tiene || preparando(m.getId(), gradoId)) {
                    Origen o = Origen.de(delCurso.origen(m.getId()));
                    if (o != null) programar(o, gradoId);
                    preparando = true;
                }
            }
        }
        return new ParaAlumno(suyas, preparando);
    }

    public List<Vista> paraDocente(Long semanaId) {
        List<HojaRepaso> lista = hojas.findBySemanaIdOrderByGlobalDescIdAsc(semanaId);
        Map<Long, String> nombres = new java.util.HashMap<>();
        delCurso.grados().findAllById(lista.stream().map(HojaRepaso::getGradoId).filter(Objects::nonNull).collect(Collectors.toSet()))
                .forEach(g -> nombres.put(g.getId(), g.getNombre()));
        return lista.stream().map(h -> vista(h, true, nombres.get(h.getGradoId()))).toList();
    }

    /** El docente edita, aprueba u oculta. Su versión es la que vale desde entonces. */
    public Vista revisarComoDocente(Long hojaId, Map<String, Object> contenido, String estado, Long docenteId) {
        HojaRepaso h = hojas.findById(hojaId).orElseThrow(() -> new IllegalArgumentException("Hoja no encontrada"));
        if (contenido != null) h.setContenidoJson(json(contenido));
        if (estado != null) {
            if (!List.of(HojaRepaso.APROBADA, HojaRepaso.OCULTA, HojaRepaso.BORRADOR).contains(estado)) {
                throw new IllegalArgumentException("Estado no válido: " + estado);
            }
            h.setEstado(estado);
        }
        h.setRevisadaPor(docenteId);
        h.setRevisadaEn(LocalDateTime.now());
        return vista(hojas.save(h), true);
    }

    /** Borra las hojas no aprobadas de la semana y las vuelve a pedir. */
    public void regenerar(Long semanaId) {
        List<HojaRepaso> todas = hojas.findBySemanaIdOrderByGlobalDescIdAsc(semanaId);
        hojas.deleteAll(todas.stream().filter(h -> !HojaRepaso.APROBADA.equals(h.getEstado())).toList());
        materiales.findBySemanaId(semanaId).forEach(m -> programar(m.getId()));
    }

    public void eliminarDeMaterial(Long materialId) {
        hojas.deleteByMaterialId(materialId);
    }

    public Long semanaDe(Long hojaId) {
        return hojas.findById(hojaId).map(HojaRepaso::getSemanaId).orElseThrow(() -> new IllegalArgumentException("Hoja no encontrada"));
    }

    private Vista vista(HojaRepaso h, boolean docente) {
        return vista(h, docente, null);
    }

    @SuppressWarnings("unchecked")
    private Vista vista(HojaRepaso h, boolean docente, String grado) {
        Map<String, Object> contenido;
        try {
            contenido = mapper.readValue(h.getContenidoJson(), LinkedHashMap.class);
        } catch (Exception e) {
            contenido = Map.of();
        }
        return new Vista(h.getId(), h.getTema(), h.isGlobal(), h.getEstado(), Boolean.TRUE.equals(h.getConPuente()), contenido,
                docente ? h.getObservaciones() : null, docente ? h.getLegibilidad() : null, h.getGradoId(), grado);
    }

    private String json(Object o) {
        try {
            return mapper.writeValueAsString(o);
        } catch (Exception e) {
            throw new IllegalStateException("No se pudo serializar la hoja", e);
        }
    }

    private static List<String> nulos(List<String> l) {
        return l == null ? new ArrayList<>() : l;
    }
}
