package com.example.tallerintegrador.service.repaso;

import com.example.tallerintegrador.agents.EvaluationOrchestratorAgent;
import com.example.tallerintegrador.entidades.postgres.PreguntaBanco;
import com.example.tallerintegrador.repository.PreguntaBancoRepository;
import com.example.tallerintegrador.repository.UserRepository;
import com.example.tallerintegrador.service.analitica.PlanDeCharla;
import com.example.tallerintegrador.service.ia.PerfilAudiencia;
import com.example.tallerintegrador.service.rag.AlcanceMaterialesService;
import com.example.tallerintegrador.service.util.ReactivoOpcionMultipleGuard;
import com.example.tallerintegrador.service.util.TiposDePregunta;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.text.Normalizer;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Banco de preguntas por grado, preparado al subir el material, para la primera charla.
 *
 * POR QUÉ. Una charla en frío tarda unos 20 segundos y, si un aula entera la pide a la vez, todas
 * se generan juntas. Con el banco, la primera charla de cada alumno se arma al instante con
 * preguntas ya revisadas, elegidas al azar entre las del banco y con las alternativas mezcladas:
 * dos compañeros no reciben la misma charla. Las siguientes dependen del dominio de cada uno y se
 * generan como siempre.
 *
 * QUÉ CUBRE. Las celdas de tipo y nivel de Bloom que usa una primera charla (ver PlanDeCharla), y
 * los nodos esenciales del mapa conceptual repartidos entre las celdas, para que el banco recorra
 * todo el tema y no solo lo que encuentre la búsqueda.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BancoCharlaService {

    private final PreguntaBancoRepository banco;
    private final EvaluationOrchestratorAgent orquestador;
    private final MapaConceptualService mapas;
    private final AlcanceMaterialesService alcance;
    private final MaterialDelCurso delCurso;
    private final TrabajoDeFondo fondo;
    private final UserRepository usuarios;
    private final PlatformTransactionManager transacciones;
    private final ObjectMapper mapper = new ObjectMapper();

    @Value("${app.banco.habilitado:true}")
    private boolean habilitado;

    /** Preguntas por celda: con seis, una charla que pide tres iguales tiene de dónde variar. */
    /** Si el verificador está encendido, el banco solo guarda lo que verificó de verdad. */
    @Value("${app.verificador-reactivos.habilitado:true}")
    private boolean verificadorHabilitado = true;

    @Value("${app.banco.por-celda:6}")
    private int porCelda = 6;

    /**
     * Revisión del docente (04/12/2026): las preguntas nuevas quedan pendientes hasta que el docente
     * las apruebe, una por una o todas de una vez. Mientras tanto la charla se genera en el momento,
     * como cuando no hay banco. Apagada, las preguntas se entregan apenas pasan los filtros.
     */
    @Value("${app.banco.aprobacion-docente:true}")
    private boolean aprobacionDocente = true;

    /** Sin alumno esperando, la revisión tiene tiempo para la segunda vuelta del redactor. */
    // 60 s y no 25: en la prueba con material real dos lotes de 2.° de secundaria se quedaron sin
    // redactar por falta de tiempo. Aquí nadie espera en pantalla, y la segunda vuelta solo se pide
    // para las preguntas que la necesitan.
    // 180 s y no 60 (01/12/2026): cada llamada tiene su propio límite de 30 s con hasta 3
    // reintentos, así que una verificación lenta superaba los 60 s y el lote se guardaba sin
    // verificar y sin aviso (en C14, las 10 de Comprender quedaron sin nivel estimado).
    static final long TOPE_REVISION_MS = 180_000;

    /**
     * Rondas por celda. El verificador descarta preguntas después de generarlas, y antes nadie las
     * reponía: en la corrida C8 el banco de 2.° de secundaria quedó con 23 de 30. Cada ronda pide
     * solo las que faltan, y el número pone techo al gasto si una celda se resiste.
     * 4 y no 3 (01/12/2026): en C17 cuatro celdas quedaron con 4 o 5 de 6 tras tres rondas, entre
     * ellas la de opción múltiple de Comprender de 2.° (23 de 24 para el formato de jueces). Una
     * ronda más solo se gasta en las celdas incompletas.
     * 5 y no 4 (03/12/2026): en C29 (Comunicación) quedaron 4.° opción múltiple Aplicar en 4 de 6 y
     * detección de errores en 2 y 3 de 6 tras cuatro rondas, con 42 errores 503 de por medio.
     */
    static final int RONDAS_POR_CELDA = 5;

    /**
     * Cuántas pedir cuando faltan n. En C22 (02/12/2026) casi la mitad de cada lote se descartaba
     * (forma, Lector del alumno, repetidas) y, como cada ronda pedía solo las que faltaban, 8 de 10
     * celdas quedaron en 4 o 5 de 6 tras cuatro rondas. Una llamada trae varias preguntas, así que
     * pedir la mitad más cuesta poco; se guardan como máximo las que faltan.
     */
    static int pedidas(int faltan) {
        return faltan <= 0 ? 0 : Math.min(faltan + (faltan + 1) / 2, 9);
    }

    /**
     * Para no guardar dos preguntas que evalúan lo mismo. Cada ronda de reposición pide preguntas
     * sin saber cuáles ya existen, y en la corrida C10 dos del mismo grado preguntaban, con otras
     * palabras, que los gases de efecto invernadero retienen el calor. Se compara el significado
     * (enunciado y respuesta) con el modelo de embeddings que ya usa la búsqueda.
     */
    // Hay dos beans de embeddings (el adaptador y el que expone QdrantConfig): se pide el mismo que usa la búsqueda.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @org.springframework.beans.factory.annotation.Qualifier("embeddingModel")
    private dev.langchain4j.model.embedding.EmbeddingModel embeddings;

    /**
     * Similitud de coseno desde la que dos preguntas del mismo tipo se consideran la misma.
     * Calibrada sobre el banco de C10 (813 pares del mismo grado): la pareja repetida dio 0,869;
     * la mediana entre preguntas distintas, 0,64, y el percentil 90, 0,77.
     */
    @Value("${app.banco.umbral-repetida:0.86}")
    private double umbralRepetida = 0.86;

    /**
     * Segunda comparación: concepto y respuesta, sin el enunciado. En C17, "¿Qué mide el
     * termómetro?" y "¿Qué significado físico tiene la temperatura?" evaluaban lo mismo con la
     * misma clave, pero escritas distinto dieron 0,760 con la huella del enunciado. Medido con
     * concepto y respuesta sobre C10, C15 y C17 (343 pares del mismo grado): las dos parejas
     * repetidas dieron 0,888 y 0,932; el par distinto más alto, 0,854.
     */
    @Value("${app.banco.umbral-repetida-concepto:0.87}")
    private double umbralRepetidaConcepto = 0.87;

    /**
     * Las dos huellas de una pregunta; la del concepto es null si la pregunta no trae concepto.
     * {@code textoBase} es el fragmento que lee el alumno, o null: sirve para el tope por pasaje.
     */
    record Huella(float[] texto, float[] concepto, String textoBase) {
        Huella(float[] texto, float[] concepto) {
            this(texto, concepto, null);
        }
    }

    /**
     * Cuántas preguntas del mismo tipo y grado pueden apoyarse en el mismo pasaje. En C29
     * (03/12/2026) cuatro de opción múltiple de 2.° usaban el mismo párrafo de Cyrano y dos
     * preguntaban casi lo mismo con otras palabras; el control de repetidas no lo vio porque los
     * enunciados eran distintos. En C27 y C28 tres abiertas giraban sobre la misma estrofa.
     */
    static final int MAX_POR_PASAJE = 2;

    /** Preguntas ya guardadas cuyo texto base es, en su mayor parte, el mismo pasaje que este. */
    static long sobreElMismoPasaje(String textoBase, List<Huella> vistas) {
        if (textoBase == null || textoBase.isBlank() || vistas == null) return 0;
        return vistas.stream().filter(v -> v.textoBase() != null
                && com.example.tallerintegrador.service.util.TextoBaseGuard.mismoPasaje(textoBase, v.textoBase())).count();
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.tallerintegrador.agents.preguntas.LectorDelAlumno lector;

    /** Para la resolución final: el mismo resolvedor ciego, ahora sobre la versión que se guarda. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.tallerintegrador.agents.preguntas.ResolvedorCiego resolvedorFinal;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.tallerintegrador.service.rag.RagRetrieverService rag;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.tallerintegrador.agents.preguntas.ReparadorDeAlternativas reparador;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.tallerintegrador.agents.preguntas.RevisorCientifico revisorCientifico;

    /** Para volver a verificar una pregunta reparada. Perezoso: el control de calidad lo usa el orquestador. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @org.springframework.context.annotation.Lazy
    private com.example.tallerintegrador.service.spike.ControlDeCalidadReactivos control;

    static final int FRAGMENTOS_POR_PREGUNTA = 3;
    static final int LARGO_FRAGMENTO = 1200;

    // ── Registro de descartes y retroalimentación ───────────────────────────────────

    /**
     * Archivo donde se anota cada descarte completo, una línea JSON por pregunta (filtro, motivo y
     * la pregunta entera). Vacío, no se anota nada: es para las corridas de prueba, como evidencia.
     * Hasta C23 solo quedaban en el registro los primeros 120 caracteres del enunciado.
     */
    @Value("${app.banco.registro-descartes:}")
    private String registroDescartes = "";

    /** Motivos de descarte de la ronda en curso, para avisar al generador en la siguiente. */
    private static final ThreadLocal<List<String>> MOTIVOS_RONDA = new ThreadLocal<>();

    static final int MOTIVOS_EN_INDICACION = 6;

    /** Anota un descarte: para el generador de la siguiente ronda y, si se pidió, en el archivo. */
    void descartar(String filtro, String motivo, Map<String, Object> p) {
        List<String> motivos = MOTIVOS_RONDA.get();
        // Lo que falla por Google (sin respuesta, sin tiempo) no es un error del generador.
        boolean delGenerador = !"no respondió".equals(motivo) && !"no la revisó a tiempo".equals(motivo);
        if (motivos != null && delGenerador) motivos.add(filtro + ": " + recortar(motivo, 200));
        if (registroDescartes == null || registroDescartes.isBlank()) return;
        try {
            Map<String, Object> linea = new LinkedHashMap<>();
            linea.put("hora", LocalDateTime.now().toString());
            linea.put("filtro", filtro);
            linea.put("motivo", motivo);
            linea.put("pregunta", p);
            String json = mapper.writeValueAsString(linea) + "\n";
            synchronized (BancoCharlaService.class) {
                java.nio.file.Files.writeString(java.nio.file.Path.of(registroDescartes), json, java.nio.charset.StandardCharsets.UTF_8,
                        java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
            }
        } catch (Exception e) {
            log.warn("[BANCO] No se pudo anotar el descarte: {}", e.getMessage());
        }
    }

    /** Lo que se le dice al generador en la siguiente ronda; vacío si no hubo descartes. */
    static String indicacionesDe(List<String> motivos) {
        if (motivos == null || motivos.isEmpty()) return "";
        List<String> distintos = motivos.stream().distinct().limit(MOTIVOS_EN_INDICACION).toList();
        StringBuilder s = new StringBuilder("RETROALIMENTACIÓN DE LA RONDA ANTERIOR: estas preguntas tuyas se descartaron. "
                + "No repitas estos errores (vale para cualquier pregunta nueva):\n");
        distintos.forEach(m -> s.append("- ").append(m).append('\n'));
        return s.toString();
    }

    record Celda(String tipo, String bloom) {}

    static final List<Celda> CELDAS_PRIMARIA = List.of(new Celda(PlanDeCharla.OM, "Comprender"), new Celda(PlanDeCharla.VF, "Comprender"),
            new Celda(PlanDeCharla.OM, "Aplicar"), new Celda(PlanDeCharla.VF, "Aplicar"));
    static final List<Celda> CELDAS_SECUNDARIA = List.of(new Celda(PlanDeCharla.VF, "Comprender"), new Celda(PlanDeCharla.OM, "Comprender"),
            new Celda(PlanDeCharla.OM, "Aplicar"), new Celda(PlanDeCharla.DE, "Analizar"), new Celda(PlanDeCharla.AB, "Analizar"));

    /** Las celdas que se llenan: un tipo apagado (TiposDePregunta, hoy la detección de errores) no se genera. */
    static List<Celda> celdas(boolean primaria) {
        return (primaria ? CELDAS_PRIMARIA : CELDAS_SECUNDARIA).stream()
                .filter(c -> com.example.tallerintegrador.service.util.TiposDePregunta.activo(c.tipo())).toList();
    }

    // ── Preparación en segundo plano ─────────────────────────────────────────────────

    public void programar(Long materialId) {
        if (!habilitado || materialId == null) return;
        MaterialDelCurso.Origen o = delCurso.origen(materialId);
        if (o == null) return;
        for (Long gradoId : delCurso.gradosDe(o)) {
            fondo.encolar("banco:" + o.semanaId() + ":" + gradoId, () -> completar(o, gradoId));
        }
    }

    /** Descarta el banco de la semana y lo vuelve a llenar (cambió lo que se enseña). */
    public void rehacer(Long materialId) {
        if (!habilitado || materialId == null) return;
        MaterialDelCurso.Origen o = delCurso.origen(materialId);
        if (o == null) return;
        for (Long gradoId : delCurso.gradosDe(o)) {
            fondo.encolar("banco:" + o.semanaId() + ":" + gradoId, () -> rehacerGrado(o, gradoId));
        }
    }

    /**
     * Si no sale ninguna pregunta nueva (Gemini caído, cuota agotada), se devuelven las anteriores con su
     * estado de revisión: la semana nunca queda sin banco por un cambio del docente.
     */
    void rehacerGrado(MaterialDelCurso.Origen o, Long gradoId) {
        List<PreguntaBanco> previas = new ArrayList<>(gradoId == null
                ? banco.findBySemanaIdAndGradoIdIsNull(o.semanaId()) : banco.findBySemanaIdAndGradoId(o.semanaId(), gradoId));
        previas.forEach(banco::delete);
        int nuevas = completar(o, gradoId);
        if (nuevas == 0 && !previas.isEmpty()) {
            previas.forEach(b -> banco.save(copia(b)));
            log.warn("[BANCO] Semana {} · grado {}: no salieron preguntas nuevas; se repusieron las {} anteriores",
                    o.semanaId(), gradoId, previas.size());
        }
    }

    private static PreguntaBanco copia(PreguntaBanco b) {
        PreguntaBanco c = new PreguntaBanco();
        c.setSemanaId(b.getSemanaId());
        c.setGradoId(b.getGradoId());
        c.setTipo(b.getTipo());
        c.setBloom(b.getBloom());
        c.setNodo(b.getNodo());
        c.setPreguntaJson(b.getPreguntaJson());
        c.setGeneradaEn(b.getGeneradaEn());
        c.setEntregas(b.getEntregas());
        c.setEstado(b.getEstado());
        c.setBorradorJson(b.getBorradorJson());
        c.setRevisadaPor(b.getRevisadaPor());
        c.setRevisadaEn(b.getRevisadaEn());
        return c;
    }

    int completar(MaterialDelCurso.Origen o, Long gradoId) {
        PerfilAudiencia audiencia = delCurso.audienciaDe(gradoId, o.curso());
        boolean primaria = audiencia.esConocido() && !audiencia.secundaria();
        List<Celda> celdas = celdas(primaria);
        List<String> esenciales = mapas.nodosDeSemana(o.semanaId(), Set.of("ESENCIAL")).stream()
                .map(n -> String.valueOf(n.get("nombre"))).distinct().toList();
        String archivos = alcance.ampliarASemana(o.mongoId());
        // Todas, también las pendientes: cuentan para la meta y para no repetir.
        List<PreguntaBanco> existentes = todasDeGrado(o.semanaId(), gradoId);
        // Por tipo: una de verdadero o falso y una de opción múltiple sobre el mismo concepto no se repiten.
        Map<String, List<Huella>> vistas = new HashMap<>();
        for (PreguntaBanco b : existentes) {
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> p = mapper.readValue(b.getPreguntaJson(), LinkedHashMap.class);
                Huella v = huella(p);
                if (v != null) vistas.computeIfAbsent(b.getTipo(), t -> new ArrayList<>()).add(v);
            } catch (Exception ignorada) {
                // Una pregunta ilegible no impide seguir.
            }
        }
        int nuevas = 0;
        for (int i = 0; i < celdas.size(); i++) {
            Celda c = celdas.get(i);
            long hay = existentes.stream().filter(p -> c.tipo().equals(p.getTipo()) && c.bloom().equals(p.getBloom())).count();
            if (hay >= porCelda) continue;
            String tema = temaDeCelda(esenciales, i, celdas.size(), o.curso());
            String indicaciones = "";
            for (int ronda = 1; ronda <= RONDAS_POR_CELDA && hay < porCelda; ronda++) {
                List<String> motivos = new ArrayList<>();
                MOTIVOS_RONDA.set(motivos);
                int guardadas;
                try {
                    guardadas = generarYGuardar(o, gradoId, c, tema, archivos, (int) (porCelda - hay), audiencia,
                            vistas.computeIfAbsent(c.tipo(), t -> new ArrayList<>()), indicaciones);
                } finally {
                    MOTIVOS_RONDA.remove();
                }
                indicaciones = indicacionesDe(motivos);
                if (ronda > 1 && guardadas > 0) log.info("[BANCO] Celda {} repuesta en la ronda {}: {} preguntas más", c, ronda, guardadas);
                hay += guardadas;
                nuevas += guardadas;
            }
            if (hay < porCelda) log.warn("[BANCO] La celda {} del grado {} quedó con {} de {} tras {} rondas", c, gradoId, hay, porCelda, RONDAS_POR_CELDA);
        }
        log.info("[BANCO] Semana {} · grado {} · {} preguntas nuevas · {} nodos esenciales repartidos", o.semanaId(), gradoId, nuevas, esenciales.size());
        return nuevas;
    }

    /** Genera para una celda y guarda como máximo las que faltan (el generador pide de más por los descartes). */
    int generarYGuardar(MaterialDelCurso.Origen o, Long gradoId, Celda c, String tema, String archivos, int faltan, PerfilAudiencia audiencia) {
        return generarYGuardar(o, gradoId, c, tema, archivos, faltan, audiencia, null);
    }

    /** @param vistas huellas de las preguntas ya guardadas del grado y del mismo tipo; null para no comparar */
    int generarYGuardar(MaterialDelCurso.Origen o, Long gradoId, Celda c, String tema, String archivos, int faltan,
                        PerfilAudiencia audiencia, List<Huella> vistas) {
        return generarYGuardar(o, gradoId, c, tema, archivos, faltan, audiencia, vistas, "");
    }

    /** @param indicaciones motivos de descarte de la ronda anterior, para el generador; vacío en la primera */
    int generarYGuardar(MaterialDelCurso.Origen o, Long gradoId, Celda c, String tema, String archivos, int faltan,
                        PerfilAudiencia audiencia, List<Huella> vistas, String indicaciones) {
        int guardadas = 0;
        try {
            Map<String, Object> generado = indicaciones == null || indicaciones.isBlank()
                    ? orquestador.generarParaAudiencia(tema, archivos, c.tipo(), c.bloom(), pedidas(faltan), audiencia, TOPE_REVISION_MS)
                    : orquestador.generarParaAudiencia(tema, archivos, c.tipo(), c.bloom(), pedidas(faltan), audiencia, TOPE_REVISION_MS, indicaciones);
            for (Map<String, Object> p : revisadasPorProfesor(resueltasSinClave(seEntiendenSolas(preguntasDe(generado, c)), archivos), archivos, o == null ? null : o.curso())) {
                if (guardadas >= faltan) break;
                Huella huella = vistas == null ? null : huella(p);
                if (huella != null && repetida(huella, vistas, umbralRepetida, umbralRepetidaConcepto)) {
                    log.info("[BANCO] Pregunta descartada por repetir otra del grado: {}", recortar(String.valueOf(p.get("enunciado")), 120));
                    descartar("repetida", "evalúa lo mismo que otra pregunta ya guardada del grado; elige otro aspecto del tema", p);
                    continue;
                }
                if (huella != null && sobreElMismoPasaje(huella.textoBase(), vistas) >= MAX_POR_PASAJE) {
                    log.info("[BANCO] Pregunta descartada: ya hay {} sobre el mismo pasaje: {}", MAX_POR_PASAJE, recortar(String.valueOf(p.get("enunciado")), 120));
                    descartar("repetida", "ya hay " + MAX_POR_PASAJE + " preguntas sobre ese mismo fragmento; usa otra parte de la lectura", p);
                    continue;
                }
                PreguntaBanco b = new PreguntaBanco();
                b.setSemanaId(o.semanaId());
                b.setGradoId(gradoId);
                b.setTipo(c.tipo());
                b.setBloom(c.bloom());
                b.setNodo(p.get("concepto") == null ? null : recortar(String.valueOf(p.get("concepto")), 300));
                b.setPreguntaJson(mapper.writeValueAsString(p));
                b.setGeneradaEn(LocalDateTime.now());
                b.setEntregas(0);
                b.setEstado(aprobacionDocente ? PreguntaBanco.PENDIENTE : PreguntaBanco.APROBADA);
                banco.save(b);
                if (huella != null) vistas.add(huella);
                guardadas++;
            }
        } catch (Exception e) {
            log.warn("[BANCO] No se pudo completar la celda {} del grado {}: {}", c, gradoId, e.getMessage());
        }
        return guardadas;
    }

    /** Espera antes de reintentar una revisión que falló (por ejemplo, 503 por alta demanda). */
    static final long ESPERA_REINTENTO_MS = 5_000;

    /**
     * Una revisión que falla se reintenta una vez; si vuelve a fallar, devuelve null. En C15 el
     * lector del alumno recibió un 503 ("alta demanda") y su lote se guardó sin esa revisión.
     */
    private <T> T conReintento(String quien, java.util.function.Supplier<T> llamada) {
        for (int intento = 1; intento <= 2; intento++) {
            try {
                return llamada.get();
            } catch (RuntimeException e) {
                log.warn("[BANCO] {} no respondió (intento {} de 2): {}", quien, intento, recortar(String.valueOf(e.getMessage()), 200));
                if (intento == 1) {
                    try {
                        Thread.sleep(ESPERA_REINTENTO_MS);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return null;
                    }
                }
            }
        }
        return null;
    }

    /**
     * Las que el lector, sin el material, entiende con lo que ve el alumno. Una llamada por lote,
     * sobre la pregunta ya redactada. Si no responde tras un reintento, no se guarda nada del lote:
     * el banco repone en la ronda siguiente.
     */
    List<Map<String, Object>> seEntiendenSolas(List<Map<String, Object>> preguntas) {
        if (lector == null || preguntas.isEmpty()) return preguntas;
        var lecturas = conReintento("El lector del alumno", () -> lector.leer(listadoComoAlumno(preguntas)).content().lecturas());
        if (lecturas == null) {
            log.warn("[BANCO] Sin lector del alumno: se descartan las {} preguntas del lote", preguntas.size());
            return List.of();
        }
        for (var l : lecturas) {
            if (!l.seEntiendeSola() && l.id() >= 1 && l.id() <= preguntas.size())
                descartar("lector del alumno", "no se entiende sin la ficha: le falta " + l.falta()
                        + ". La pregunta debe traer en su texto base o enunciado todo lo que nombra", preguntas.get(l.id() - 1));
        }
        return aplicarLecturas(preguntas, lecturas);
    }

    /** Lo que dejó la resolución final: las aprobadas y las que tienen un defecto. */
    record Revision(List<Map<String, Object>> aprobadas, List<Defecto> defectos) {}

    /** Una pregunta cuya clave no es la única correcta, o no es correcta. */
    record Defecto(Map<String, Object> pregunta, int clave, List<Integer> otrasCorrectas, String motivo) {
        /** Se puede reparar si la clave es correcta y solo sobran otras alternativas correctas. */
        boolean reparable() {
            return PlanDeCharla.OM.equals(pregunta.get("tipo_pregunta")) && !otrasCorrectas.isEmpty();
        }
    }

    /**
     * Resolución final sin ver la clave, sobre la pregunta ya redactada y con los fragmentos de la
     * ficha que tratan de ella (búsqueda en los vectores por enunciado y respuesta). Cada
     * alternativa se juzga por separado. Las que tienen otras alternativas también correctas se
     * reparan una vez y vuelven a revisarse completas.
     *
     * POR QUÉ. Dentro del control de calidad el resolvedor lee la versión anterior al redactor y un
     * solo bloque de material para todo el lote; de C8 a C14 descartó 1 pregunta en unos 120
     * lotes. En C14 pasaron una cuenta mal hecha y una clave que no respondía lo preguntado; en C15,
     * una pregunta con tres alternativas correctas.
     */
    List<Map<String, Object>> resueltasSinClave(List<Map<String, Object>> preguntas, String archivos) {
        if (resolvedorFinal == null || preguntas.isEmpty()) return preguntas;
        Revision revision = resolver(preguntas, archivos);
        if (revision == null) {
            log.warn("[BANCO] Sin resolución final: se descartan las preguntas cerradas del lote");
            return preguntas.stream().filter(p -> indiceDeLaClave(p) == 0).toList();
        }
        List<Map<String, Object>> salida = new ArrayList<>(revision.aprobadas());
        for (Defecto d : revision.defectos()) {
            if (!d.reparable()) continue;
            Map<String, Object> reparada = reparar(d, archivos);
            if (reparada != null) salida.add(reparada);
        }
        return salida;
    }

    /**
     * Última revisión de las de opción múltiple: un profesor de ciencias, una pregunta por
     * llamada, sin clave ni material (ver RevisorCientifico). Se guarda solo lo que aprueba; si no
     * responde tras un reintento, la pregunta tampoco se guarda y la celda se repone.
     */
    List<Map<String, Object>> revisadasPorProfesor(List<Map<String, Object>> preguntas) {
        return revisadasPorProfesor(preguntas, null);
    }

    /**
     * @param archivos para buscar los fragmentos de la ficha que se le muestran al revisor; null sin ellos.
     *
     * Tres cambios tras C23 (02/12/2026):
     * 1. El revisor ve fragmentos de la ficha, buscados solo con el enunciado (no con la clave). En
     *    C23 las dos fallas que quedaron contradecían la ficha (7 registros en su tabla; los ejes de
     *    su gráfico) y el revisor, sin material, no podía verlo.
     * 2. Segunda opinión al rechazar: otro revisor comprueba la objeción y la pregunta se salva solo
     *    si la refuta. En C23 se descartó una buena (la "caída de la canica" sí es lo que mide la
     *    ficha). No basta con que el segundo apruebe a ciegas: así se colaría una grave cada vez que
     *    el segundo se equivoque.
     * 3. Detección de errores: con las correcciones aplicadas, la oración debe quedar verdadera.
     *    En C22, tres quedaban falsas o marcaban como error algo cierto.
     */
    List<Map<String, Object>> revisadasPorProfesor(List<Map<String, Object>> preguntas, String archivos) {
        return revisadasPorProfesor(preguntas, archivos, null);
    }

    /**
     * El papel del revisor según el área del material. Hasta C24 era siempre "profesor de
     * ciencias", porque todas las corridas fueron con fichas de Ciencia y Tecnología; en
     * Comunicación lo correcto no es lo que dice la ciencia sino lo que sostiene el texto.
     */
    static String papelDelArea(String curso) {
        String c = curso == null ? "" : Normalizer.normalize(curso.toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        if (c.matches(".*(comunicacion|lenguaje|castellano|lectura|literatura|lengua).*"))
            return "PAPEL: profesor de Comunicación. Juzga SOLO con lo que dice el texto: ¿la inferencia se sostiene en la "
                    + "lectura? ¿hay una sola interpretación defendible? No uses conocimiento de fuera del texto para dar por "
                    + "correcta o incorrecta una alternativa.\n";
        if (c.matches(".*matemat.*"))
            return "PAPEL: profesor de Matemática. Resuelve tú mismo el problema: ¿el cálculo o el razonamiento da exactamente "
                    + "esa respuesta con los datos dados?\n";
        if (c.matches(".*(social|historia|ciudadan|geograf|economi).*"))
            return "PAPEL: profesor de Ciencias Sociales. ¿El hecho, la fecha o la causa es correcta y se sostiene en la fuente?\n";
        if (c.matches(".*(ciencia|tecnolog|biolog|fisic|quimic).*"))
            return "PAPEL: profesor de Ciencia y Tecnología. ¿La alternativa es correcta con la ciencia escolar? Acepta el "
                    + "experimento de la ficha tal como está.\n";
        return "PAPEL: profesor del área de la ficha. Juzga con la ficha y el conocimiento escolar de esa área.\n";
    }

    List<Map<String, Object>> revisadasPorProfesor(List<Map<String, Object>> preguntas, String archivos, String curso) {
        if (revisorCientifico == null || preguntas.isEmpty()) return preguntas;
        String papel = papelDelArea(curso);
        List<Map<String, Object>> salida = new ArrayList<>();
        int revisadas = 0, aprobadas = 0, rescatadas = 0;
        for (Map<String, Object> p : preguntas) {
            String tipo = String.valueOf(p.get("tipo_pregunta"));
            String enunciado = recortar(String.valueOf(p.get("enunciado")), 120);
            String paraRevisor;
            int clave;
            if (PlanDeCharla.DE.equals(tipo)) {
                String corregida = corregida(p);
                if (corregida == null) {
                    log.info("[BANCO] Pregunta descartada: sus errores no aparecen tal cual en el enunciado o no tienen corrección: {}", enunciado);
                    descartar("detección de errores", "cada error debe aparecer igual en el enunciado y tener su corrección", p);
                    continue;
                }
                paraRevisor = papel + conFragmentos(oracionParaProfesor(corregida), p, archivos);
                clave = 1;
            } else if (PlanDeCharla.OM.equals(tipo) && indiceDeLaClave(p) > 0) {
                paraRevisor = papel + conFragmentos(comoParaProfesor(p), p, archivos);
                clave = indiceDeLaClave(p);
            } else {
                salida.add(p);
                continue;
            }
            revisadas++;
            var revision = conReintento("El revisor científico", () -> revisorCientifico.revisar(paraRevisor).content());
            if (revision == null) {
                log.warn("[BANCO] Pregunta descartada: el revisor científico no respondió: {}", enunciado);
                descartar("revisor científico", "no respondió", p);
                continue;
            }
            if (revision.aprueba(clave)) {
                salida.add(p);
                aprobadas++;
                continue;
            }
            String objecion = "marcó como correctas " + revision.correctas() + (revision.problema() == null ? "" : ". " + revision.problema());
            var segunda = conReintento("La segunda opinión", () -> revisorCientifico.revisar(paraRevisor
                    + "\nOBSERVACIÓN DE OTRO PROFESOR: " + objecion
                    + "\nComprueba esa observación con el texto y los fragmentos de la ficha. Si es correcta, mantenla en `problema`."
                    + " Si es un error del otro profesor, juzga la pregunta tú mismo.").content());
            if (segunda != null && segunda.aprueba(clave)) {
                log.info("[BANCO] Pregunta rescatada por la segunda opinión (la objeción no se sostuvo: {}): {}", recortar(objecion, 200), enunciado);
                salida.add(p);
                aprobadas++;
                rescatadas++;
                continue;
            }
            log.info("[BANCO] Pregunta descartada por el revisor científico: clave {}, correctas {} (única: {}). {} | {}",
                    clave, revision.correctas(), revision.unicaDefendible(), revision.problema(), enunciado);
            descartar("revisor científico", PlanDeCharla.DE.equals(tipo)
                    ? "con las correcciones aplicadas la oración no queda verdadera: " + revision.problema()
                    : objecion, p);
        }
        if (revisadas > 0) log.info("[BANCO] Revisor científico: {} aprobadas de {} ({} por la segunda opinión)", aprobadas, revisadas, rescatadas);
        return salida;
    }

    /** Texto base, enunciado y alternativas numeradas: lo que ve el alumno, sin la clave. */
    static String comoParaProfesor(Map<String, Object> p) {
        StringBuilder s = new StringBuilder();
        Object base = p.get(com.example.tallerintegrador.service.util.TextoBaseGuard.CAMPO);
        if (base instanceof String t && !t.isBlank()) s.append("TEXTO BASE: ").append(t).append('\n');
        s.append("ENUNCIADO: ").append(p.get("enunciado")).append('\n');
        List<?> ops = (List<?>) p.get("opciones_o_respuesta");
        for (int k = 0; k < ops.size(); k++) s.append(k + 1).append(". ").append(sinEtiqueta(String.valueOf(ops.get(k)))).append('\n');
        return s.toString();
    }

    /** La oración de detección de errores, ya corregida, como pregunta de sí o no (la clave es la 1). */
    static String oracionParaProfesor(String corregida) {
        // "Afirma algo falso" y no "es correcta": en C24 se rechazaban oraciones verdaderas por omitir
        // detalles ("no dice que la plastilina también sella el termómetro").
        return "ENUNCIADO: ¿Esta afirmación dice algo FALSO según la ficha y el conocimiento escolar del área? "
                + "Lo que omite no cuenta. «" + corregida + "»\n"
                + "1. No, todo lo que afirma es verdadero.\n2. Sí, afirma algo falso.\n";
    }

    /**
     * El enunciado con cada error reemplazado por su corrección, en orden; null si algún error no
     * aparece tal cual o no tiene corrección (el alumno no podría marcarlo).
     */
    static String corregida(Map<String, Object> p) {
        separarErroresMezclados(p);
        if (!(p.get("opciones_o_respuesta") instanceof List<?> errores) || errores.isEmpty()) return null;
        String[] correcciones = String.valueOf(p.get("respuesta_correcta")).split("\\|");
        if (correcciones.length != errores.size()) return null;
        String texto = String.valueOf(p.get("enunciado"));
        for (int k = 0; k < errores.size(); k++) {
            String error = String.valueOf(errores.get(k)).strip();
            String correccion = correcciones[k].strip();
            int i = texto.indexOf(error);
            if (error.isEmpty() || correccion.isEmpty() || i < 0) return null;
            texto = texto.substring(0, i) + correccion + texto.substring(i + error.length());
        }
        return texto;
    }

    /**
     * C25: el modelo a veces pone en la lista de errores dos elementos, "error1 | error2" y
     * "corrección1 | corrección2", en vez de una palabra por elemento. Si es así y cuadran, se
     * separan: los errores quedan en la lista y las correcciones en la respuesta.
     */
    static void separarErroresMezclados(Map<String, Object> p) {
        if (!(p.get("opciones_o_respuesta") instanceof List<?> l) || l.size() != 2) return;
        String a = String.valueOf(l.get(0)), b = String.valueOf(l.get(1));
        if (!a.contains("|") || !b.contains("|")) return;
        String[] errores = a.split("\\|"), correcciones = b.split("\\|");
        if (errores.length != correcciones.length) return;
        p.put("opciones_o_respuesta", Arrays.stream(errores).map(String::strip).toList());
        p.put("respuesta_correcta", String.join(" | ", Arrays.stream(correcciones).map(String::strip).toList()));
    }

    /** Agrega los fragmentos de la ficha, buscados solo con el enunciado y el concepto: sin pistas de la clave. */
    private String conFragmentos(String paraRevisor, Map<String, Object> p, String archivos) {
        if (archivos == null) return paraRevisor;
        String salida = paraRevisor;
        if (rag != null) {
            String fragmentos = fragmentos(p.get("enunciado") + " " + Objects.toString(p.get("concepto"), ""), archivos);
            if (!fragmentos.equals("(sin fragmentos)"))
                salida = "FRAGMENTOS DE LA FICHA (de donde salió la pregunta):\n" + fragmentos + "\n\n" + salida;
        }
        // C25 1763: la ficha de 2.° dibuja el gráfico con los ejes al revés; el mapa conceptual ya
        // registra esas contradicciones y qué versión se enseña, pero solo las veía el generador.
        String aclaraciones = aclaracionesDe(archivos);
        return aclaraciones.isBlank() ? salida : aclaraciones + "\n" + salida;
    }

    private String aclaracionesDe(String archivos) {
        if (mapas == null || archivos == null) return "";
        StringBuilder sb = new StringBuilder();
        for (String id : archivos.split("[,;\\s]+")) {
            if (id.isBlank()) continue;
            try {
                String a = mapas.aclaracionesDeArchivo(id);
                if (a != null && !a.isBlank() && sb.indexOf(a) < 0) sb.append(a);
            } catch (RuntimeException e) {
                log.debug("[BANCO] Sin aclaraciones para {}: {}", id, e.getMessage());
            }
        }
        return sb.toString();
    }

    /** null si el resolvedor no respondió tras un reintento. */
    private Revision resolver(List<Map<String, Object>> preguntas, String archivos) {
        Map<Integer, Integer> claves = new LinkedHashMap<>();
        for (int i = 0; i < preguntas.size(); i++) {
            int k = indiceDeLaClave(preguntas.get(i));
            if (k > 0) claves.put(i + 1, k);
        }
        if (claves.isEmpty()) return new Revision(preguntas, List.of());
        StringBuilder s = new StringBuilder("MATERIAL: debajo de cada pregunta van los FRAGMENTOS DE LA FICHA que tratan su tema.\n\nPREGUNTAS:\n\n");
        for (int id : claves.keySet()) {
            Map<String, Object> p = preguntas.get(id - 1);
            s.append("[id ").append(id).append("]\nFRAGMENTOS DE LA FICHA:\n").append(fragmentosPara(p, archivos)).append('\n');
            Object base = p.get(com.example.tallerintegrador.service.util.TextoBaseGuard.CAMPO);
            if (base instanceof String t && !t.isBlank()) {
                // C29 1941: con los fragmentos de la ficha a la vista, coincidió con una clave que el
                // texto base no dice. En una pregunta de lectura, el texto base es la única fuente.
                if (com.example.tallerintegrador.service.util.TextoBaseGuard.mencionaLectura(p))
                    s.append("PREGUNTA DE LECTURA (responde solo con su texto base)\n");
                s.append("TEXTO BASE: ").append(t).append('\n');
            }
            s.append("ENUNCIADO: ").append(p.get("enunciado")).append('\n');
            List<?> ops = (List<?>) p.get("opciones_o_respuesta");
            for (int k = 0; k < ops.size(); k++) s.append("  ").append(k + 1).append(". ").append(sinEtiqueta(String.valueOf(ops.get(k)))).append('\n');
            s.append('\n');
        }
        var resoluciones = conReintento("La resolución final", () -> resolvedorFinal.resolver(s.toString()).content().resoluciones());
        if (resoluciones == null) return null;
        log.info("[BANCO] Resolución final: {} resoluciones para {} preguntas cerradas", resoluciones.size(), claves.size());
        return revisarResoluciones(preguntas, claves, resoluciones);
    }

    /**
     * Repara una vez las alternativas que sobran y vuelve a revisar todo: reglas, lector del
     * alumno, verificador y resolución final. Si algo falla, la pregunta se descarta.
     */
    private Map<String, Object> reparar(Defecto d, String archivos) {
        if (reparador == null || control == null) return null;
        Map<String, Object> p = d.pregunta();
        List<String> textos = ((List<?>) p.get("opciones_o_respuesta")).stream().map(o -> sinEtiqueta(String.valueOf(o))).toList();
        StringBuilder pedido = new StringBuilder("ENUNCIADO: ").append(p.get("enunciado")).append("\nALTERNATIVAS:\n");
        for (int k = 0; k < textos.size(); k++) pedido.append("  ").append(k + 1).append(". ").append(textos.get(k)).append('\n');
        pedido.append("RESPUESTA CORRECTA: la ").append(d.clave()).append(" (no la cambies)\n")
                .append("TAMBIÉN CORRECTAS SEGÚN EL REVISOR (reescríbelas): ").append(d.otrasCorrectas()).append('\n')
                .append("MOTIVO DEL REVISOR: ").append(d.motivo()).append('\n');
        var reescrito = conReintento("El reparador de alternativas", () -> reparador.reparar(pedido.toString()).content());
        Map<String, Object> reparada = reescrito == null ? null : aplicarReparacion(p, reescrito, d.clave(), d.otrasCorrectas());
        String enunciado = recortar(String.valueOf(p.get("enunciado")), 120);
        if (reparada == null) {
            log.info("[REPARACION] Sin reparación válida (cambió lo que no debía o no respondió): {}", enunciado);
            return null;
        }
        boolean pasa = ReactivoOpcionMultipleGuard.revisar(reparada).valido()
                && !com.example.tallerintegrador.service.util.TextoBaseGuard.remiteSinMostrar(reparada)
                && com.example.tallerintegrador.service.util.ReactivoFormaGuard.motivoDeRechazo(reparada) == null
                && !seEntiendenSolas(List.of(reparada)).isEmpty()
                && control.verificarReparada(reparada, fragmentosPara(reparada, archivos), PlanDeCharla.OM);
        if (pasa) {
            Revision otra = resolver(List.of(reparada), archivos);
            pasa = otra != null && otra.aprobadas().size() == 1;
        }
        log.info("[REPARACION] Pregunta reparada {}: {} | {}", pasa ? "y aprobada" : "pero rechazada al revisarla de nuevo",
                reparada.get("reparacion"), enunciado);
        return pasa ? reparada : null;
    }

    /**
     * La versión reparada, o null si el reparador cambió lo que no debía: el número de
     * alternativas, el texto de la correcta o las que no le tocaba reescribir, o si dejó igual
     * alguna de las que debía reescribir.
     */
    static Map<String, Object> aplicarReparacion(Map<String, Object> original,
                                                com.example.tallerintegrador.agents.preguntas.ReactivoReescrito reescrito,
                                                int clave, List<Integer> aReescribir) {
        List<String> antes = ((List<?>) original.get("opciones_o_respuesta")).stream().map(o -> sinEtiqueta(String.valueOf(o))).toList();
        List<String> despues = reescrito.opciones() == null ? List.of() : reescrito.opciones().stream().map(o -> sinEtiqueta(String.valueOf(o))).toList();
        if (despues.size() != antes.size() || aReescribir.contains(clave)) return null;
        for (int k = 1; k <= antes.size(); k++) {
            boolean igual = normal(antes.get(k - 1)).equals(normal(despues.get(k - 1)));
            if (aReescribir.contains(k) ? igual : !igual) return null;
        }
        Map<String, Object> copia = new LinkedHashMap<>(original);
        List<String> etiquetadas = new ArrayList<>();
        for (int k = 0; k < despues.size(); k++) etiquetadas.add((char) ('A' + k) + ") " + despues.get(k));
        copia.put("opciones_o_respuesta", etiquetadas);
        copia.put("respuesta_correcta", etiquetadas.get(clave - 1));
        copia.remove(com.example.tallerintegrador.service.spike.ControlDeCalidadReactivos.VERIFICADO);
        copia.put("reparada", true);
        copia.put("reparacion", reescrito.cambios());
        return copia;
    }

    private String fragmentosPara(Map<String, Object> p, String archivos) {
        return fragmentos(p.get("enunciado") + " " + sinEtiqueta(String.valueOf(p.get("respuesta_correcta"))), archivos);
    }

    private String fragmentos(String consulta, String archivos) {
        if (rag == null || archivos == null || archivos.isBlank()) return "(sin fragmentos)";
        try {
            List<String> textos = rag.recuperar(consulta, archivos).stream().filter(c -> !c.esResumen())
                    .limit(FRAGMENTOS_POR_PREGUNTA).map(c -> recortar(c.texto(), LARGO_FRAGMENTO)).toList();
            return textos.isEmpty() ? "(sin fragmentos)" : String.join("\n---\n", textos);
        } catch (RuntimeException e) {
            log.warn("[BANCO] Sin fragmentos para la resolución final: {}", e.getMessage());
            return "(sin fragmentos)";
        }
    }

    /**
     * Descarta solo las preguntas MENOS exigentes que lo pedido (se pidió Aplicar y basta con
     * Conocer). Las que el verificador estima más exigentes se conservan.
     *
     * POR QUÉ. Con el nivel estimado ya obligatorio, en C16 el verificador estimó un dominio más
     * alto en 42 de 47 desajustes (Conocer o Aplicar estimados como Razonar) y descartar por
     * cualquier diferencia dejó la celda de opción múltiple de Aplicar de 2.° en 0 de 6. Esa
     * tendencia a sobrestimar no garantiza que la pregunta sea más difícil; una pregunta más
     * fácil de lo pedido, en cambio, sí incumple lo que dice la etiqueta. Solo en opción múltiple
     * y verdadero o falso; sin estimación no se descarta.
     */
    static boolean nivelNoCoincide(Map<String, Object> p) {
        String tipo = String.valueOf(p.get("tipo_pregunta"));
        if (!PlanDeCharla.OM.equals(tipo) && !PlanDeCharla.VF.equals(tipo)) return false;
        var pedido = com.example.tallerintegrador.service.ia.DominioCognitivo.de(p.get("dominio_cognitivo") instanceof String s ? s : null);
        var estimado = com.example.tallerintegrador.service.ia.DominioCognitivo.de(p.get("dominio_estimado") instanceof String s ? s : null);
        return pedido != null && estimado != null && estimado.ordinal() < pedido.ordinal();
    }

    static boolean sinVerificar(Map<String, Object> p) {
        return !Boolean.TRUE.equals(p.get(com.example.tallerintegrador.service.spike.ControlDeCalidadReactivos.VERIFICADO));
    }

    /** Posición de la clave entre las alternativas, desde 1; 0 si no es cerrada o no se encuentra. */
    static int indiceDeLaClave(Map<String, Object> p) {
        String tipo = String.valueOf(p.get("tipo_pregunta"));
        if (!PlanDeCharla.OM.equals(tipo) && !PlanDeCharla.VF.equals(tipo)) return 0;
        if (!(p.get("opciones_o_respuesta") instanceof List<?> ops) || ops.size() < 2) return 0;
        String clave = normal(sinEtiqueta(String.valueOf(p.get("respuesta_correcta"))));
        for (int i = 0; i < ops.size(); i++) if (normal(sinEtiqueta(String.valueOf(ops.get(i)))).equals(clave)) return i + 1;
        return 0;
    }

    static List<Map<String, Object>> aplicarResoluciones(List<Map<String, Object>> preguntas, Map<Integer, Integer> claves,
                                                         List<com.example.tallerintegrador.agents.preguntas.ResolvedorCiego.Resolucion> resoluciones) {
        return revisarResoluciones(preguntas, claves, resoluciones).aprobadas();
    }

    static Revision revisarResoluciones(List<Map<String, Object>> preguntas, Map<Integer, Integer> claves,
                                        List<com.example.tallerintegrador.agents.preguntas.ResolvedorCiego.Resolucion> resoluciones) {
        Map<Integer, Defecto> defectos = new LinkedHashMap<>();
        for (var r : resoluciones) {
            Integer clave = claves.get(r.id());
            if (clave == null || r.id() < 1 || r.id() > preguntas.size()) continue;
            if (r.discrepaCon(clave)) {
                defectos.put(r.id(), new Defecto(preguntas.get(r.id() - 1), clave, r.otrasCorrectas(clave), r.motivo()));
                log.info("[BANCO] Resolución final en desacuerdo: clave {}, resuelta {}, correctas {} (única: {}). {} | {}",
                        clave, r.eleccion(), r.correctas(), r.unicaDefendible(), r.motivo(),
                        recortar(String.valueOf(preguntas.get(r.id() - 1).get("enunciado")), 120));
            }
        }
        List<Map<String, Object>> aprobadas = new ArrayList<>();
        for (int i = 0; i < preguntas.size(); i++) if (!defectos.containsKey(i + 1)) aprobadas.add(preguntas.get(i));
        return new Revision(aprobadas, new ArrayList<>(defectos.values()));
    }

    /** Texto base, enunciado y alternativas: nada de clave, explicación ni material. */
    static String listadoComoAlumno(List<Map<String, Object>> preguntas) {
        StringBuilder s = new StringBuilder("PREGUNTAS (tal como las ve el estudiante):\n\n");
        for (int i = 0; i < preguntas.size(); i++) {
            Map<String, Object> p = preguntas.get(i);
            s.append("[id ").append(i + 1).append("]\n");
            Object base = p.get(com.example.tallerintegrador.service.util.TextoBaseGuard.CAMPO);
            if (base instanceof String t && !t.isBlank()) s.append("TEXTO BASE: ").append(t).append('\n');
            s.append("ENUNCIADO: ").append(p.get("enunciado")).append('\n');
            if (!PlanDeCharla.AB.equals(p.get("tipo_pregunta")) && !"DETECCION_ERRORES".equals(p.get("tipo_pregunta"))
                    && p.get("opciones_o_respuesta") instanceof List<?> ops) {
                for (Object o : ops) s.append("  - ").append(sinEtiqueta(String.valueOf(o))).append('\n');
            }
            s.append('\n');
        }
        return s.toString();
    }

    static List<Map<String, Object>> aplicarLecturas(List<Map<String, Object>> preguntas,
                                                     List<com.example.tallerintegrador.agents.preguntas.LectorDelAlumno.Lectura> lecturas) {
        Set<Integer> noSeEntienden = new HashSet<>();
        for (var l : lecturas) {
            if (!l.seEntiendeSola()) {
                noSeEntienden.add(l.id());
                if (l.id() >= 1 && l.id() <= preguntas.size()) {
                    log.info("[BANCO] Pregunta descartada: no se entiende sin la ficha ({}): {}", l.falta(),
                            recortar(String.valueOf(preguntas.get(l.id() - 1).get("enunciado")), 120));
                }
            }
        }
        List<Map<String, Object>> salida = new ArrayList<>();
        for (int i = 0; i < preguntas.size(); i++) if (!noSeEntienden.contains(i + 1)) salida.add(preguntas.get(i));
        return salida;
    }

    /**
     * Embeddings de enunciado y respuesta, y de concepto y respuesta; null si no hay modelo o
     * falla (entonces no se compara). Si solo falla la del concepto, se compara con la otra.
     */
    private Huella huella(Map<String, Object> p) {
        if (embeddings == null) return null;
        String respuesta = "\nRespuesta: " + sinEtiqueta(String.valueOf(p.get("respuesta_correcta")));
        float[] texto;
        try {
            texto = embeddings.embed(p.get("enunciado") + respuesta).content().vector();
        } catch (RuntimeException e) {
            log.warn("[BANCO] Sin huella para comparar repetidas: {}", e.getMessage());
            return null;
        }
        float[] concepto = null;
        Object c = p.get("concepto");
        if (c instanceof String s && !s.isBlank()) {
            try {
                concepto = embeddings.embed(s + respuesta).content().vector();
            } catch (RuntimeException e) {
                log.warn("[BANCO] Sin huella de concepto: {}", e.getMessage());
            }
        }
        Object base = p.get(com.example.tallerintegrador.service.util.TextoBaseGuard.CAMPO);
        return new Huella(texto, concepto, base instanceof String t && !t.isBlank() ? t : null);
    }

    static boolean repetida(float[] nueva, List<float[]> vistas, double umbral) {
        for (float[] v : vistas) if (coseno(nueva, v) >= umbral) return true;
        return false;
    }

    /** Repetida si se parece por el enunciado o por el concepto y la respuesta. */
    static boolean repetida(Huella nueva, List<Huella> vistas, double umbralTexto, double umbralConcepto) {
        for (Huella v : vistas) {
            if (coseno(nueva.texto(), v.texto()) >= umbralTexto) return true;
            if (nueva.concepto() != null && v.concepto() != null && coseno(nueva.concepto(), v.concepto()) >= umbralConcepto) return true;
        }
        return false;
    }

    static double coseno(float[] a, float[] b) {
        if (a.length != b.length) return 0;
        double punto = 0, na = 0, nb = 0;
        for (int i = 0; i < a.length; i++) {
            punto += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        return na == 0 || nb == 0 ? 0 : punto / (Math.sqrt(na) * Math.sqrt(nb));
    }

    /** Cada celda recibe su tajada de los nodos esenciales, para que el banco cubra todo el mapa. */
    static String temaDeCelda(List<String> esenciales, int celda, int celdas, String porDefecto) {
        if (esenciales.isEmpty()) return porDefecto == null || porDefecto.isBlank() ? "conceptos principales" : porDefecto;
        int tam = (int) Math.ceil(esenciales.size() / (double) celdas);
        int desde = Math.min(esenciales.size(), celda * tam);
        List<String> tajada = esenciales.subList(desde, Math.min(esenciales.size(), desde + tam));
        return String.join(", ", tajada.isEmpty() ? esenciales : tajada);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> preguntasDe(Map<String, Object> generado, Celda c) {
        Object json = generado.get("preguntas_json");
        Object lista = json instanceof Map<?, ?> m ? m.get("preguntas") : json;
        List<Map<String, Object>> salida = new ArrayList<>();
        if (!(lista instanceof List<?> items)) return salida;
        for (Object item : items) {
            if (!(item instanceof Map<?, ?> crudo)) continue;
            Map<String, Object> p = new LinkedHashMap<>((Map<String, Object>) crudo);
            p.put("tipo_pregunta", c.tipo());
            p.put("nivel_bloom", c.bloom());
            if (PlanDeCharla.OM.equals(c.tipo())) {
                var formato = ReactivoOpcionMultipleGuard.revisar(p);
                if (!formato.valido()) {
                    descartar("formato de opción múltiple", formato.motivo(), p);
                    continue;
                }
            }
            // Sin alumno esperando no hace falta conservar lo que el verificador rechazó: la celda se repone.
            if (Boolean.TRUE.equals(p.get(com.example.tallerintegrador.service.spike.ControlDeCalidadReactivos.RECHAZADA_POR_VERIFICADOR))) {
                descartar("verificador", "la respuesta no se sostiene en el material", p);
                continue;
            }
            if (verificadorHabilitado && sinVerificar(p)) {
                log.info("[BANCO] Pregunta descartada: el verificador no la revisó a tiempo: {}", recortar(String.valueOf(p.get("enunciado")), 120));
                descartar("verificador", "no la revisó a tiempo", p);
                continue;
            }
            if (nivelNoCoincide(p)) {
                log.info("[BANCO] Pregunta descartada: se pidió el dominio {} y el verificador estimó {}: {}",
                        p.get("dominio_cognitivo"), p.get("dominio_estimado"), recortar(String.valueOf(p.get("enunciado")), 120));
                descartar("nivel", "se pidió el dominio " + p.get("dominio_cognitivo") + " y la pregunta solo exige "
                        + p.get("dominio_estimado") + "; debe exigir aplicar o razonar, no solo recordar", p);
                continue;
            }
            // Otra vez al final: el redactor pudo escribir "según el texto" después de la primera revisión.
            if (com.example.tallerintegrador.service.util.TextoBaseGuard.remiteSinMostrar(p)) {
                log.info("[BANCO] Pregunta descartada por remitir a una parte del documento que no muestra: {}", recortar(String.valueOf(p.get("enunciado")), 120));
                descartar("remisión", "remite a una parte del documento que el alumno no ve ('según el texto', 'los conceptos clave')", p);
                continue;
            }
            com.example.tallerintegrador.service.util.ReactivoFormaGuard.corregir(p);
            String forma = com.example.tallerintegrador.service.util.ReactivoFormaGuard.motivoDeRechazo(p);
            if (forma != null) {
                log.info("[BANCO] Pregunta descartada por su forma ({}): {}", forma, recortar(String.valueOf(p.get("enunciado")), 120));
                descartar("forma", forma, p);
                continue;
            }
            salida.add(p);
        }
        return salida;
    }

    // ── Entrega ─────────────────────────────────────────────────────────────────────

    /** Grado del alumno, leído en una transacción corta (la relación es perezosa). */
    public Long gradoDe(Long usuarioId) {
        return new TransactionTemplate(transacciones).execute(s -> usuarios.findById(usuarioId)
                .map(u -> u.getGrado() == null ? null : u.getGrado().getId()).orElse(null));
    }

    /** Si el banco alcanza para esta charla; así no se gasta una preparación anticipada. */
    public boolean alcanzaPara(Long semanaId, Long gradoId, List<PlanDeCharla.Paso> plan) {
        return habilitado && elegir(deGrado(semanaId, gradoId), plan, new Random(0)) != null;
    }

    /**
     * La primera charla de un alumno, armada con el banco; null si no alcanza para el plan.
     * Elige al azar entre las menos entregadas y mezcla las alternativas.
     */
    public List<Map<String, Object>> tomar(Long semanaId, Long gradoId, List<PlanDeCharla.Paso> plan, Random azar) {
        if (!habilitado) return null;
        List<PreguntaBanco> elegidas = elegir(deGrado(semanaId, gradoId), plan, azar);
        if (elegidas == null) return null;
        List<Map<String, Object>> salida = entregar(elegidas, azar);
        if (salida != null) log.info("[BANCO] Primera charla armada con el banco: semana {} · grado {} · {} preguntas", semanaId, gradoId, salida.size());
        return salida;
    }

    /**
     * Charla de un solo tipo que el alumno eligió en su semana (opción múltiple, verdadero o falso
     * o abierta), siempre con preguntas ya revisadas del banco: no se genera nada en el momento.
     * Devuelve null si el banco del grado no tiene ninguna de ese tipo.
     */
    public List<Map<String, Object>> tomarDeUnTipo(Long semanaId, Long gradoId, String tipo, int cantidad, Random azar,
                                                   Collection<String> yaVistas) {
        if (!habilitado || !TiposDePregunta.activo(tipo)) return null;
        Set<String> vistas = new HashSet<>();
        if (yaVistas != null) yaVistas.forEach(v -> vistas.add(normal(v)));
        List<PreguntaBanco> elegidas = elegirDeUnTipo(deGrado(semanaId, gradoId), tipo, cantidad, azar,
                b -> !vistas.isEmpty() && vistas.contains(normal(enunciadoDe(b))));
        if (elegidas.isEmpty()) return null;
        List<Map<String, Object>> salida = entregar(elegidas, azar);
        if (salida != null) log.info("[BANCO] Charla de un tipo ({}) armada con el banco: semana {} · grado {} · {} preguntas", tipo, semanaId, gradoId, salida.size());
        return salida;
    }

    /**
     * Cuántas preguntas de cada tipo le quedan sin ver a este alumno en el banco del grado. Un tipo
     * con 0 está completo: la charla de ese tipo ya no se arma, para no repetirle lo que respondió.
     */
    public Map<String, Long> sinVerPorTipo(Long semanaId, Long gradoId, Collection<String> yaVistas) {
        Map<String, Long> salida = new LinkedHashMap<>();
        if (!habilitado) return salida;
        Set<String> vistas = new HashSet<>();
        if (yaVistas != null) yaVistas.forEach(v -> vistas.add(normal(v)));
        for (PreguntaBanco b : deGrado(semanaId, gradoId)) {
            if (b.getTipo() == null || !TiposDePregunta.activo(b.getTipo())) continue;
            salida.merge(b.getTipo(), vistas.contains(normal(enunciadoDe(b))) ? 0L : 1L, Long::sum);
        }
        return salida;
    }

    /** Cuántas preguntas de cada tipo tiene el banco del grado; la semana del alumno muestra solo los tipos que alcanzan. */
    public Map<String, Long> tiposDisponibles(Long semanaId, Long gradoId) {
        Map<String, Long> salida = new LinkedHashMap<>();
        if (!habilitado) return salida;
        for (PreguntaBanco b : deGrado(semanaId, gradoId)) {
            if (b.getTipo() != null && TiposDePregunta.activo(b.getTipo())) salida.merge(b.getTipo(), 1L, Long::sum);
        }
        return salida;
    }

    static List<PreguntaBanco> elegirDeUnTipo(List<PreguntaBanco> disponibles, String tipo, int cantidad, Random azar) {
        return elegirDeUnTipo(disponibles, tipo, cantidad, azar, b -> false);
    }

    /** Una charla de un tipo tiene al menos estas preguntas (igual que la charla normal). */
    static final int MINIMO_DE_UN_TIPO = 3;

    /**
     * Solo las que este alumno aún no vio y, entre ellas, las menos entregadas a todo el curso.
     * Si le quedan una o dos sin ver, se completan hasta tres con vistas para no perderlas; si no
     * le queda ninguna, no se entrega nada (el tipo está completo y repetírselo inflaría su avance).
     * Al final se ordenan de lo más sencillo a lo más exigente según Bloom.
     */
    static List<PreguntaBanco> elegirDeUnTipo(List<PreguntaBanco> disponibles, String tipo, int cantidad, Random azar,
                                              java.util.function.Predicate<PreguntaBanco> yaVista) {
        List<PreguntaBanco> libres = new ArrayList<>(disponibles.stream().filter(b -> tipo.equals(b.getTipo())).toList());
        Collections.shuffle(libres, azar);
        Map<PreguntaBanco, Boolean> vista = new IdentityHashMap<>();
        libres.forEach(b -> vista.put(b, yaVista.test(b)));
        libres.sort(Comparator.<PreguntaBanco>comparingInt(b -> vista.get(b) ? 1 : 0)
                .thenComparingInt(b -> b.getEntregas() == null ? 0 : b.getEntregas()));
        long sinVer = libres.stream().filter(b -> !vista.get(b)).count();
        if (sinVer == 0) return new ArrayList<>();
        int n = sinVer >= MINIMO_DE_UN_TIPO
                ? (int) Math.min(cantidad, sinVer)
                : Math.min(Math.min(MINIMO_DE_UN_TIPO, cantidad), libres.size());
        List<PreguntaBanco> elegidas = new ArrayList<>(libres.subList(0, n));
        elegidas.sort(Comparator.comparingInt(b -> ordenBloom(b.getBloom())));
        return elegidas;
    }

    private static final List<String> ORDEN_BLOOM = List.of("Recordar", "Comprender", "Aplicar", "Analizar", "Evaluar", "Crear");

    /** Enunciado guardado en la pregunta del banco; vacío si no se puede leer. */
    private String enunciadoDe(PreguntaBanco b) {
        try {
            Object e = mapper.readValue(b.getPreguntaJson(), LinkedHashMap.class).get("enunciado");
            return e == null ? "" : e.toString();
        } catch (Exception ex) {
            return "";
        }
    }

    static int ordenBloom(String bloom) {
        int i = bloom == null ? -1 : ORDEN_BLOOM.indexOf(bloom);
        return i < 0 ? ORDEN_BLOOM.size() : i;
    }

    /** Convierte las preguntas del banco en las de la charla, mezcla alternativas y suma una entrega a cada una. */
    private List<Map<String, Object>> entregar(List<PreguntaBanco> elegidas, Random azar) {
        List<Map<String, Object>> salida = new ArrayList<>();
        for (PreguntaBanco b : elegidas) {
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> p = mapper.readValue(b.getPreguntaJson(), LinkedHashMap.class);
                salida.add(mezclarAlternativas(p, azar));
                b.setEntregas((b.getEntregas() == null ? 0 : b.getEntregas()) + 1);
            } catch (Exception e) {
                return null;
            }
        }
        banco.saveAll(elegidas);
        return salida;
    }

    static List<PreguntaBanco> elegir(List<PreguntaBanco> disponibles, List<PlanDeCharla.Paso> plan, Random azar) {
        List<PreguntaBanco> libres = new ArrayList<>(disponibles);
        Collections.shuffle(libres, azar);
        libres.sort(Comparator.comparingInt(b -> b.getEntregas() == null ? 0 : b.getEntregas()));
        List<PreguntaBanco> elegidas = new ArrayList<>();
        for (PlanDeCharla.Paso paso : plan) {
            PreguntaBanco hallada = libres.stream()
                    .filter(b -> paso.tipo().equals(b.getTipo()) && paso.bloom().equals(b.getBloom())).findFirst().orElse(null);
            if (hallada == null) return null;
            libres.remove(hallada);
            elegidas.add(hallada);
        }
        return elegidas;
    }

    private static final java.util.regex.Pattern ETIQUETA = java.util.regex.Pattern.compile("^\\s*[A-Za-z]\\s*[).:-]\\s*");

    /** Mezcla las alternativas de opción múltiple y vuelve a etiquetarlas; la clave sigue a su texto. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> mezclarAlternativas(Map<String, Object> p, Random azar) {
        if (!PlanDeCharla.OM.equals(p.get("tipo_pregunta")) || !(p.get("opciones_o_respuesta") instanceof List<?> lista) || lista.size() < 2) return p;
        String clave = sinEtiqueta(String.valueOf(p.get("respuesta_correcta")));
        List<String> textos = new ArrayList<>(((List<Object>) lista).stream().map(o -> sinEtiqueta(String.valueOf(o))).toList());
        if (textos.stream().noneMatch(t -> normal(t).equals(normal(clave)))) return p;
        Collections.shuffle(textos, azar);
        List<String> etiquetadas = new ArrayList<>();
        String nuevaClave = null;
        for (int i = 0; i < textos.size(); i++) {
            String e = (char) ('A' + i) + ") " + textos.get(i);
            etiquetadas.add(e);
            if (normal(textos.get(i)).equals(normal(clave))) nuevaClave = e;
        }
        Map<String, Object> copia = new LinkedHashMap<>(p);
        copia.put("opciones_o_respuesta", etiquetadas);
        copia.put("respuesta_correcta", nuevaClave);
        return copia;
    }

    private static String sinEtiqueta(String s) {
        return ETIQUETA.matcher(s == null ? "" : s).replaceFirst("").trim();
    }

    private static String normal(String s) {
        return Normalizer.normalize(s.toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}", "").replaceAll("\\s+", " ").trim();
    }

    /** Las que puede recibir un alumno: solo las aprobadas por el docente. */
    private List<PreguntaBanco> deGrado(Long semanaId, Long gradoId) {
        return todasDeGrado(semanaId, gradoId).stream().filter(PreguntaBanco::aprobada).toList();
    }

    private List<PreguntaBanco> todasDeGrado(Long semanaId, Long gradoId) {
        return gradoId == null ? banco.findBySemanaIdAndGradoIdIsNull(semanaId) : banco.findBySemanaIdAndGradoId(semanaId, gradoId);
    }

    // ── Revisión del docente ─────────────────────────────────────────────────────────

    public Long semanaDe(Long preguntaId) {
        return banco.findById(preguntaId).map(PreguntaBanco::getSemanaId)
                .orElseThrow(() -> new IllegalArgumentException("La pregunta no existe."));
    }

    /** Guarda los cambios del docente como borrador: el alumno sigue viendo la versión aprobada. */
    public void editar(Long preguntaId, Map<String, Object> cambios) {
        PreguntaBanco b = banco.findById(preguntaId).orElseThrow(() -> new IllegalArgumentException("La pregunta no existe."));
        Map<String, Object> base = leer(b.getBorradorJson() != null ? b.getBorradorJson() : b.getPreguntaJson());
        try {
            b.setBorradorJson(mapper.writeValueAsString(aplicarEdicion(base, b.getTipo(), cambios)));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("No se pudo guardar la pregunta.", e);
        }
        banco.save(b);
    }

    public void descartarBorrador(Long preguntaId) {
        banco.findById(preguntaId).ifPresent(b -> {
            b.setBorradorJson(null);
            banco.save(b);
        });
    }

    public void aprobar(Long preguntaId, Long docenteId) {
        PreguntaBanco b = banco.findById(preguntaId).orElseThrow(() -> new IllegalArgumentException("La pregunta no existe."));
        aprobar(b, docenteId);
    }

    /** Rechazar la quita del banco; la celda se vuelve a llenar con «Reponer». */
    public void rechazar(Long preguntaId) {
        banco.deleteById(preguntaId);
    }

    /** Aprueba de una vez las pendientes y los cambios guardados de la semana. Devuelve cuántas. */
    public int aprobarLote(Long semanaId, Long docenteId) {
        int n = 0;
        for (PreguntaBanco b : banco.findBySemanaId(semanaId)) {
            if (!TiposDePregunta.activo(b.getTipo())) continue;
            if (b.aprobada() && b.getBorradorJson() == null) continue;
            aprobar(b, docenteId);
            n++;
        }
        return n;
    }

    private void aprobar(PreguntaBanco b, Long docenteId) {
        if (b.getBorradorJson() != null) {
            b.setPreguntaJson(b.getBorradorJson());
            b.setBorradorJson(null);
        }
        b.setEstado(PreguntaBanco.APROBADA);
        b.setRevisadaPor(docenteId);
        b.setRevisadaEn(LocalDateTime.now());
        banco.save(b);
    }

    /** Vuelve a llenar las celdas que quedaron cortas (por ejemplo, tras rechazar). Gasta llamadas a Gemini. */
    public boolean reponer(Long semanaId) {
        Optional<Long> material = delCurso.materialDeSemana(semanaId);
        material.ifPresent(this::programar);
        return material.isPresent();
    }

    private Map<String, Object> leer(String json) {
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> p = mapper.readValue(json, LinkedHashMap.class);
            return p;
        } catch (Exception e) {
            throw new IllegalStateException("La pregunta guardada no se puede leer.", e);
        }
    }

    /**
     * Aplica la edición del docente y la valida: que el enunciado no quede vacío, que la respuesta de
     * opción múltiple sea una de las alternativas y la de verdadero o falso sea una de las dos.
     * Los campos que no vienen se dejan como estaban.
     */
    static Map<String, Object> aplicarEdicion(Map<String, Object> original, String tipo, Map<String, Object> cambios) {
        Map<String, Object> p = new LinkedHashMap<>(original);
        if (cambios == null) return p;
        if (cambios.containsKey("enunciado")) p.put("enunciado", texto(cambios.get("enunciado"), 1500, true, "El enunciado"));
        if (cambios.containsKey("textoBase")) {
            String t = texto(cambios.get("textoBase"), 4000, false, "El texto base");
            if (t.isEmpty()) p.remove("texto_base"); else p.put("texto_base", t);
        }
        if (cambios.containsKey("justificacion")) p.put("justificacion_pregunta", texto(cambios.get("justificacion"), 1500, false, "La justificación"));
        if (PlanDeCharla.OM.equals(tipo)) {
            List<String> opciones = new ArrayList<>();
            if (cambios.get("opciones") instanceof List<?> l) {
                for (Object o : l) opciones.add(texto(o, 400, true, "Cada alternativa"));
                if (opciones.size() < 2 || opciones.size() > 6) throw new IllegalArgumentException("Debe haber entre 2 y 6 alternativas.");
                p.put("opciones_o_respuesta", opciones);
            } else if (p.get("opciones_o_respuesta") instanceof List<?> l) {
                for (Object o : l) opciones.add(String.valueOf(o));
            }
            String respuesta = cambios.containsKey("respuesta") ? texto(cambios.get("respuesta"), 400, true, "La respuesta")
                    : String.valueOf(p.get("respuesta_correcta"));
            String elegida = opciones.stream().filter(o -> normal(sinEtiqueta(o)).equals(normal(sinEtiqueta(respuesta)))).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("La respuesta correcta debe ser una de las alternativas."));
            p.put("respuesta_correcta", elegida);
        } else if (PlanDeCharla.VF.equals(tipo)) {
            if (cambios.containsKey("respuesta")) {
                String r = normal(texto(cambios.get("respuesta"), 20, true, "La respuesta")).replaceAll("^\\d+\\.\\s*", "");
                if (!r.equals("verdadero") && !r.equals("falso")) throw new IllegalArgumentException("La respuesta debe ser VERDADERO o FALSO.");
                p.put("respuesta_correcta", r.toUpperCase(Locale.ROOT));
            }
        } else if (cambios.containsKey("respuesta")) {
            String r = texto(cambios.get("respuesta"), 1500, true, "La respuesta esperada");
            p.put("respuesta_correcta", r);
            p.put("opciones_o_respuesta", r);
        }
        return p;
    }

    private static String texto(Object valor, int maximo, boolean obligatorio, String campo) {
        String s = valor == null ? "" : String.valueOf(valor).trim();
        if (obligatorio && s.isEmpty()) throw new IllegalArgumentException(campo + " no puede quedar vacío.");
        if (s.length() > maximo) throw new IllegalArgumentException(campo + " es demasiado largo (máximo " + maximo + " caracteres).");
        return s;
    }

    /**
     * Las preguntas del banco de la semana tal como las verá el alumno, para que el docente las revise.
     *
     * Antes el docente solo veía las evaluaciones generadas a pedido, y la sección "Banco de
     * preguntas" decía que no había ninguna aunque Aria hubiera preparado 25 para las charlas.
     * Un tipo apagado (TiposDePregunta) no se muestra porque tampoco se entrega.
     */
    public List<Map<String, Object>> paraDocente(Long semanaId) {
        List<Map<String, Object>> salida = new ArrayList<>();
        List<PreguntaBanco> todas = new ArrayList<>(banco.findBySemanaId(semanaId));
        todas.sort(java.util.Comparator.comparing((PreguntaBanco b) -> ordenDeTipo(b.getTipo()))
                .thenComparing(b -> ordenDeBloom(b.getBloom())).thenComparing(PreguntaBanco::getId));
        for (PreguntaBanco b : todas) {
            if (!com.example.tallerintegrador.service.util.TiposDePregunta.activo(b.getTipo())) continue;
            Map<String, Object> p;
            try {
                // Con cambios sin aprobar, el docente ve su versión; el alumno, la aprobada.
                @SuppressWarnings("unchecked")
                Map<String, Object> leida = mapper.readValue(b.getBorradorJson() != null ? b.getBorradorJson() : b.getPreguntaJson(), LinkedHashMap.class);
                p = leida;
            } catch (Exception e) {
                continue;
            }
            Map<String, Object> fila = new LinkedHashMap<>();
            fila.put("id", b.getId());
            fila.put("estado", b.aprobada() ? PreguntaBanco.APROBADA : PreguntaBanco.PENDIENTE);
            fila.put("cambiosSinAprobar", b.getBorradorJson() != null);
            fila.put("tipo", b.getTipo());
            fila.put("nivel", b.getBloom());
            fila.put("concepto", p.getOrDefault("concepto", b.getNodo()));
            fila.put("enunciado", p.get("enunciado"));
            fila.put("textoBase", p.get("texto_base"));
            fila.put("opciones", PlanDeCharla.OM.equals(b.getTipo()) || PlanDeCharla.VF.equals(b.getTipo())
                    ? p.get("opciones_o_respuesta") : List.of());
            fila.put("respuesta", p.get("respuesta_correcta"));
            fila.put("justificacion", p.get("justificacion_pregunta"));
            fila.put("entregas", b.getEntregas() == null ? 0 : b.getEntregas());
            salida.add(fila);
        }
        return salida;
    }

    private static int ordenDeTipo(String tipo) {
        int i = List.of(PlanDeCharla.OM, PlanDeCharla.VF, PlanDeCharla.AB, PlanDeCharla.DE).indexOf(tipo);
        return i < 0 ? 9 : i;
    }

    private static int ordenDeBloom(String bloom) {
        int i = List.of("Comprender", "Aplicar", "Analizar", "Evaluar").indexOf(bloom);
        return i < 0 ? 9 : i;
    }

    public Map<String, Long> resumen(Long semanaId) {
        Map<String, Long> cuenta = new TreeMap<>();
        for (PreguntaBanco b : banco.findBySemanaId(semanaId)) cuenta.merge(b.getGradoId() + "|" + b.getTipo() + "|" + b.getBloom(), 1L, Long::sum);
        return cuenta;
    }

    private static String recortar(String s, int n) {
        return s.length() > n ? s.substring(0, n) : s;
    }
}
