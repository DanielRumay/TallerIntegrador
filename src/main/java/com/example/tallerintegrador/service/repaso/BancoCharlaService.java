package com.example.tallerintegrador.service.repaso;

import com.example.tallerintegrador.agents.EvaluationOrchestratorAgent;
import com.example.tallerintegrador.entidades.postgres.PreguntaBanco;
import com.example.tallerintegrador.repository.PreguntaBancoRepository;
import com.example.tallerintegrador.repository.UserRepository;
import com.example.tallerintegrador.service.analitica.PlanDeCharla;
import com.example.tallerintegrador.service.ia.PerfilAudiencia;
import com.example.tallerintegrador.service.rag.AlcanceMaterialesService;
import com.example.tallerintegrador.service.util.ReactivoOpcionMultipleGuard;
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
    @Value("${app.banco.por-celda:6}")
    private int porCelda = 6;

    /** Sin alumno esperando, la revisión tiene tiempo para la segunda vuelta del redactor. */
    // 60 s y no 25: en la prueba con material real dos lotes de 2.° de secundaria se quedaron sin
    // redactar por falta de tiempo. Aquí nadie espera en pantalla, y la segunda vuelta solo se pide
    // para las preguntas que la necesitan.
    static final long TOPE_REVISION_MS = 60_000;

    record Celda(String tipo, String bloom) {}

    static final List<Celda> CELDAS_PRIMARIA = List.of(new Celda(PlanDeCharla.OM, "Comprender"), new Celda(PlanDeCharla.VF, "Comprender"),
            new Celda(PlanDeCharla.OM, "Aplicar"), new Celda(PlanDeCharla.VF, "Aplicar"));
    static final List<Celda> CELDAS_SECUNDARIA = List.of(new Celda(PlanDeCharla.VF, "Comprender"), new Celda(PlanDeCharla.OM, "Comprender"),
            new Celda(PlanDeCharla.OM, "Aplicar"), new Celda(PlanDeCharla.DE, "Analizar"), new Celda(PlanDeCharla.AB, "Analizar"));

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
            fondo.encolar("banco:" + o.semanaId() + ":" + gradoId, () -> {
                (gradoId == null ? banco.findBySemanaIdAndGradoIdIsNull(o.semanaId()) : banco.findBySemanaIdAndGradoId(o.semanaId(), gradoId))
                        .forEach(banco::delete);
                completar(o, gradoId);
            });
        }
    }

    void completar(MaterialDelCurso.Origen o, Long gradoId) {
        PerfilAudiencia audiencia = delCurso.audienciaDe(gradoId, o.curso());
        boolean primaria = audiencia.esConocido() && !audiencia.secundaria();
        List<Celda> celdas = primaria ? CELDAS_PRIMARIA : CELDAS_SECUNDARIA;
        List<String> esenciales = mapas.nodosDeSemana(o.semanaId(), Set.of("ESENCIAL")).stream()
                .map(n -> String.valueOf(n.get("nombre"))).distinct().toList();
        String archivos = alcance.ampliarASemana(o.mongoId());
        List<PreguntaBanco> existentes = deGrado(o.semanaId(), gradoId);
        int nuevas = 0;
        for (int i = 0; i < celdas.size(); i++) {
            Celda c = celdas.get(i);
            long hay = existentes.stream().filter(p -> c.tipo().equals(p.getTipo()) && c.bloom().equals(p.getBloom())).count();
            int faltan = (int) (porCelda - hay);
            if (faltan <= 0) continue;
            String tema = temaDeCelda(esenciales, i, celdas.size(), o.curso());
            try {
                Map<String, Object> generado = orquestador.generarParaAudiencia(tema, archivos, c.tipo(), c.bloom(), faltan, audiencia, TOPE_REVISION_MS);
                for (Map<String, Object> p : preguntasDe(generado, c)) {
                    PreguntaBanco b = new PreguntaBanco();
                    b.setSemanaId(o.semanaId());
                    b.setGradoId(gradoId);
                    b.setTipo(c.tipo());
                    b.setBloom(c.bloom());
                    b.setNodo(p.get("concepto") == null ? null : recortar(String.valueOf(p.get("concepto")), 300));
                    b.setPreguntaJson(mapper.writeValueAsString(p));
                    b.setGeneradaEn(LocalDateTime.now());
                    b.setEntregas(0);
                    banco.save(b);
                    nuevas++;
                }
            } catch (Exception e) {
                log.warn("[BANCO] No se pudo completar la celda {} del grado {}: {}", c, gradoId, e.getMessage());
            }
        }
        log.info("[BANCO] Semana {} · grado {} · {} preguntas nuevas · {} nodos esenciales repartidos", o.semanaId(), gradoId, nuevas, esenciales.size());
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
            if (PlanDeCharla.OM.equals(c.tipo()) && !ReactivoOpcionMultipleGuard.revisar(p).valido()) continue;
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
        log.info("[BANCO] Primera charla armada con el banco: semana {} · grado {} · {} preguntas", semanaId, gradoId, salida.size());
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

    private List<PreguntaBanco> deGrado(Long semanaId, Long gradoId) {
        return gradoId == null ? banco.findBySemanaIdAndGradoIdIsNull(semanaId) : banco.findBySemanaIdAndGradoId(semanaId, gradoId);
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
