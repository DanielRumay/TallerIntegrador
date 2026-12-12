package com.example.tallerintegrador.service.analitica;

import com.example.tallerintegrador.agents.EvaluationOrchestratorAgent;
import com.example.tallerintegrador.entidades.postgres.DominioConceptoAlumno;
import com.example.tallerintegrador.entidades.postgres.Material;
import com.example.tallerintegrador.entidades.postgres.RondaCustodiada;
import com.example.tallerintegrador.entidades.postgres.Semana;
import com.example.tallerintegrador.exception.IaNoDisponibleException;
import com.example.tallerintegrador.repository.DominioConceptoAlumnoRepository;
import com.example.tallerintegrador.repository.MaterialRepository;
import com.example.tallerintegrador.repository.RondaCustodiadaRepository;
import com.example.tallerintegrador.repository.SemanaRepository;
import com.example.tallerintegrador.seguridad.ContextoAsincrono;
import com.example.tallerintegrador.service.academico.VocabularioConceptosService;
import com.example.tallerintegrador.service.ia.AudienciaService;
import com.example.tallerintegrador.service.ia.PerfilAudiencia;
import com.example.tallerintegrador.service.rag.AlcanceMaterialesService;
import com.example.tallerintegrador.service.util.NormalizadorConcepto;
import com.example.tallerintegrador.service.util.ReactivoOpcionMultipleGuard;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * Prepara cada charla con Aria y resume el avance por concepto. No hay prueba de entrada: la
 * primera charla mezcla niveles y lo que el alumno responde ajusta las siguientes.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CharlaService {

    static final int MINIMO_PREGUNTAS = 3;
    static final int CHARLAS_POR_DIA = 15;
    static final int CHARLAS_PARA_DESAFIO = 2;
    static final double DOMINIO_PARA_DESAFIO = 0.6;
    static final double UMBRAL_DOMINADO = 0.85;
    static final int OBSERVACIONES_DOMINADO = 4;
    static final int DIAS_PARA_REPASO = 3;
    private static final Set<String> NIVELES_ALTOS = Set.of("Analizar", "Evaluar", "Crear");

    private final CustodiaRondaService custodia;
    private final EvaluationOrchestratorAgent orquestador;
    private final AudienciaService audiencia;
    private final DominioConceptoAlumnoRepository dominios;
    private final RondaCustodiadaRepository rondas;
    private final SemanaRepository semanas;
    private final MaterialRepository materiales;
    private final AlcanceMaterialesService alcance;
    private final VocabularioConceptosService vocabulario;
    private final com.example.tallerintegrador.repository.SesionCharlaRepository sesiones;
    private final com.example.tallerintegrador.service.metricas.TelemetriaIAService telemetria;

    /** Sin alumno esperando, el verificador y el corrector pueden terminar su trabajo. */
    static final long TOPE_REVISION_ANTICIPADA_MS = 25_000;
    static final int MINUTOS_VIGENCIA_ANTICIPADA = 30;
    static final int ANTICIPADAS_POR_DIA = 20;

    private record Lote(PlanDeCharla.Paso paso, String archivos, String tema, int cantidad, long topeMs) {}

    private record Anticipada(CompletableFuture<List<Map<String, Object>>> preguntas, LocalDateTime creada) {
        boolean vencida() { return creada.isBefore(LocalDateTime.now().minusMinutes(MINUTOS_VIGENCIA_ANTICIPADA)); }
    }

    private final Map<String, Anticipada> anticipadas = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<Long, int[]> anticipadasDelDia = new java.util.concurrent.ConcurrentHashMap<>();

    /** El tope diario se cuenta al terminar de generar: sin esto, pedidos simultáneos lo saltarían. */
    private final Set<Long> preparando = java.util.concurrent.ConcurrentHashMap.newKeySet();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.tallerintegrador.service.metricas.HuellaCarbonoService huella;

    /** Banco por grado preparado al subir el material; perezoso para no crear un ciclo de beans. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @org.springframework.context.annotation.Lazy
    private com.example.tallerintegrador.service.repaso.BancoCharlaService banco;

    /** Historial de preguntas del alumno; la charla por tipo lo usa para no repetirle las que ya vio. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @org.springframework.context.annotation.Lazy
    private com.example.tallerintegrador.service.rag.PreguntaDedupService dedup;

    public Map<String, Object> iniciar(String correo, String mongoId, boolean desafio) {
        return iniciar(correo, mongoId, desafio, null);
    }

    /** Tipos que el alumno puede elegir en su semana; la detección de errores queda fuera aunque se encienda. */
    static final List<String> TIPOS_ELEGIBLES = List.of(PlanDeCharla.OM, PlanDeCharla.VF, PlanDeCharla.AB);

    /**
     * @param tipo null para la charla adaptativa de siempre; un tipo de TIPOS_ELEGIBLES para una
     *             charla solo de ese tipo, tomada del banco revisado de la semana.
     */
    public Map<String, Object> iniciar(String correo, String mongoId, boolean desafio, String tipo) {
        if (tipo != null && (desafio || !TIPOS_ELEGIBLES.contains(tipo))) {
            throw new IllegalArgumentException("Ese tipo de pregunta no está disponible.");
        }
        CustodiaRondaService.AccesoAlumno acceso = exigirAlumno(correo, mongoId);
        if (!preparando.add(acceso.usuarioId())) {
            throw new IllegalStateException("Aria ya está preparando tu charla. Espera un momento.");
        }
        try {
            return preparar(acceso, correo, mongoId, desafio, tipo);
        } finally {
            preparando.remove(acceso.usuarioId());
        }
    }

    private Map<String, Object> preparar(CustodiaRondaService.AccesoAlumno acceso, String correo, String mongoId, boolean desafio, String tipo) {
        LocalDateTime inicioDelDia = LocalDate.now().atStartOfDay();
        if (rondas.countByUsuarioIdAndCreadaAfterAndClaseIn(acceso.usuarioId(), inicioDelDia,
                List.of(RondaCustodiada.Clase.CHARLA, RondaCustodiada.Clase.DESAFIO)) >= CHARLAS_POR_DIA) {
            throw new IllegalStateException("Aria ya charló mucho hoy. Vuelve mañana con más energía.");
        }

        PerfilAudiencia perfil = audiencia.resolver(correo, mongoId);
        boolean primaria = perfil.esConocido() && !perfil.secundaria();
        List<DominioConceptoAlumno> registros = dominios.deSemana(acceso.usuarioId(), acceso.semanaId());
        if (desafio && !desafioDisponible(acceso, registros)) {
            throw new IllegalStateException("Primero charla un poco más con Aria para abrir el desafío.");
        }

        List<Map<String, Object>> preguntas;
        if (tipo != null) {
            // Charla de un tipo elegido: solo preguntas revisadas del banco, sin generar en el momento.
            List<String> vistas = yaVistas(correo, mongoId);
            preguntas = banco == null ? null
                    : banco.tomarDeUnTipo(acceso.semanaId(), banco.gradoDe(acceso.usuarioId()), tipo, PlanDeCharla.TOTAL, new Random(),
                            vistas);
            if ((preguntas == null || preguntas.isEmpty()) && banco != null
                    && tiposCompletos(acceso, vistas).contains(tipo)) {
                throw new IllegalStateException("Ya respondiste todas las preguntas de " + NOMBRES_TIPO.getOrDefault(tipo, "este tipo")
                        + " de esta semana. Prueba otro tipo o habla con Aria.");
            }
            if (preguntas == null || preguntas.size() < MINIMO_PREGUNTAS) {
                throw new IllegalStateException("Aún no hay suficientes preguntas de este tipo para esta semana. Prueba otro tipo o habla con Aria.");
            }
        } else {
            // La primera charla de la semana sale del banco del grado: al instante y distinta para cada alumno.
            preguntas = !desafio && registros.isEmpty() ? delBanco(acceso, primaria) : null;
            if (preguntas == null && !desafio) preguntas = tomarAnticipada(acceso);
            if (preguntas == null) preguntas = armar(acceso, correo, mongoId, desafio, primaria, registros, 0L);
        }

        Map<String, Object> salida = custodia.protegerCharla(acceso, desafio, primaria, preguntas);
        if (huella != null) huella.charlaEntregada();
        salida.put("etapa", primaria ? "PRIMARIA" : "SECUNDARIA");
        salida.put("ciclo", perfil.ciclo());
        salida.put("desafio", desafio);
        return salida;
    }

    /** Enunciados que el alumno ya respondió en esta semana, para no repetírselos en la charla por tipo. */
    private List<String> yaVistas(String correo, String mongoId) {
        if (dedup == null) return List.of();
        try {
            return dedup.obtenerPreguntasEvitar(correo, mongoId);
        } catch (RuntimeException e) {
            log.warn("[CHARLA] No se pudo leer el historial del alumno: {}", e.getMessage());
            return List.of();
        }
    }

    private List<Map<String, Object>> delBanco(CustodiaRondaService.AccesoAlumno acceso, boolean primaria) {
        if (banco == null) return null;
        try {
            Random azar = new Random();
            List<Map<String, Object>> salida = banco.tomar(acceso.semanaId(), banco.gradoDe(acceso.usuarioId()),
                    PlanDeCharla.armar(primaria, null, azar), azar);
            return salida == null || salida.size() < MINIMO_PREGUNTAS ? null : salida;
        } catch (RuntimeException e) {
            log.warn("[CHARLA] El banco no sirvió; se genera en el momento: {}", e.getMessage());
            return null;
        }
    }

    private List<Map<String, Object>> armar(CustodiaRondaService.AccesoAlumno acceso, String correo, String mongoId, boolean desafio,
                                            boolean primaria, List<DominioConceptoAlumno> registros, long topeMs) {
        List<PlanDeCharla.Paso> plan = desafio
                ? PlanDeCharla.desafio(primaria)
                : PlanDeCharla.armar(primaria, dominioMedio(registros), new Random());
        String archivos = alcance.ampliarASemana(mongoId);
        String tema = temaPara(acceso.semanaId(), registros);

        List<Map<String, Object>> preguntas = generar(plan, archivos, tema, correo, acceso.vuelta(), topeMs);
        if (!desafio) agregarRepaso(preguntas, acceso, correo, topeMs);
        if (preguntas.size() < MINIMO_PREGUNTAS) {
            throw new IllegalStateException("Aria no pudo preparar la charla. Inténtalo de nuevo.");
        }
        return preguntas;
    }

    /**
     * Prepara la siguiente charla mientras el alumno mira su semana. No crea la ronda: esta nace
     * al empezar, así que una charla preparada y no usada no cuenta como iniciada ni como
     * abandonada. Las preguntas se quedan en el servidor y caducan a la media hora.
     */
    public void anticipar(String correo, String mongoId) {
        CustodiaRondaService.AccesoAlumno acceso = exigirAlumno(correo, mongoId);
        anticipadas.values().removeIf(Anticipada::vencida);
        String clave = claveAnticipada(acceso);
        if (anticipadas.containsKey(clave) || preparando.contains(acceso.usuarioId())) return;
        if (rondas.countByUsuarioIdAndCreadaAfterAndClaseIn(acceso.usuarioId(), LocalDate.now().atStartOfDay(),
                List.of(RondaCustodiada.Clase.CHARLA, RondaCustodiada.Clase.DESAFIO)) >= CHARLAS_POR_DIA) return;
        // Si la primera charla saldrá del banco, prepararla aparte sería gastar IA dos veces.
        if (banco != null && dominios.deSemana(acceso.usuarioId(), acceso.semanaId()).isEmpty()) {
            PerfilAudiencia p = audiencia.resolver(correo, mongoId);
            if (banco.alcanzaPara(acceso.semanaId(), banco.gradoDe(acceso.usuarioId()),
                    PlanDeCharla.armar(p.esConocido() && !p.secundaria(), null, new Random(0)))) return;
        }
        if (!hayCupoParaAnticipar(acceso.usuarioId())) return;

        CompletableFuture<List<Map<String, Object>>> futuro = new CompletableFuture<>();
        if (anticipadas.putIfAbsent(clave, new Anticipada(futuro, LocalDateTime.now())) != null) return;
        futuro.whenComplete((listas, error) -> { if (error != null) anticipadas.remove(clave); });
        ContextoAsincrono.runAsync(() -> {
            try {
                PerfilAudiencia perfil = audiencia.resolver(correo, mongoId);
                futuro.complete(armar(acceso, correo, mongoId, false, perfil.esConocido() && !perfil.secundaria(),
                        dominios.deSemana(acceso.usuarioId(), acceso.semanaId()), TOPE_REVISION_ANTICIPADA_MS));
            } catch (RuntimeException e) {
                log.warn("[CHARLA] No se pudo anticipar la charla: {}", e.getMessage());
                futuro.completeExceptionally(e);
            }
        });
    }

    private static String claveAnticipada(CustodiaRondaService.AccesoAlumno acceso) {
        return acceso.usuarioId() + ":" + acceso.semanaId();
    }

    /** Entrar y salir de una semana no debe poder gastar IA sin límite. */
    private boolean hayCupoParaAnticipar(Long usuarioId) {
        int hoy = LocalDate.now().getDayOfYear();
        int[] cuenta = anticipadasDelDia.compute(usuarioId, (u, previa) ->
                previa == null || previa[0] != hoy ? new int[]{hoy, 1} : new int[]{hoy, previa[1] + 1});
        return cuenta[1] <= ANTICIPADAS_POR_DIA;
    }

    /** Si la preparación falló o caducó, la charla se genera en el momento, como siempre. */
    private List<Map<String, Object>> tomarAnticipada(CustodiaRondaService.AccesoAlumno acceso) {
        Anticipada lista = anticipadas.remove(claveAnticipada(acceso));
        if (lista == null || lista.vencida()) return null;
        try {
            return lista.preguntas().join();
        } catch (RuntimeException e) {
            log.warn("[CHARLA] La charla anticipada no sirvió: {}", e.getMessage());
            return null;
        }
    }

    public Map<String, Object> estado(String correo, String mongoId) {
        CustodiaRondaService.AccesoAlumno acceso = exigirAlumno(correo, mongoId);
        PerfilAudiencia perfil = audiencia.resolver(correo, mongoId);
        List<DominioConceptoAlumno> registros = dominios.deSemana(acceso.usuarioId(), acceso.semanaId());
        Map<String, Object> salida = new LinkedHashMap<>();
        salida.put("etapa", perfil.esConocido() && !perfil.secundaria() ? "PRIMARIA" : "SECUNDARIA");
        salida.put("ciclo", perfil.ciclo());
        salida.put("charlas", charlasHechas(acceso));
        salida.put("desafioDisponible", desafioDisponible(acceso, registros));
        salida.put("conceptos", conceptos(acceso.semanaId(), registros));
        salida.put("tiposBanco", tiposElegibles(acceso));
        salida.put("tiposCompletos", tiposCompletos(acceso, yaVistas(correo, mongoId)));
        return salida;
    }

    private static final Map<String, String> NOMBRES_TIPO = Map.of(
            "OPCION_MULTIPLE", "opción múltiple", "VERDADERO_FALSO", "verdadero o falso", "ABIERTA", "pregunta abierta");

    /** Tipos que el alumno ya respondió enteros en esta semana: no se le repiten. */
    private List<String> tiposCompletos(CustodiaRondaService.AccesoAlumno acceso, List<String> vistas) {
        if (banco == null || vistas == null || vistas.isEmpty()) return List.of();
        Long grado = banco.gradoDe(acceso.usuarioId());
        Map<String, Long> cuentas = banco.tiposDisponibles(acceso.semanaId(), grado);
        Map<String, Long> sinVer = banco.sinVerPorTipo(acceso.semanaId(), grado, vistas);
        return TIPOS_ELEGIBLES.stream()
                .filter(t -> cuentas.getOrDefault(t, 0L) >= MINIMO_PREGUNTAS && sinVer.getOrDefault(t, 0L) == 0L)
                .toList();
    }

    /** Tipos con preguntas suficientes en el banco del grado para una charla de un solo tipo. */
    private List<String> tiposElegibles(CustodiaRondaService.AccesoAlumno acceso) {
        if (banco == null) return List.of();
        Map<String, Long> cuentas = banco.tiposDisponibles(acceso.semanaId(), banco.gradoDe(acceso.usuarioId()));
        return TIPOS_ELEGIBLES.stream().filter(t -> cuentas.getOrDefault(t, 0L) >= MINIMO_PREGUNTAS).toList();
    }

    private CustodiaRondaService.AccesoAlumno exigirAlumno(String correo, String mongoId) {
        return custodia.accesoDe(correo, mongoId)
                .orElseThrow(() -> new SecurityException("La charla con Aria es para estudiantes."));
    }

    private long charlasHechas(CustodiaRondaService.AccesoAlumno acceso) {
        // De la constancia permanente: las rondas se borran a los pocos días y el desafío se cerraría.
        return sesiones.countByUsuarioIdAndSemanaIdAndDesafioFalseAndTerminadaIsNotNull(acceso.usuarioId(), acceso.semanaId());
    }

    private boolean desafioDisponible(CustodiaRondaService.AccesoAlumno acceso, List<DominioConceptoAlumno> registros) {
        Double medio = dominioMedio(registros);
        return charlasHechas(acceso) >= CHARLAS_PARA_DESAFIO || (medio != null && medio >= DOMINIO_PARA_DESAFIO);
    }

    static Double dominioMedio(List<DominioConceptoAlumno> registros) {
        if (registros.isEmpty()) return null;
        return registros.stream().mapToDouble(DominioConceptoAlumno::getProbabilidadDominio).average().orElse(0);
    }

    /** Los conceptos más flojos van primero en la búsqueda, para que Aria insista en ellos. */
    private String temaPara(Long semanaId, List<DominioConceptoAlumno> registros) {
        List<String> debiles = registros.stream()
                .sorted(Comparator.comparingDouble(DominioConceptoAlumno::getProbabilidadDominio))
                .map(CharlaService::etiqueta).distinct().limit(2).toList();
        List<String> curados = vocabulario.deSemana(semanaId);
        LinkedHashSet<String> tema = new LinkedHashSet<>(debiles);
        tema.addAll(curados.subList(0, Math.min(5 - tema.size(), curados.size())));
        if (!tema.isEmpty()) return String.join(", ", tema);
        return semanas.findById(semanaId).map(Semana::getNombreTema).filter(t -> t != null && !t.isBlank())
                .orElse("conceptos principales");
    }

    private List<Map<String, Object>> generar(List<PlanDeCharla.Paso> plan, String archivos, String tema,
                                              String correo, int vuelta, long topeMs) {
        Map<PlanDeCharla.Paso, Integer> grupos = new LinkedHashMap<>();
        plan.forEach(p -> grupos.merge(p, 1, Integer::sum));

        Map<PlanDeCharla.Paso, CompletableFuture<List<Map<String, Object>>>> tareas = new LinkedHashMap<>();
        grupos.forEach((paso, cantidad) ->
                tareas.put(paso, enParalelo(new Lote(paso, archivos, tema, cantidad, topeMs), correo, vuelta)));

        Map<PlanDeCharla.Paso, Deque<Map<String, Object>>> listos = new HashMap<>();
        tareas.forEach((paso, tarea) -> listos.put(paso, new ArrayDeque<>(tarea.join())));

        List<Map<String, Object>> ordenadas = new ArrayList<>();
        for (PlanDeCharla.Paso paso : plan) {
            Map<String, Object> p = listos.get(paso).poll();
            if (p != null) ordenadas.add(p);
        }
        return ordenadas;
    }

    private CompletableFuture<List<Map<String, Object>>> enParalelo(Lote lote, String correo, int vuelta) {
        CompletableFuture<List<Map<String, Object>>> futuro = new CompletableFuture<>();
        ContextoAsincrono.runAsync(() -> {
            try {
                futuro.complete(generarLote(lote, correo, vuelta));
            } catch (IaNoDisponibleException e) {
                futuro.completeExceptionally(e);
            } catch (RuntimeException e) {
                log.warn("[CHARLA] No se pudo generar {}: {}", lote.paso(), e.getMessage());
                futuro.complete(List.of());
            }
        });
        return futuro;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> generarLote(Lote lote, String correo, int vuelta) {
        PlanDeCharla.Paso paso = lote.paso();
        Map<String, Object> generado = orquestador.generarEvaluacion(lote.tema(), lote.archivos(), paso.tipo(),
                paso.bloom(), "STRUCTURED_OUTPUT", lote.cantidad(), correo, vuelta, lote.topeMs());
        anotarConsumo(generado, paso);
        Object json = generado.get("preguntas_json");
        Object lista = json instanceof Map<?, ?> m ? m.get("preguntas") : json;
        List<Map<String, Object>> salida = new ArrayList<>();
        if (!(lista instanceof List<?> items)) return salida;
        for (Object item : items) {
            if (!(item instanceof Map<?, ?> crudo)) continue;
            Map<String, Object> p = new LinkedHashMap<>((Map<String, Object>) crudo);
            p.put("tipo_pregunta", paso.tipo());
            p.put("nivel_bloom", paso.bloom());
            if (PlanDeCharla.OM.equals(paso.tipo()) && !ReactivoOpcionMultipleGuard.revisar(p).valido()) continue;
            // El redactor reescribe después de la primera revisión; ver TextoBaseGuard.remiteSinMostrar.
            if (com.example.tallerintegrador.service.util.TextoBaseGuard.remiteSinMostrar(p)) continue;
            // Las mismas reglas de forma que el banco (C20): absolutos, preguntas dobles, rúbricas largas.
            com.example.tallerintegrador.service.util.ReactivoFormaGuard.corregir(p);
            if (com.example.tallerintegrador.service.util.ReactivoFormaGuard.motivoDeRechazo(p) != null) continue;
            salida.add(p);
        }
        return salida;
    }

    private void anotarConsumo(Map<String, Object> generado, PlanDeCharla.Paso paso) {
        if (!(generado.get("metricas_rendimiento") instanceof Map<?, ?> m)) return;
        telemetria.registrarConsumo(com.example.tallerintegrador.entidades.postgres.TipoEventoIA.GENERACION_CHARLA, paso.tipo(),
                entero(m.get("input_tokens")), entero(m.get("output_tokens")),
                m.get("latencia_segundos") instanceof Number s ? Math.round(s.doubleValue() * 1000) : 0L, null);
    }

    private static int entero(Object valor) {
        return valor instanceof Number n ? n.intValue() : 0;
    }

    /** Trae una pregunta de un concepto de otra semana que no se practica hace días. */
    private void agregarRepaso(List<Map<String, Object>> preguntas, CustodiaRondaService.AccesoAlumno acceso, String correo, long topeMs) {
        if (preguntas.size() < PlanDeCharla.TOTAL) return;
        List<Object[]> candidatos = dominios.paraRepaso(acceso.usuarioId(), acceso.semanaId(),
                LocalDateTime.now().minusDays(DIAS_PARA_REPASO), PageRequest.of(0, 1));
        if (candidatos.isEmpty()) return;
        Long semanaAntigua = (Long) candidatos.get(0)[0];
        String concepto = String.valueOf(candidatos.get(0)[1]);
        String archivos = materiales.findBySemanaId(semanaAntigua).stream().filter(Material::isVisible)
                .map(Material::getMongoId).filter(id -> id != null && !id.isBlank()).distinct()
                .collect(Collectors.joining(","));
        if (archivos.isBlank()) return;
        try {
            List<Map<String, Object>> repaso = generarLote(new Lote(new PlanDeCharla.Paso(PlanDeCharla.OM, "Comprender"),
                    archivos, concepto, 1, topeMs), correo, 0);
            if (!repaso.isEmpty()) {
                repaso.get(0).put("repaso", true);
                preguntas.set(preguntas.size() - 1, repaso.get(0));
            }
        } catch (RuntimeException e) {
            log.warn("[CHARLA] Sin pregunta de repaso: {}", e.getMessage());
        }
    }

    /**
     * Un concepto cuenta como dominado con evidencia suficiente en niveles altos. Hasta entonces
     * el avance visible se queda por debajo de 85 %: dos aciertos no bastan para dominar algo.
     */
    private List<Map<String, Object>> conceptos(Long semanaId, List<DominioConceptoAlumno> registros) {
        Map<String, List<DominioConceptoAlumno>> porConcepto = registros.stream()
                .collect(Collectors.groupingBy(DominioConceptoAlumno::getConcepto, LinkedHashMap::new, Collectors.toList()));
        List<Map<String, Object>> salida = new ArrayList<>();
        porConcepto.values().forEach(lista -> salida.add(filaConcepto(lista)));
        for (String curado : vocabulario.deSemana(semanaId)) {
            if (!porConcepto.containsKey(NormalizadorConcepto.canonizar(curado))) {
                Map<String, Object> fila = new LinkedHashMap<>();
                fila.put("concepto", NormalizadorConcepto.paraMostrar(curado));
                fila.put("porcentaje", 0);
                fila.put("estado", "SIN_EMPEZAR");
                salida.add(fila);
            }
        }
        return salida;
    }

    static Map<String, Object> filaConcepto(List<DominioConceptoAlumno> lista) {
        NivelDeLogro.Evaluacion logro = NivelDeLogro.evaluar(lista, LocalDateTime.now());
        boolean dominado = logro.alcanzado();
        int porcentaje = dominado ? 100 : Math.min(84, (int) Math.round(logro.probabilidad() * 100));
        Map<String, Object> fila = new LinkedHashMap<>();
        fila.put("concepto", etiqueta(lista.get(0)));
        fila.put("porcentaje", porcentaje);
        fila.put("estado", dominado ? "DOMINADO" : porcentaje >= 60 ? "CASI" : "EN_CAMINO");
        fila.put("logro", logro.logro().name());
        fila.put("observaciones", logro.observaciones());
        fila.put("nivelBloomMaximo", logro.nivelBloomMaximo());
        fila.put("dominioMaximo", logro.dominioMaximo());
        fila.put("diasConEvidencia", logro.diasConEvidencia());
        return fila;
    }

    private static String etiqueta(DominioConceptoAlumno d) {
        return d.getConceptoEtiqueta() != null && !d.getConceptoEtiqueta().isBlank()
                ? d.getConceptoEtiqueta() : NormalizadorConcepto.paraMostrar(d.getConcepto());
    }
}
