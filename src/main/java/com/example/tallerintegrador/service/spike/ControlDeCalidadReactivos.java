package com.example.tallerintegrador.service.spike;

import com.example.tallerintegrador.agents.preguntas.ComiteDePreguntasService;
import com.example.tallerintegrador.agents.preguntas.CorrectorEstiloAgent;
import com.example.tallerintegrador.agents.preguntas.ReactivoReescrito;
import com.example.tallerintegrador.agents.preguntas.RedactorPorGrado;
import com.example.tallerintegrador.agents.preguntas.ResolvedorCiego;
import com.example.tallerintegrador.agents.preguntas.VerificadorDeLote;
import com.example.tallerintegrador.service.metricas.MetricasEstandarizadasService;
import com.example.tallerintegrador.service.ia.PerfilAudiencia;
import com.example.tallerintegrador.service.util.CorreccionEstiloGuard;
import com.example.tallerintegrador.service.util.ReactivoDeteccionErroresGuard;
import com.example.tallerintegrador.service.util.ReactivoOpcionMultipleGuard;
import com.example.tallerintegrador.service.util.TextoBaseGuard;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Control de calidad de los reactivos generados, entre la generacion y el alumno.
 *
 * QUE HACE, EN ORDEN:
 *   1. Revisa el lote con el comite de tres criticos, en una llamada por critico.
 *   2. Si un reactivo fue rechazado SOLO por forma, lo manda al corrector de estilo, verifica
 *      la reescritura con guardas deterministas y lo recupera si pasa.
 *   3. Descarta lo que sigue rechazado.
 *   4. Ordena lo que queda por calidad: primero la puntuacion del comite, despues la
 *      legibilidad.
 *
 * POR QUE ESTE ORDEN. El comite es la senal (dice que esta mal y como arreglarlo) y el
 * corrector es la reparacion. Al reves, el corrector adivinaria: pagaria por pulir reactivos
 * que nadie objeto y maquillaria reactivos que deben morir por contenido.
 *
 * DESACTIVADO POR DEFECTO. Conectar el comite anade llamadas al modelo, y hay dos requisitos en
 * juego: la primera pregunta en menos de diez segundos y la cuota de IA con un aula entera. Se
 * enciende con COMITE_PREGUNTAS=true y se mide antes de dejarlo fijo.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ControlDeCalidadReactivos {

    private final ComiteDePreguntasService comite;
    private final CorrectorEstiloAgent correctorEstilo;
    private final MetricasEstandarizadasService metricas;
    private final VerificadorDeLote verificador;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.tallerintegrador.service.util.VocabularioFrecuente vocabulario;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ResolvedorCiego resolvedor;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.tallerintegrador.service.util.CorrectorOrtografico ortografia;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private RedactorPorGrado redactor;

    /** Resolver el lote sin ver la clave y descartar lo que no coincide. */
    @Value("${app.resolvedor-ciego.habilitado:true}")
    private boolean resolvedorHabilitado;

    /**
     * "directo": el generador escribe ya para el grado y el corrector arregla lo marcado.
     * "dos-etapas": el generador fija el contenido y el redactor lo escribe para el grado.
     * Se deja configurable para comparar los dos métodos con los mismos materiales.
     */
    @Value("${app.generacion.modo:directo}")
    private String modoGeneracion;

    public boolean enDosEtapas() {
        return "dos-etapas".equalsIgnoreCase(modoGeneracion) && redactor != null;
    }

    /** Lo que se le pide al generador además, cuando la redacción para el grado va aparte. */
    public static final String INSTRUCCION_PRIMERA_ETAPA = """

            ETAPA 1 DE 2 (CONTENIDO). En este paso importa el contenido; la redacción final para el
            grado se hace después. Asegura que la clave sea indiscutible según el material y que cada
            alternativa incorrecta represente un error típico concreto de un estudiante de esa edad.
            Agrega a cada pregunta dos campos: "idea_correcta" (la idea que debe dominar, en una
            frase) y "errores_tipicos" (lista breve con el error que representa cada alternativa
            incorrecta). Respeta el nivel de Bloom pedido.
            """;

    @Value("${app.comite-preguntas.habilitado:false}")
    private boolean comiteHabilitado;

    @Value("${app.comite-preguntas.max-lote:10}")
    private int maxLote;

    @Value("${app.corrector-estilo.habilitado:true}")
    private boolean correctorHabilitado;

    @Value("${app.verificador-reactivos.habilitado:false}")
    private boolean verificadorHabilitado;

    @Value("${app.verificador-reactivos.margen:1}")
    private int margenVerificador;

    /**
     * Lo maximo que el alumno espera por la revision final, en paralelo y sumando todo. Si se
     * acaba, recibe lo que haya: el verificador y el corrector mejoran, no condicionan. Sin este
     * tope, un modelo lento con sus reintentos podia retenerlo dos minutos.
     */
    @Value("${app.control-calidad.tope-ms:5000}")
    private long topeRevisionMs;

    /**
     * Bajo este indice de Szigriszt, el enunciado se manda a corregir aunque nadie lo objete.
     * Solo rige cuando no se conoce el grado: si se conoce, manda el umbral de su ciclo
     * (PerfilAudiencia.umbralInflesz).
     */
    @Value("${app.legibilidad.umbral:40}")
    private double umbralLegibilidad;

    /**
     * Si el control esta activo, el lote NO puede mostrarse al alumno mientras se genera.
     *
     * POR QUE LO NECESITA QUIEN LLAMA. El camino de practica emite las preguntas por streaming
     * conforme el modelo las escribe, y el alumno puede empezar a responder antes de que
     * termine. Pero este control descarta, reescribe y reordena el lote AL FINAL. Si las
     * preguntas ya estan en pantalla, reordenarlas mueve las respuestas ya dadas a otra
     * pregunta, porque el cliente las guarda por numero de diapositiva. Con el control activo,
     * quien emite debe callarse hasta tener el lote definitivo.
     */
    public boolean estaActivo() {
        // El corrector cuenta: aunque el comite este apagado, el reescribe los enunciados DESPUES
        // de generarlos. Si se emite incremental, el alumno ve la pregunta original y un segundo
        // despues le cambia el texto en pantalla. Cualquiera de los dos que este encendido obliga
        // a callarse hasta tener el lote definitivo.
        return comiteHabilitado || correctorHabilitado || verificadorHabilitado;
    }

    @Value("${app.comite-preguntas.margen:3}")
    private int margenGeneracion;

    /**
     * Cuantos reactivos pedirle al modelo para poder entregar los que el alumno pidio.
     *
     * POR QUE HACE FALTA UN MARGEN. El comite descarta, y con razon: en una medicion real, de
     * cinco reactivos visuales aprobo dos. Si se le piden al modelo exactamente cinco, el alumno
     * recibe dos, y ademas su nota pasa a calcularse sobre dos preguntas, con lo que solo puede
     * sacar 0, 10 o 20. Pidiendo de mas, el descarte se absorbe y la evaluacion conserva el
     * tamano que el docente eligio.
     *
     * Se recorta despues al numero pedido, y como la lista ya viene ordenada por calidad, lo que
     * sobra es siempre lo peor del lote.
     */
    public int cantidadAGenerar(int pedidas) {
        if (comiteHabilitado) return Math.min(pedidas + margenGeneracion, maxLote);
        return verificadorHabilitado ? pedidas + margenVerificador : pedidas;
    }

    /**
     * Cuantos conceptos DISTINTOS cubre el lote, sobre el total de reactivos.
     *
     * POR QUE SE MIDE. El prompt exige que cada reactivo evalue un subtema distinto, pero eso
     * es una instruccion, no una garantia. Si cinco reactivos comparten concepto, la evaluacion
     * mide una sola cosa cinco veces y el alumno puede aprobar o suspender por un unico subtema.
     * Aqui no se descarta nada: quitar reactivos encogeria la evaluacion y la nota perderia
     * granularidad. Se mide, se registra y queda como indicador.
     *
     * Normaliza a minusculas y sin acentos para que "Signo linguistico" y "signo lingüístico"
     * cuenten como el mismo concepto, que es justo la repeticion disfrazada que interesa cazar.
     */
    public double coberturaDeConceptos(List<Object> preguntas) {
        if (preguntas == null || preguntas.isEmpty()) return 0.0;
        java.util.Set<String> distintos = new java.util.LinkedHashSet<>();
        int conConcepto = 0;
        for (Object p : preguntas) {
            if (!(p instanceof Map<?, ?> m)) continue;
            String c = texto((Map<String, Object>) m, "concepto");
            if (c == null || c.isBlank()) continue;
            conConcepto++;
            String norma = java.text.Normalizer.normalize(c.trim().toLowerCase(), java.text.Normalizer.Form.NFD)
                    .replaceAll("\\p{M}", "").replaceAll("\\s+", " ");
            distintos.add(norma);
        }
        return conConcepto == 0 ? 0.0 : (double) distintos.size() / conConcepto;
    }

    /** Una correccion por hacer: el reactivo, la instruccion y que pasa si el corrector falla. */
    private record CorreccionPendiente(Map<String, Object> reactivo, String instruccion,
                                       boolean descartarSiFalla) {}

    /** Resultado del control, para telemetria y para las metricas del panel. */
    public record Resumen(
            int recibidos,
            int aprobados,
            int corregidos,
            int descartados,
            double legibilidadAntes,
            double legibilidadDespues,
            String nivelInfleszDespues
    ) {}

    /**
     * Aplica el control sobre la lista de preguntas, modificandola en el sitio.
     *
     * @param preguntas   lista de mapas tal como los devuelve el generador; se modifica
     * @param tipoPregunta tipo del reactivo (para elegir la guarda determinista)
     * @param contexto     material de la semana; si viene vacio se omite el critico de contenido
     * @param nivelBloom   nivel solicitado al generador
     */
    public Resumen aplicar(List<Object> preguntas, String tipoPregunta, String contexto, String nivelBloom) {
        return aplicar(preguntas, tipoPregunta, contexto, nivelBloom, PerfilAudiencia.GENERAL);
    }

    /**
     * @param audiencia para quien se escribe: fija el umbral de legibilidad y el lenguaje que
     *                  pide el corrector. Ver PerfilAudiencia.
     */
    public Resumen aplicar(List<Object> preguntas, String tipoPregunta, String contexto, String nivelBloom,
                           PerfilAudiencia audiencia) {
        return aplicar(preguntas, tipoPregunta, contexto, nivelBloom, audiencia, topeRevisionMs);
    }

    /** @param topeMs cuando nadie está esperando, la revisión puede tomarse más tiempo. */
    @SuppressWarnings("unchecked")
    public Resumen aplicar(List<Object> preguntas, String tipoPregunta, String contexto, String nivelBloom,
                           PerfilAudiencia audiencia, long topeMs) {
        PerfilAudiencia a = audiencia == null ? PerfilAudiencia.GENERAL : audiencia;
        double umbral = a.umbralInfleszO(umbralLegibilidad);
        if (preguntas == null || preguntas.isEmpty()) {
            return new Resumen(0, 0, 0, 0, 0, 0, "sin datos");
        }
        int recibidos = preguntas.size();
        double legibilidadAntes = legibilidadMedia(preguntas);
        // Antes de verificar: el verificador juzga si la pregunta es autónoma contando su texto base.
        int sinTextoBase = TextoBaseGuard.depurarLote(preguntas, contexto);
        if (sinTextoBase > 0) log.info("[TEXTO BASE] {} textos base quitados por no salir del material", sinTextoBase);
        // Una pregunta que nombra a una persona del documento sin texto base recibe el pasaje que la presenta.
        int completadas = TextoBaseGuard.completarCasos(preguntas, contexto);
        if (completadas > 0) log.info("[TEXTO BASE] {} preguntas recibieron el pasaje que presenta el caso", completadas);
        // Una que remite a una tabla o a una experiencia de la ficha sin mostrarla no se puede responder.
        int sueltas = TextoBaseGuard.descartarReferenciasSueltas(preguntas);
        if (sueltas > 0) log.info("[TEXTO BASE] {} preguntas descartadas por remitir a una tabla o experiencia que no muestran", sueltas);
        if (preguntas.isEmpty()) return new Resumen(recibidos, 0, 0, 0, 0, 0, "todas remitían a partes del documento sin mostrarlas");

        if (!comiteHabilitado) {
            if (correctorHabilitado || verificadorHabilitado) {
                return sinComite(preguntas, tipoPregunta, contexto, nivelBloom, recibidos, legibilidadAntes, a, umbral, topeMs);
            }
            log.debug("[CALIDAD] Comite y corrector desactivados");
            return new Resumen(recibidos, recibidos, 0, 0, legibilidadAntes, legibilidadAntes,
                    metricas.nivelInflesz(legibilidadAntes));
        }
        if (recibidos > maxLote) {
            log.warn("[CALIDAD] Lote de {} reactivos supera el maximo de {}: se revisan los primeros",
                    recibidos, maxLote);
        }

        List<Map<String, Object>> mapas = new ArrayList<>();
        for (Object p : preguntas) {
            if (p instanceof Map<?, ?> m) mapas.add((Map<String, Object>) m);
        }
        List<Map<String, Object>> lote = mapas.subList(0, Math.min(mapas.size(), maxLote));

        List<ComiteDePreguntasService.ReactivoARevisar> aRevisar = lote.stream()
                .map(m -> new ComiteDePreguntasService.ReactivoARevisar(
                        texto(m, "enunciado"), texto(m, "respuesta_correcta"), opciones(m),
                        texto(m, "prompt_imagen")))
                .toList();

        List<ComiteDePreguntasService.Dictamen> dictamenes;
        try {
            dictamenes = comite.revisarLote(aRevisar, contexto, nivelBloom, a.instruccion(), null);
        } catch (Exception e) {
            // El control de calidad nunca deja al alumno sin evaluacion: si el comite falla
            // entero, las preguntas siguen su camino como antes de conectarlo.
            log.warn("[CALIDAD] El comite fallo; se entregan las preguntas sin revisar: {}", e.getMessage());
            return new Resumen(recibidos, recibidos, 0, 0, legibilidadAntes, legibilidadAntes,
                    metricas.nivelInflesz(legibilidadAntes));
        }

        // PRIMERA PASADA: decidir. No se llama al corrector todavia.
        //
        // POR QUE EN DOS PASADAS. Antes esto era un solo bucle que corregia sobre la marcha, y
        // cada correccion es una llamada al modelo. Con tres reactivos a corregir eran tres
        // viajes EN FILA: una medicion real dio 70.8 s de total contra 4.8 s de generacion.
        // Ahora se decide primero, se corrige todo en paralelo y se aplica despues.
        List<Map<String, Object>> aDescartar = new ArrayList<>();
        List<CorreccionPendiente> pendientes = new ArrayList<>();

        for (int i = 0; i < dictamenes.size() && i < lote.size(); i++) {
            ComiteDePreguntasService.Dictamen d = dictamenes.get(i);
            Map<String, Object> reactivo = lote.get(i);
            reactivo.put("puntuacion_comite", promedio(d.puntuaciones()));

            boolean legibilidadBaja = metricas.calcularPerspicuidadSzigriszt(texto(reactivo, "enunciado"))
                    < umbral;

            if (d.aprobada() && !legibilidadBaja) continue;

            if (d.aprobada() && legibilidadBaja) {
                // Aprobada: se queda con o sin correccion, asi que no entra en aDescartar.
                pendientes.add(new CorreccionPendiente(reactivo,
                        "El enunciado resulta dificil de leer para " + a.descripcion() + ". "
                        + "Simplificalo sin cambiar lo que mide.", false));
                continue;
            }

            if (soloEsDeForma(d) && correctorHabilitado) {
                // Rechazada solo por forma: si la correccion falla, se descarta.
                pendientes.add(new CorreccionPendiente(reactivo, d.instruccionesDeCorreccion(), true));
                continue;
            }
            aDescartar.add(reactivo);
        }

        // SEGUNDA PASADA: corregir en paralelo y aplicar.
        int corregidos = 0;
        if (!pendientes.isEmpty()) {
            List<CompletableFuture<Boolean>> tareas = pendientes.stream()
                    .map(pc -> CompletableFuture.supplyAsync(
                            () -> intentarCorregir(pc.reactivo(), tipoPregunta, pc.instruccion()), com.example.tallerintegrador.seguridad.HilosDeEspera.EJECUTOR))
                    .toList();

            for (int i = 0; i < pendientes.size(); i++) {
                CorreccionPendiente pc = pendientes.get(i);
                boolean ok;
                try {
                    ok = tareas.get(i).join();
                } catch (Exception e) {
                    log.warn("[CALIDAD] La correccion no termino: {}", e.getMessage());
                    ok = false;
                }
                if (ok) {
                    corregidos++;
                } else if (pc.descartarSiFalla()) {
                    aDescartar.add(pc.reactivo());
                }
            }
        }

        preguntas.removeIf(p -> p instanceof Map<?, ?> m && aDescartar.contains(m));
        ordenarPorCalidad(preguntas);

        double legibilidadDespues = legibilidadMedia(preguntas);
        log.info("[COBERTURA] {} conceptos distintos por reactivo entregado",
                String.format("%.2f", coberturaDeConceptos(preguntas)));
        Resumen resumen = new Resumen(recibidos, preguntas.size(), corregidos, aDescartar.size(),
                legibilidadAntes, legibilidadDespues, metricas.nivelInflesz(legibilidadDespues));
        log.info("[CALIDAD] {} recibidos · {} entregados · {} corregidos · {} descartados · "
                        + "legibilidad {} -> {} ({})",
                resumen.recibidos(), resumen.aprobados(), resumen.corregidos(), resumen.descartados(),
                resumen.legibilidadAntes(), resumen.legibilidadDespues(), resumen.nivelInfleszDespues());
        return resumen;
    }

    /**
     * Un rechazo es "solo de forma" cuando el critico de forma puntuo por debajo del minimo y
     * los otros dos aprobaron. Si contenido o pedagogico objetaron, se regenera: reescribir la
     * redaccion de un reactivo cuya respuesta esta mal es maquillarlo.
     */
    private boolean soloEsDeForma(ComiteDePreguntasService.Dictamen d) {
        Map<String, Integer> p = d.puntuaciones();
        if (p.containsKey("estructura")) return true; // rechazo determinista por referencia
        Integer forma = p.get("forma");
        if (forma == null || forma >= 3) return false;
        for (Map.Entry<String, Integer> e : p.entrySet()) {
            if (e.getKey().equals("forma")) continue;
            if (e.getValue() != null && e.getValue() >= 0 && e.getValue() < 3) return false;
        }
        return true;
    }

    /** Pide la reescritura, la verifica y solo entonces la aplica. */
    /** Instruccion fija para el modo sin comite: simplificar sin tocar lo que el reactivo mide. */
    /** Cuando la correcta se delata por larga: no se toca el contenido, se emparejan. */
    private static final String INSTRUCCION_LONGITUD = """
            La alternativa correcta es bastante mas larga que las demas y eso la delata: el
            alumno puede acertar eligiendo la mas extensa sin conocer el tema.

            EMPAREJA LA EXTENSION DE LAS CUATRO ALTERNATIVAS. No cambies cual es la correcta ni
            lo que dice cada una: desarrolla los distractores con el mismo grado de detalle y
            precision que la correcta, o condensa la correcta sin perder lo que la hace correcta.
            Los distractores deben seguir siendo claramente incorrectos para quien domina el
            tema, pero plausibles para quien no.

            El enunciado no se toca salvo que tenga un problema de redaccion evidente.""";

    private static final String INSTRUCCION_CLARIDAD = """
            Mejora la REDACCION del enunciado para que %s
            entienda sin esfuerzo QUE se le esta pidiendo.

            EL OBJETIVO NO ES SIMPLIFICAR, ES ACLARAR. No busques un enunciado mas corto ni mas
            facil: busca uno mejor escrito. Si hace falta ANADIR palabras para que la tarea quede
            inequivoca, anadelas; un enunciado mas largo y claro es mejor que uno breve y ambiguo.

            QUE SI DEBES ARREGLAR:
              - Sintaxis enredada, subordinadas encadenadas y orden confuso de las ideas.
              - Ambiguedad sobre que se pide exactamente.
              - Jerga innecesaria: si un termino tecnico NO es el contenido evaluado, sustituyelo
                por su equivalente comun.
              - Palabras poco frecuentes para esa edad: si NO son el contenido evaluado, cambialas
                por otras de uso comun.

            QUE NO PUEDES TOCAR:
              - El VERBO COGNITIVO y el marco de la pregunta. Si pide analizar, comparar,
                justificar, explicar por que o plantear una hipotesis, la version reescrita debe
                seguir pidiendo exactamente eso, con esa misma exigencia.
              - La terminologia que ES el contenido evaluado. Si el reactivo mide si el alumno
                conoce 'participio' o 'perifrasis verbal', esas palabras se quedan: cambiarlas
                por un sinonimo coloquial destruye lo que la pregunta mide.
              - La respuesta correcta, las alternativas, las negaciones, los cuantificadores y
                las cifras.

            Convertir '¿que hipotesis explica mejor...?' en '¿para que sirve...?' NO es aclarar:
            es rebajar la pregunta de Analizar a Comprender, y esta terminantemente prohibido.

            Si el enunciado ya esta bien redactado, devuelvelo TAL CUAL sin cambios.""";

    /**
     * Simplificacion de todos los reactivos, sin comite que los juzgue.
     *
     * QUE ES ESTO. Es simplificacion automatica de texto (automatic text simplification) con
     * preservacion de significado: se reescribe para que se lea mejor y una guarda determinista
     * verifica que no se haya alterado lo que el reactivo mide. La bibliografia reciente sobre
     * simplificacion con modelos de lenguaje evalua justo ese par, legibilidad y fidelidad, y
     * recomienda revision humana posterior; aqui la guarda cubre la fidelidad y el docente la
     * revision.
     *
     * SOLO LO QUE LO NECESITA. Se corrige lo que queda bajo el umbral de legibilidad de su ciclo
     * o lo que delata la respuesta por su longitud: una llamada por pregunta ya legible era
     * tiempo de espera a cambio de nada.
     *
     * DIFERENCIA CON EL MODO CON COMITE. El estilo nunca descarta: si la reescritura no pasa la
     * guarda, se conserva el original. Solo descarta el verificador, y solo si la respuesta
     * marcada no se sostiene en el material. Corre en paralelo con las correcciones.
     */
    private Resumen sinComite(List<Object> preguntas, String tipoPregunta, String contexto, String nivelBloom,
                              int recibidos, double legibilidadAntes,
                              PerfilAudiencia audiencia, double umbral, long topeMs) {
        String instruccionClaridad = INSTRUCCION_CLARIDAD.formatted(audiencia.descripcion());
        java.util.Set<String> terminosTema = terminosDelMaterial(contexto);
        long bajoUmbralAntes = bajoUmbral(preguntas, umbral, terminosTema);
        List<Map<String, Object>> reactivos = new ArrayList<>();
        for (Object p : preguntas) {
            if (p instanceof Map<?, ?> m) reactivos.add((Map<String, Object>) m);
        }

        // Personas y casos del documento: una pregunta que los nombra sin texto base se revisa aparte.
        java.util.Set<String> nombresDelMaterial = TextoBaseGuard.nombresDelMaterial(contexto);
        CompletableFuture<Map<Integer, VerificadorDeLote.VerificacionDeReactivo>> verificacion =
                verificadorHabilitado && contexto != null && !contexto.isBlank()
                        ? conTope(CompletableFuture.supplyAsync(() -> verificar(reactivos, contexto, nombresDelMaterial, tipoPregunta), com.example.tallerintegrador.seguridad.HilosDeEspera.EJECUTOR), SIN_VERIFICACION, topeMs)
                        : CompletableFuture.completedFuture(Map.of());
        // El resolvedor y el redactor leen copias: así el redactor no cambia lo que el resolvedor
        // está leyendo, y la decisión se toma sobre la pregunta tal como se generó.
        List<Map<String, Object>> copias = reactivos.stream().map(r -> (Map<String, Object>) new LinkedHashMap<>(r)).toList();
        CompletableFuture<Map<Integer, ResolvedorCiego.Resolucion>> resolucion =
                resolvedorHabilitado && resolvedor != null
                        ? conTope(CompletableFuture.supplyAsync(() -> resolver(copias, tipoPregunta, contexto), com.example.tallerintegrador.seguridad.HilosDeEspera.EJECUTOR), SIN_RESOLUCION, topeMs)
                        : CompletableFuture.completedFuture(Map.of());
        boolean dosEtapas = enDosEtapas() && audiencia.esConocido();
        // Si se acaba el tiempo durante la segunda vuelta, se usa lo que ya pasó la primera.
        java.util.concurrent.atomic.AtomicReference<Map<Integer, Candidato>> parcial = new java.util.concurrent.atomic.AtomicReference<>(Map.of());
        long inicioRedaccion = System.currentTimeMillis();
        CompletableFuture<Map<Integer, Candidato>> redaccion = dosEtapas
                ? conTope(CompletableFuture.supplyAsync(() -> redactar(copias, tipoPregunta, audiencia, contexto, umbral, parcial, inicioRedaccion, topeMs),
                        com.example.tallerintegrador.seguridad.HilosDeEspera.EJECUTOR), null, topeMs)
                        .thenApply(m -> m == null ? parcial.get() : m)
                : CompletableFuture.completedFuture(Map.of());
        AtomicBoolean revisionCerrada = new AtomicBoolean(false);

        // La instruccion depende del defecto: si la correcta se delata por su longitud, lo que
        // hay que arreglar son las alternativas, no el enunciado. En dos etapas el redactor
        // reescribe todo el lote, y el corrector no se usa.
        List<CompletableFuture<Boolean>> tareas = reactivos.stream()
                .filter(r -> !dosEtapas && correctorHabilitado && necesitaCorreccion(r, umbral, audiencia, contexto))
                .map(r -> conTope(CompletableFuture.supplyAsync(() -> intentarCorregir(r, tipoPregunta,
                        ReactivoOpcionMultipleGuard.respuestaSeDelataPorLongitud(r)
                                ? INSTRUCCION_LONGITUD
                                : conVocabulario(instruccionClaridad, r, audiencia, contexto), revisionCerrada), com.example.tallerintegrador.seguridad.HilosDeEspera.EJECUTOR), Boolean.FALSE, topeMs))
                .toList();

        int corregidos = 0;
        for (CompletableFuture<Boolean> tarea : tareas) {
            try {
                if (tarea.join()) corregidos++;
            } catch (Exception e) {
                log.warn("[CALIDAD] Una correccion de estilo no termino: {}", e.getMessage());
            }
        }

        Map<Integer, VerificadorDeLote.VerificacionDeReactivo> verificaciones = verificacion.join();
        Map<Integer, ResolvedorCiego.Resolucion> resoluciones = resolucion.join();
        // Antes el tope vencido no dejaba rastro: de C8 a C14 el resolvedor descartó 1 pregunta en
        // unos 120 lotes y no se podía saber si respondía o se quedaba sin tiempo.
        if (verificaciones == SIN_VERIFICACION) log.warn("[VERIFICADOR] Sin respuesta dentro del tope de {} ms: el lote sigue sin verificar", topeMs);
        if (resoluciones == SIN_RESOLUCION) log.warn("[RESOLVEDOR] Sin respuesta dentro del tope de {} ms: el lote sigue sin resolver", topeMs);
        if (resolvedorHabilitado && resolvedor != null && resoluciones != SIN_RESOLUCION) {
            log.info("[RESOLVEDOR] {} resoluciones para {} reactivos", resoluciones.size(), reactivos.size());
        }
        corregidos += aplicarRedaccion(reactivos, redaccion.join(), tipoPregunta);
        if (dosEtapas) corregidos += emparejarLargos(reactivos, tipoPregunta, revisionCerrada, inicioRedaccion, topeMs);
        // Una correccion que llegue despues del tope ya no puede tocar lo que se esta entregando.
        synchronized (revisionCerrada) {
            revisionCerrada.set(true);
        }
        int descartados = aplicarVerificacion(preguntas, reactivos, verificaciones, resoluciones, tipoPregunta, nivelBloom, nombresDelMaterial)
                + descartarFueraDeNivel(preguntas, audiencia, contexto);
        restaurarTildes(preguntas, contexto);
        corregirOrtografia(preguntas, tipoPregunta);

        double legibilidadDespues = legibilidadMedia(preguntas);
        log.info("[COBERTURA] {} conceptos distintos por reactivo entregado",
                String.format("%.2f", coberturaDeConceptos(preguntas)));
        log.info("[CALIDAD] " + (dosEtapas ? "Dos etapas" : "Solo corrector") + " · {} reactivos · {} reescritos · legibilidad {} -> {} ({}) · "
                        + "ciclo {} umbral {}: {} -> {} bajo el umbral",
                recibidos, corregidos, legibilidadAntes, legibilidadDespues,
                metricas.nivelInflesz(legibilidadDespues), audiencia.ciclo() == null ? "?" : audiencia.ciclo(),
                umbral, bajoUmbralAntes, bajoUmbral(preguntas, umbral, terminosTema));
        return new Resumen(recibidos, recibidos - descartados, corregidos, descartados,
                legibilidadAntes, legibilidadDespues, metricas.nivelInflesz(legibilidadDespues));
    }

    /**
     * Último recurso contra la clave delatada por su largo: si después del redactor la correcta
     * sigue siendo bastante más larga, el corrector empareja las alternativas. Solo con tiempo de
     * sobra, es decir, al preparar el banco y no con el alumno esperando.
     */
    private int emparejarLargos(List<Map<String, Object>> reactivos, String tipoPregunta, AtomicBoolean revisionCerrada,
                                long inicio, long topeMs) {
        if (!correctorHabilitado) return 0;
        long restante = topeMs > 0 ? topeMs - (System.currentTimeMillis() - inicio) : 0;
        if (topeMs > 0 && restante < TOPE_MINIMO_SEGUNDA_VUELTA_MS / 2) return 0;
        List<CompletableFuture<Boolean>> tareas = reactivos.stream()
                .filter(r -> !esRubrica(r, tipoPregunta) && ReactivoOpcionMultipleGuard.claveDelataPorLargo(r))
                .map(r -> conTope(CompletableFuture.supplyAsync(() -> intentarCorregir(r, tipoPregunta,
                        INSTRUCCION_LONGITUD + "\n\n" + ReactivoOpcionMultipleGuard.explicarLargo(opciones(r), texto(r, "respuesta_correcta")),
                        revisionCerrada), com.example.tallerintegrador.seguridad.HilosDeEspera.EJECUTOR), Boolean.FALSE, restante))
                .toList();
        int arreglados = 0;
        for (var t : tareas) {
            try {
                if (t.join()) arreglados++;
            } catch (Exception e) {
                log.debug("[CALIDAD] Un emparejado de largos no terminó: {}", e.getMessage());
            }
        }
        if (!tareas.isEmpty()) log.info("[CALIDAD] Clave más larga que las demás: {} de {} emparejadas por el corrector", arreglados, tareas.size());
        return arreglados;
    }

    /** Marcas de "se acabó el tiempo": instancias propias para distinguirlas de un resultado vacío. */
    private static final Map<Integer, VerificadorDeLote.VerificacionDeReactivo> SIN_VERIFICACION = java.util.Collections.unmodifiableMap(new java.util.HashMap<>());
    private static final Map<Integer, ResolvedorCiego.Resolucion> SIN_RESOLUCION = java.util.Collections.unmodifiableMap(new java.util.HashMap<>());

    private <V> CompletableFuture<V> conTope(CompletableFuture<V> tarea, V siSeAcaba, long topeMs) {
        return topeMs > 0 ? tarea.completeOnTimeout(siSeAcaba, topeMs, TimeUnit.MILLISECONDS) : tarea;
    }

    /**
     * En primaria no se entrega un término técnico que ni el material enseña ni pertenece al
     * español corriente, como "sintagma". La lista de frecuencias sale de subtítulos y castiga
     * palabras escolares ("verbo", "identifica"), así que aquí solo cuentan las ausentes de ella.
     */
    @SuppressWarnings("unchecked")
    private int descartarFueraDeNivel(List<Object> preguntas, PerfilAudiencia audiencia, String contexto) {
        if (vocabulario == null || !audiencia.esConocido() || audiencia.secundaria()) return 0;
        List<Object> fuera = preguntas.stream().filter(p -> {
            if (!(p instanceof Map<?, ?> m)) return false;
            Map<String, Object> r = (Map<String, Object>) m;
            String alternativas = esRubrica(r, null) ? "" : " " + String.join(". ", opciones(r));
            return !vocabulario.desconocidasPara(texto(r, "enunciado") + alternativas, contexto).isEmpty();
        }).toList();
        if (fuera.isEmpty() || fuera.size() >= preguntas.size()) return 0;
        log.info("[CALIDAD] {} reactivos descartados por vocabulario fuera del nivel", fuera.size());
        preguntas.removeAll(fuera);
        return fuera.size();
    }

    private static final java.util.regex.Pattern PALABRA_LARGA = java.util.regex.Pattern.compile("\\p{L}{5,}");

    private static String sinTildes(String palabra) {
        return palabra.toLowerCase().replace('á', 'a').replace('é', 'e').replace('í', 'i')
                .replace('ó', 'o').replace('ú', 'u').replace('ü', 'u');
    }

    /** Palabras que el material escribe siempre con tilde; la clave es su forma sin ella. */
    /**
     * Palabras que existen con tilde y sin ella ("válida" y el verbo "valida"): el material no
     * dice cuál corresponde en la pregunta, así que no se tocan. Se detectó con "lo cual válida
     * la hipótesis" en la muestra para el juicio de expertos (23/11/2026).
     */
    static final java.util.Set<String> AMBIGUAS = java.util.Set.of(
            "valida", "valido", "practica", "practico", "publica", "publico", "critica", "critico",
            "calculo", "limite", "limites", "numero", "termino", "deposito", "liquido", "animo",
            "estimulo", "continuo", "ultimo", "especifico", "equivoco", "intimo", "medico", "transito",
            "habito", "genero", "ejercito", "domestico", "interprete", "participe");

    static Map<String, String> tildesDelMaterial(String material) {
        Map<String, String> tildes = new java.util.HashMap<>();
        java.util.Set<String> sinTilde = new java.util.HashSet<>();
        java.util.regex.Matcher m = PALABRA_LARGA.matcher(material);
        while (m.find()) {
            String palabra = m.group().toLowerCase();
            String clave = sinTildes(palabra);
            if (clave.equals(palabra)) sinTilde.add(clave);
            else tildes.put(clave, palabra);
        }
        tildes.keySet().removeAll(sinTilde);
        tildes.keySet().removeAll(AMBIGUAS);
        return tildes;
    }

    /** El modelo a veces devuelve "oracion" o "nucleo": en un curso de Comunicación no se puede. */
    static String conTildes(String texto, Map<String, String> tildes) {
        if (texto == null || tildes.isEmpty()) return texto;
        return PALABRA_LARGA.matcher(texto).replaceAll(r -> {
            String palabra = r.group();
            String acentuada = tildes.get(palabra);
            if (acentuada == null && !palabra.isEmpty() && Character.isUpperCase(palabra.charAt(0))) {
                acentuada = tildes.get(palabra.toLowerCase());
                if (acentuada != null) acentuada = Character.toUpperCase(acentuada.charAt(0)) + acentuada.substring(1);
            }
            return java.util.regex.Matcher.quoteReplacement(acentuada == null ? palabra : acentuada);
        });
    }

    @SuppressWarnings("unchecked")
    private void restaurarTildes(List<Object> preguntas, String contexto) {
        if (contexto == null || contexto.isBlank()) return;
        Map<String, String> tildes = tildesDelMaterial(contexto);
        for (Object p : preguntas) {
            if (!(p instanceof Map<?, ?> m)) continue;
            Map<String, Object> r = (Map<String, Object>) m;
            for (String campo : List.of("enunciado", "respuesta_correcta", "justificacion_pregunta")) {
                if (r.get(campo) instanceof String s) r.put(campo, conTildes(s, tildes));
            }
            if (r.get("opciones_o_respuesta") instanceof List<?> lista) {
                r.put("opciones_o_respuesta", lista.stream().map(o -> (Object) conTildes(String.valueOf(o), tildes)).toList());
            }
        }
    }

    /** Tildes con LanguageTool, si está configurado. La clave sigue a su alternativa corregida. */
    @SuppressWarnings("unchecked")
    private void corregirOrtografia(List<Object> preguntas, String tipoPregunta) {
        if (ortografia == null || !ortografia.activo()) return;
        for (Object p : preguntas) {
            if (!(p instanceof Map<?, ?> m)) continue;
            Map<String, Object> r = (Map<String, Object>) m;
            int clave = indiceDeLaClave(r, tipoPregunta);
            r.put("enunciado", ortografia.corregirTildes(texto(r, "enunciado")));
            if (esRubrica(r, tipoPregunta)) continue;
            List<String> lista = opciones(r).stream().map(ortografia::corregirTildes).toList();
            if (lista.isEmpty()) continue;
            r.put("opciones_o_respuesta", lista);
            if (clave > 0) r.put("respuesta_correcta", lista.get(clave - 1));
        }
    }

    private boolean necesitaCorreccion(Map<String, Object> reactivo, double umbral, PerfilAudiencia audiencia, String contexto) {
        return ReactivoOpcionMultipleGuard.respuestaSeDelataPorLongitud(reactivo)
                || metricas.calcularPerspicuidadSzigriszt(texto(reactivo, "enunciado")) < umbral
                || alternativasDificiles(reactivo, umbral)
                || rarasParaLaEdad(reactivo, audiencia, contexto).size() >= (audiencia.secundaria() ? 2 : 1);
    }

    /** Con pocas palabras el indice no dice nada: solo se miden alternativas con texto suficiente. */
    private boolean alternativasDificiles(Map<String, Object> reactivo, double umbral) {
        if (esRubrica(reactivo, null)) return false;
        String unidas = String.join(". ", opciones(reactivo));
        return unidas.split("\\s+").length >= PALABRAS_MINIMAS_ALTERNATIVAS
                && metricas.calcularPerspicuidadSzigriszt(unidas) < umbral;
    }

    private List<String> rarasParaLaEdad(Map<String, Object> reactivo, PerfilAudiencia audiencia, String contexto) {
        if (vocabulario == null) return List.of();
        String alternativas = esRubrica(reactivo, null) ? "" : " " + String.join(". ", opciones(reactivo));
        return vocabulario.rarasPara(texto(reactivo, "enunciado") + alternativas, audiencia.ciclo(), contexto);
    }

    private String conVocabulario(String instruccion, Map<String, Object> reactivo, PerfilAudiencia audiencia, String contexto) {
        List<String> raras = rarasParaLaEdad(reactivo, audiencia, contexto);
        return raras.isEmpty() ? instruccion : instruccion
                + "\n\nEstas palabras pueden ser dificiles para esa edad: " + String.join(", ", raras)
                + ". Cambialas por otras de uso comun sin alterar lo que la pregunta mide.";
    }

    /** En una pregunta abierta este campo es el criterio de calificacion, no alternativas. */
    private boolean esRubrica(Map<String, Object> reactivo, String tipoPregunta) {
        if ("ABIERTA".equalsIgnoreCase(tipoPregunta)) return true;
        List<String> lista = opciones(reactivo);
        return lista.size() == 1 || (!lista.isEmpty() && lista.get(0).trim().matches("(?iu)^r[uú]brica\\s*:.*"));
    }

    /** Material que recibe el verificador: alcanza los fragmentos recuperados para la generacion. */
    private static final int MAX_MATERIAL_VERIFICADOR = 20_000;
    /** Marca de un reactivo que el verificador rechazó pero se conservó porque rechazó todo su lote. */
    public static final String RECHAZADA_POR_VERIFICADOR = "rechazada_por_verificador";
    /**
     * Marca de un reactivo que el verificador revisó de verdad. Sin ella no se sabe si un reactivo
     * pasó la verificación o si el verificador no respondió a tiempo: en C10, 16 de 24 preguntas de
     * opción múltiple quedaron sin nivel estimado. El banco descarta las que no la traen.
     */
    public static final String VERIFICADO = "verificado";
    private static final int PALABRAS_MINIMAS_ALTERNATIVAS = 12;

    /** Si el verificador falla, se entrega sin verificar: es mejor que dejar al alumno sin evaluacion. */
    /**
     * Verifica una pregunta reparada en el banco, fuera del lote. Estricto: si el verificador no
     * responde, la pregunta no pasa (una reparación sin revisar es justo lo que hay que evitar).
     */
    public boolean verificarReparada(Map<String, Object> reactivo, String contexto, String tipoPregunta) {
        if (!verificadorHabilitado || verificador == null) return true;
        if (contexto == null || contexto.isBlank()) return false;
        VerificadorDeLote.VerificacionDeReactivo v = verificar(List.of(reactivo), contexto, java.util.Set.of(), tipoPregunta).get(1);
        if (v == null || !v.respuestaSustentada() || Boolean.FALSE.equals(v.autonoma()) || Boolean.FALSE.equals(v.alternativasCreibles())) {
            log.info("[REPARACION] El verificador rechazó la pregunta reparada: {}", v == null ? "sin respuesta" : v.evidencia());
            return false;
        }
        reactivo.put(VERIFICADO, true);
        return true;
    }

    private Map<Integer, VerificadorDeLote.VerificacionDeReactivo> verificar(List<Map<String, Object>> reactivos, String contexto,
                                                                         java.util.Set<String> nombres, String tipoPregunta) {
        StringBuilder listado = new StringBuilder("MATERIAL:\n")
                .append(contexto, 0, Math.min(contexto.length(), MAX_MATERIAL_VERIFICADOR)).append("\n\nREACTIVOS:\n");
        for (int i = 0; i < reactivos.size(); i++) {
            Map<String, Object> r = reactivos.get(i);
            listado.append("[id ").append(i + 1).append("] ").append(conTextoBase(r)).append(detalleParaVerificar(r, tipoPregunta));
            List<String> casos = TextoBaseGuard.casosSinTextoBase(r, nombres);
            if (!casos.isEmpty()) listado.append("\nNOMBRA SIN TEXTO BASE: ").append(String.join(", ", casos));
            listado.append("\n\n");
        }
        try {
            Map<Integer, VerificadorDeLote.VerificacionDeReactivo> porId = new LinkedHashMap<>();
            long inicio = System.currentTimeMillis();
            for (VerificadorDeLote.VerificacionDeReactivo v : verificador.verificar(listado.toString()).content().verificaciones()) {
                porId.put(v.id(), v);
            }
            log.info("[VERIFICADOR] Respondió en {} ms: {} verificaciones para {} reactivos", System.currentTimeMillis() - inicio, porId.size(), reactivos.size());
            return porId;
        } catch (Exception e) {
            log.warn("[VERIFICADOR] No respondio; el lote se entrega sin verificar: {}", e.getMessage());
            return Map.of();
        }
    }

    int aplicarVerificacion(List<Object> preguntas, List<Map<String, Object>> reactivos,
                            Map<Integer, VerificadorDeLote.VerificacionDeReactivo> verificaciones,
                            Map<Integer, ResolvedorCiego.Resolucion> resoluciones,
                            String tipoPregunta, String nivelBloom) {
        return aplicarVerificacion(preguntas, reactivos, verificaciones, resoluciones, tipoPregunta, nivelBloom, java.util.Set.of());
    }

    int aplicarVerificacion(List<Object> preguntas, List<Map<String, Object>> reactivos,
                            Map<Integer, VerificadorDeLote.VerificacionDeReactivo> verificaciones,
                            Map<Integer, ResolvedorCiego.Resolucion> resoluciones,
                            String tipoPregunta, String nivelBloom, java.util.Set<String> nombres) {
        if (verificaciones.isEmpty() && resoluciones.isEmpty()) return 0;
        List<Map<String, Object>> sinSustento = new ArrayList<>();
        int nivelDistinto = 0, desacuerdos = 0;
        for (int i = 0; i < reactivos.size(); i++) {
            Map<String, Object> r = reactivos.get(i);
            VerificadorDeLote.VerificacionDeReactivo v = verificaciones.get(i + 1);
            if (v != null) {
                r.put(VERIFICADO, true);
                // Se compara el dominio de TIMSS, no el nivel de Bloom: ver DominioCognitivo.
                var pedido = com.example.tallerintegrador.service.ia.DominioCognitivo.de(nivelBloom);
                var estimado = com.example.tallerintegrador.service.ia.DominioCognitivo.de(String.valueOf(v.nivelBloomEstimado()));
                r.put("nivel_bloom_estimado", v.nivelBloomEstimado());
                if (pedido != null) r.put("dominio_cognitivo", pedido.nombre());
                if (estimado != null) r.put("dominio_estimado", estimado.nombre());
                if (pedido != null && estimado != null && pedido != estimado) nivelDistinto++;
                if (!v.respuestaSustentada()) {
                    log.info("[VERIFICADOR] Reactivo descartado: la respuesta no se sostiene en el material. Evidencia: {}", v.evidencia());
                    sinSustento.add(r);
                    continue;
                }
                // En una pregunta sobre una lectura ("el autor", "el narrador", "el texto") la respuesta
                // tiene que estar en el fragmento: eso es comprender lo leído. C27 (02/12/2026,
                // Comunicación): se quitó el fragmento 51 veces y el Lector descartó luego 21 preguntas
                // por no entenderse sin la lectura. El control de nivel se ocupa de las demasiado literales.
                if (v.regalaRespuesta() && r.containsKey(TextoBaseGuard.CAMPO) && TextoBaseGuard.mencionaLectura(r)) {
                    log.info("[VERIFICADOR] El fragmento contiene la respuesta, pero es una pregunta de lectura: se conserva: {}",
                            texto(r, "enunciado"));
                } else if (v.regalaRespuesta() && r.containsKey(TextoBaseGuard.CAMPO)) {
                    // El texto base explica lo que se evalúa. Sin él, una pregunta sobre conceptos se
                    // sostiene sola; una que nombra un caso del documento ya no, y se descarta.
                    r.remove(TextoBaseGuard.CAMPO);
                    List<String> casos = new ArrayList<>(TextoBaseGuard.casosSinTextoBase(r, nombres));
                    casos.addAll(TextoBaseGuard.referenciasSinTextoBase(r));
                    log.info("[VERIFICADOR] El texto base regalaba la respuesta; {}: {}", casos.isEmpty()
                            ? "se quita el texto y la pregunta sigue" : "la pregunta nombra " + casos + " y se descarta", texto(r, "enunciado"));
                    if (!casos.isEmpty()) {
                        sinSustento.add(r);
                        continue;
                    }
                }
                // Sin alternativas (corrección de errores, abierta) su credibilidad no aplica.
                boolean sinAlternativas = "DETECCION_ERRORES".equalsIgnoreCase(tipoPregunta) || esRubrica(r, tipoPregunta);
                if (Boolean.FALSE.equals(v.autonoma()) || (!sinAlternativas && Boolean.FALSE.equals(v.alternativasCreibles()))) {
                    log.info("[VERIFICADOR] Reactivo descartado por su forma (alternativas creíbles: {}, autónoma: {}): {}",
                            sinAlternativas ? "no aplica" : v.alternativasCreibles(), v.autonoma(), texto(r, "enunciado"));
                    sinSustento.add(r);
                    continue;
                }
            }
            ResolvedorCiego.Resolucion s = resoluciones.get(i + 1);
            int clave = indiceDeLaClave(r, tipoPregunta);
            if (s != null && clave > 0 && s.discrepaCon(clave)) {
                desacuerdos++;
                log.info("[RESOLVEDOR] Reactivo descartado: la clave es {} y resolviendo sin verla salio {} (unica: {}). {} | {}",
                        clave, s.eleccion(), s.unicaDefendible(), s.motivo(), texto(r, "enunciado"));
                sinSustento.add(r);
            }
        }
        log.info("[VERIFICADOR] {} reactivos · nivel solicitado {} · {} con otro nivel estimado · {} descartados · {} en desacuerdo con el resolvedor ciego",
                reactivos.size(), nivelBloom, nivelDistinto, sinSustento.size(), desacuerdos);
        // Rechazar el lote entero suele ser un fallo de la revision, no de todas las preguntas.
        if (sinSustento.size() >= preguntas.size()) {
            // Se marcan: quien no tiene apuro (el banco) las descarta y repone; la charla en vivo las usa.
            sinSustento.forEach(r -> r.put(RECHAZADA_POR_VERIFICADOR, true));
            log.warn("[VERIFICADOR] Rechazo todo el lote: se conserva para no dejar al alumno sin evaluacion (marcado como rechazado)");
            return 0;
        }
        preguntas.removeAll(sinSustento);
        return sinSustento.size();
    }

    /** Posición de la clave entre las alternativas, desde 1; 0 si no se puede resolver a ciegas. */
    int indiceDeLaClave(Map<String, Object> reactivo, String tipoPregunta) {
        if (esRubrica(reactivo, tipoPregunta) || "DETECCION_ERRORES".equalsIgnoreCase(tipoPregunta)) return 0;
        List<String> lista = opciones(reactivo);
        String clave = normal(texto(reactivo, "respuesta_correcta"));
        if (lista.size() < 2 || clave.isBlank()) return 0;
        for (int i = 0; i < lista.size(); i++) if (normal(lista.get(i)).equals(clave)) return i + 1;
        String claveSinEtiqueta = clave.replaceFirst("^[a-z]\\s*[).:-]\\s*", "");
        for (int i = 0; i < lista.size(); i++) {
            if (normal(lista.get(i)).replaceFirst("^[a-z]\\s*[).:-]\\s*", "").equals(claveSinEtiqueta)) return i + 1;
        }
        return 0;
    }

    /**
     * Lo que el verificador debe comprobar según el tipo. En corrección de errores no hay
     * alternativas: antes se le mostraban los errores como si lo fueran y juzgaba su credibilidad
     * (en C6 rechazó por eso un lote entero). Ahora ve qué palabras son los errores y qué
     * corrección se espera para cada una.
     */
    String detalleParaVerificar(Map<String, Object> r, String tipoPregunta) {
        if ("DETECCION_ERRORES".equalsIgnoreCase(tipoPregunta)) {
            return "\nTIPO: corrección de errores. ERRORES QUE EL ALUMNO DEBE ENCONTRAR EN EL PÁRRAFO: " + String.join(" | ", opciones(r))
                    + "\nCORRECCIÓN DE CADA ERROR, EN EL MISMO ORDEN: " + texto(r, "respuesta_correcta");
        }
        if (esRubrica(r, tipoPregunta)) {
            return "\nTIPO: pregunta abierta. RÚBRICA: " + String.join(" | ", opciones(r))
                    + "\nRESPUESTA ESPERADA: " + texto(r, "respuesta_correcta");
        }
        return "\nALTERNATIVAS: " + String.join(" | ", opciones(r)) + "\nRESPUESTA MARCADA: " + texto(r, "respuesta_correcta");
    }

    /**
     * Lo que lee el resolvedor. En una pregunta de lectura con fragmento se le pide responder solo
     * con el fragmento: con el material entero a la vista coincidía con el generador (C28 y C29,
     * 03/12/2026: 0 descartes) y dejó pasar en 1941 una clave que el fragmento no dice.
     */
    String paraResolver(Map<String, Object> r) {
        if (texto(r, TextoBaseGuard.CAMPO).isBlank() || !TextoBaseGuard.mencionaLectura(r)) return conTextoBase(r);
        return "PREGUNTA DE LECTURA (responde solo con su texto base). " + conTextoBase(r);
    }

    /** El enunciado tal como lo ve el alumno: con el texto base encima, si lo trae. */
    String conTextoBase(Map<String, Object> r) {
        String base = texto(r, TextoBaseGuard.CAMPO);
        return base.isBlank() ? texto(r, "enunciado")
                : "TEXTO BASE (el estudiante lo lee encima de la pregunta): " + base + "\nPREGUNTA: " + texto(r, "enunciado");
    }

    private static String normal(String s) {
        return java.text.Normalizer.normalize(s == null ? "" : s.trim().toLowerCase(), java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replaceAll("\\s+", " ");
    }

    private String material(String contexto) {
        return contexto == null || contexto.isBlank() ? "(sin material: usa lo que sabe un docente del área)"
                : contexto.substring(0, Math.min(contexto.length(), MAX_MATERIAL_VERIFICADOR));
    }

    /** Si el resolvedor falla, no descarta nada: es una revisión adicional, no una condición. */
    private Map<Integer, ResolvedorCiego.Resolucion> resolver(List<Map<String, Object>> reactivos, String tipoPregunta, String contexto) {
        StringBuilder listado = new StringBuilder("MATERIAL:\n").append(material(contexto)).append("\n\nPREGUNTAS:\n");
        int resolubles = 0;
        for (int i = 0; i < reactivos.size(); i++) {
            Map<String, Object> r = reactivos.get(i);
            if (indiceDeLaClave(r, tipoPregunta) == 0) continue;
            resolubles++;
            listado.append("[id ").append(i + 1).append("] ").append(paraResolver(r)).append('\n');
            List<String> lista = opciones(r);
            for (int k = 0; k < lista.size(); k++) listado.append("  ").append(k + 1).append(". ").append(lista.get(k)).append('\n');
            listado.append('\n');
        }
        if (resolubles == 0) return Map.of();
        try {
            Map<Integer, ResolvedorCiego.Resolucion> porId = new LinkedHashMap<>();
            long inicio = System.currentTimeMillis();
            for (ResolvedorCiego.Resolucion s : resolvedor.resolver(listado.toString()).content().resoluciones()) porId.put(s.id(), s);
            log.info("[RESOLVEDOR] Respondió en {} ms: {} resoluciones", System.currentTimeMillis() - inicio, porId.size());
            return porId;
        } catch (Exception e) {
            log.warn("[RESOLVEDOR] No respondio; no se descarta nada por esta via: {}", e.getMessage());
            return Map.of();
        }
    }

    /** Una redacción propuesta, ya revisada por las guardas. */
    record Candidato(Map<String, Object> version, CorreccionEstiloGuard.Veredicto veredicto, String cambios, double legibilidad) {
        boolean sirve() { return veredicto.valido() && version != null; }
    }

    /** La segunda vuelta solo se intenta si queda al menos esta fracción del tope de revisión. */
    static final double FRACCION_PARA_SEGUNDA_VUELTA = 0.5;
    static final long TOPE_MINIMO_SEGUNDA_VUELTA_MS = 15_000;

    /**
     * Primera vuelta para todo el lote; segunda, con la medición concreta, para lo que quedó bajo
     * el umbral del ciclo o fue rechazado. En la medición del 13 de noviembre, la mitad de las
     * preguntas seguía bajo el umbral tras una sola vuelta. Solo hay segunda vuelta con tiempo de
     * sobra, es decir, cuando la charla se prepara antes de que el alumno la pida.
     */
    private Map<Integer, Candidato> redactar(List<Map<String, Object>> reactivos, String tipoPregunta, PerfilAudiencia audiencia,
                                             String contexto, double umbral,
                                             java.util.concurrent.atomic.AtomicReference<Map<Integer, Candidato>> parcial,
                                             long inicio, long topeMs) {
        Map<Integer, Candidato> mejores = new LinkedHashMap<>();
        Map<Integer, String> pendientes = new LinkedHashMap<>();
        java.util.Set<String> terminos = terminosDelMaterial(contexto);
        // La clave más larga que las demás se avisa desde la primera vuelta: el redactor reescribe
        // todo el lote y sin el aviso la conservaba (prueba con material real, 15/11/2026).
        for (int i = 0; i < reactivos.size(); i++) {
            Map<String, Object> r = reactivos.get(i);
            pendientes.put(i + 1, !esRubrica(r, tipoPregunta) && ReactivoOpcionMultipleGuard.claveDelataPorLargo(r)
                    ? ReactivoOpcionMultipleGuard.explicarLargo(opciones(r), texto(r, "respuesta_correcta")) : null);
        }
        for (int vuelta = 1; vuelta <= 2 && !pendientes.isEmpty(); vuelta++) {
            if (vuelta == 2 && (topeMs < TOPE_MINIMO_SEGUNDA_VUELTA_MS
                    || System.currentTimeMillis() - inicio > topeMs * FRACCION_PARA_SEGUNDA_VUELTA)) break;
            Map<Integer, RedactorPorGrado.Redaccion> propuestas = pedirRedaccion(reactivos, pendientes, tipoPregunta, audiencia, contexto);
            Map<Integer, String> siguientes = new LinkedHashMap<>();
            for (var e : propuestas.entrySet()) {
                int id = e.getKey();
                if (id < 1 || id > reactivos.size() || !pendientes.containsKey(id)) continue;
                Candidato c = evaluar(reactivos.get(id - 1), e.getValue(), tipoPregunta);
                if (c == null) continue;
                Candidato previo = mejores.get(id);
                if (previo == null || (c.sirve() && mejorQue(c, previo))) mejores.put(id, c);
                Candidato elegido = mejores.get(id);
                if (!elegido.sirve()) {
                    siguientes.put(id, "Tu versión anterior se rechazó porque " + elegido.veredicto().motivo()
                            + " Vuelve a intentarlo respetando esa regla.");
                } else if (ReactivoOpcionMultipleGuard.claveDelataPorLargo(elegido.version())) {
                    siguientes.put(id, ReactivoOpcionMultipleGuard.explicarLargo(opciones(elegido.version()), texto(elegido.version(), "respuesta_correcta")));
                } else if (legibilidadSinTerminos(texto(elegido.version(), "enunciado"), terminos) < umbral && audiencia.palabrasPorOracionMeta() > 0) {
                    siguientes.put(id, "Tu versión anterior (\"" + texto(elegido.version(), "enunciado") + "\") tiene un índice de legibilidad de "
                            + Math.round(legibilidadSinTerminos(texto(elegido.version(), "enunciado"), terminos)) + " (sin contar los términos del tema, que se quedan) y la meta para este grado es " + Math.round(umbral)
                            + ". Usa oraciones de " + audiencia.palabrasPorOracionMeta()
                            + " palabras como máximo y palabras más comunes, sin bajar la exigencia.");
                }
            }
            parcial.set(Map.copyOf(mejores));
            if (vuelta == 1) {
                log.info("[REDACTOR] Primera vuelta: {} aceptables · {} para segunda vuelta",
                        mejores.values().stream().filter(Candidato::sirve).count(), siguientes.size());
            }
            pendientes = siguientes;
        }
        return mejores;
    }

    /** Gana la versión que no delata la clave por su largo; entre iguales, la que se lee mejor. */
    static boolean mejorQue(Candidato c, Candidato previo) {
        if (!previo.sirve()) return true;
        boolean delataC = ReactivoOpcionMultipleGuard.claveDelataPorLargo(c.version());
        boolean delataPrevio = ReactivoOpcionMultipleGuard.claveDelataPorLargo(previo.version());
        if (delataC != delataPrevio) return !delataC;
        return c.legibilidad() > previo.legibilidad();
    }

    private Map<Integer, RedactorPorGrado.Redaccion> pedirRedaccion(List<Map<String, Object>> reactivos, Map<Integer, String> cuales,
                                                                     String tipoPregunta, PerfilAudiencia audiencia, String contexto) {
        StringBuilder listado = new StringBuilder("ESTUDIANTE QUE LEERÁ LAS PREGUNTAS:\n")
                .append(audiencia.instruccion()).append("\n\nPREGUNTAS:\n");
        for (var e : cuales.entrySet()) {
            Map<String, Object> r = reactivos.get(e.getKey() - 1);
            listado.append("[id ").append(e.getKey()).append("] ").append(texto(r, "enunciado")).append('\n');
            if (!texto(r, TextoBaseGuard.CAMPO).isBlank()) {
                // Solo como contexto: es una cita del material y el redactor no la reescribe.
                listado.append("  Texto base que el alumno lee antes (no lo cambies): ")
                        .append(texto(r, TextoBaseGuard.CAMPO)).append('\n');
            }
            if (!esRubrica(r, tipoPregunta)) {
                List<String> lista = opciones(r);
                for (int k = 0; k < lista.size(); k++) listado.append("  ").append(k + 1).append(". ").append(lista.get(k)).append('\n');
                listado.append("  Correcta: ").append(texto(r, "respuesta_correcta")).append('\n');
            } else {
                listado.append("  (pregunta abierta: devuelve opciones vacías)\n");
            }
            if (r.get("justificacion_pregunta") != null) listado.append("  Explicación actual: ").append(texto(r, "justificacion_pregunta")).append('\n');
            if (r.get("idea_correcta") != null) listado.append("  Idea que mide: ").append(texto(r, "idea_correcta")).append('\n');
            if (r.get("errores_tipicos") != null) listado.append("  Errores típicos: ").append(texto(r, "errores_tipicos")).append('\n');
            List<String> raras = rarasParaLaEdad(r, audiencia, contexto);
            if (!raras.isEmpty()) listado.append("  Palabras difíciles para esa edad: ").append(String.join(", ", raras)).append('\n');
            if (e.getValue() != null) listado.append("  REVISIÓN: ").append(e.getValue()).append('\n');
            listado.append('\n');
        }
        try {
            Map<Integer, RedactorPorGrado.Redaccion> porId = new LinkedHashMap<>();
            for (RedactorPorGrado.Redaccion x : redactor.redactar(listado.toString()).content().redacciones()) porId.put(x.id(), x);
            return porId;
        } catch (Exception e) {
            log.warn("[REDACTOR] No respondio: {}", e.getMessage());
            return Map.of();
        }
    }

    /**
     * Cada alternativa redactada se parece más a la original de su misma posición que a
     * cualquier otra. Si no, el redactor las reordenó o cambió su contenido, y la clave podría
     * quedar apuntando a otra.
     */
    static boolean mismasPosiciones(List<String> antes, List<String> despues) {
        for (int i = 0; i < antes.size(); i++) {
            java.util.Set<String> original = palabrasDe(antes.get(i));
            double propia = parecido(original, palabrasDe(despues.get(i)));
            if (original.size() >= 2 && propia == 0) return false;
            for (int k = 0; k < despues.size(); k++) {
                if (k != i && parecido(original, palabrasDe(despues.get(k))) > propia) return false;
            }
        }
        return true;
    }

    private static java.util.Set<String> palabrasDe(String s) {
        java.util.Set<String> p = new java.util.HashSet<>();
        for (String w : normal(s).replaceFirst("^[a-z]\\s*[).:-]\\s*", "").split("[^\\p{L}\\d]+")) if (w.length() >= 3) p.add(w);
        return p;
    }

    private static double parecido(java.util.Set<String> a, java.util.Set<String> b) {
        if (a.isEmpty() && b.isEmpty()) return 1;
        java.util.Set<String> comun = new java.util.HashSet<>(a);
        comun.retainAll(b);
        java.util.Set<String> union = new java.util.HashSet<>(a);
        union.addAll(b);
        return (double) comun.size() / union.size();
    }

    /**
     * En la primera muestra real, 12 de 20 redacciones rechazadas lo fueron solo por acortar el
     * enunciado por debajo del 60 %. Para el redactor el piso baja al 45 %.
     */
    static final double PROPORCION_MINIMA_REDACTOR = 0.45;

    /** Cuánto puede empeorar la legibilidad en una redacción aceptada (puntos de Szigriszt). */
    private static final double TOLERANCIA_LEGIBILIDAD = 3.0;

    /** Revisa una redacción con las mismas guardas que el corrector; null si no cambia nada. */
    Candidato evaluar(Map<String, Object> r, RedactorPorGrado.Redaccion x, String tipoPregunta) {
        String enunciado = texto(r, "enunciado");
        // Si devolvió el enunciado vacío, es que lo dejó como estaba.
        String nuevo = x.enunciado() == null || x.enunciado().isBlank() ? enunciado : x.enunciado().trim();
        List<String> antes = esRubrica(r, tipoPregunta) ? List.of() : opciones(r);
        List<String> despues = antes.isEmpty() || x.opciones() == null || x.opciones().isEmpty() ? antes : x.opciones();
        String explicacion = explicacionAceptable(x.explicacion());
        boolean explicacionNueva = explicacion != null && !explicacion.equals(texto(r, "justificacion_pregunta").trim());
        if (enunciado.trim().equals(nuevo) && despues.equals(antes) && !explicacionNueva) return null;
        int claveAntes = indiceDeLaClave(r, tipoPregunta);
        boolean alineadas = despues.size() == antes.size() && mismasPosiciones(antes, despues);
        // Si las alternativas siguen en su sitio, la clave es la nueva redacción de la misma.
        String claveNueva = alineadas && claveAntes > 0 ? despues.get(claveAntes - 1) : texto(r, "respuesta_correcta");
        CorreccionEstiloGuard.Veredicto v = !alineadas
                ? CorreccionEstiloGuard.Veredicto.no("las alternativas cambiaron de orden o de contenido.")
                : CorreccionEstiloGuard.revisar(enunciado, antes, claveNueva, nuevo, despues, PROPORCION_MINIMA_REDACTOR);
        double legibilidad = metricas.calcularPerspicuidadSzigriszt(nuevo);
        if (v.valido() && !nuevo.equals(enunciado.trim())
                && legibilidad < metricas.calcularPerspicuidadSzigriszt(enunciado) - TOLERANCIA_LEGIBILIDAD) {
            v = CorreccionEstiloGuard.Veredicto.no("la redacción se lee peor que la original.");
        }
        Map<String, Object> copia = new LinkedHashMap<>(r);
        copia.put("enunciado", nuevo);
        if (explicacionNueva) copia.put("justificacion_pregunta", explicacion);
        if (!antes.isEmpty()) {
            copia.put("opciones_o_respuesta", despues);
            if (claveAntes > 0) copia.put("respuesta_correcta", claveNueva);
        }
        if (v.valido() && !pasaGuardasDeTipo(copia, tipoPregunta)) {
            v = CorreccionEstiloGuard.Veredicto.no("no pasa la guarda de " + tipoPregunta + ".");
        }
        return new Candidato(copia, v, x.cambios(), legibilidad);
    }

    /** Frases con las que una explicación remite a un documento que el estudiante no tiene delante. */
    private static final java.util.regex.Pattern CITA_DEL_DOCUMENTO = java.util.regex.Pattern.compile(
            "(?iu)\\b(el|la|del|al|según el|según la)\\s+(texto|material|lectura|ficha|esquema|documento|fragmento|cuadernillo)\\b");

    /** La explicación redactada, si sirve: no vacía, breve y sin citar el documento. */
    static String explicacionAceptable(String explicacion) {
        if (explicacion == null || explicacion.isBlank()) return null;
        String e = explicacion.trim().replaceAll("\\s+", " ");
        if (e.split(" ").length > 60 || CITA_DEL_DOCUMENTO.matcher(e).find()) return null;
        return e;
    }

    /** Aplica la mejor redacción aceptada de cada pregunta; las rechazadas dejan la primera etapa. */
    int aplicarRedaccion(List<Map<String, Object>> reactivos, Map<Integer, Candidato> candidatos, String tipoPregunta) {
        int aplicadas = 0, rechazadas = 0;
        for (int i = 0; i < reactivos.size(); i++) {
            Candidato c = candidatos.get(i + 1);
            if (c == null) continue;
            if (!c.sirve()) {
                rechazadas++;
                log.info("[REDACTOR] Se conserva la primera etapa: {}", c.veredicto().motivo());
                // La explicación no toca la clave ni las alternativas: se aprovecha igual.
                if (c.version() != null && c.version().get("justificacion_pregunta") instanceof String nueva
                        && !nueva.equals(reactivos.get(i).get("justificacion_pregunta"))) {
                    reactivos.get(i).put("justificacion_pregunta", nueva);
                }
                continue;
            }
            Map<String, Object> r = reactivos.get(i);
            r.putAll(c.version());
            r.put("correccion_estilo", c.cambios());
            aplicadas++;
        }
        if (!candidatos.isEmpty()) log.info("[REDACTOR] {} redactadas para el grado · {} rechazadas por la guarda", aplicadas, rechazadas);
        return aplicadas;
    }

    private boolean intentarCorregir(Map<String, Object> reactivo, String tipoPregunta, String instruccion) {
        return intentarCorregir(reactivo, tipoPregunta, instruccion, new AtomicBoolean(false));
    }

    private boolean intentarCorregir(Map<String, Object> reactivo, String tipoPregunta, String instruccion,
                                     AtomicBoolean revisionCerrada) {
        String enunciado = texto(reactivo, "enunciado");
        // El corrector no debe ver la rubrica: reescribirla cambiaria el criterio de la nota.
        List<String> opciones = esRubrica(reactivo, tipoPregunta) ? List.of() : opciones(reactivo);
        String respuesta = texto(reactivo, "respuesta_correcta");

        ReactivoReescrito reescrito;
        try {
            reescrito = correctorEstilo.corregir(
                    "INSTRUCCION DE CORRECCION:\n" + (instruccion == null ? "Mejora la redaccion." : instruccion)
                    + "\n\nENUNCIADO:\n" + enunciado
                    + "\n\nALTERNATIVAS:\n" + (opciones.isEmpty() ? "(sin alternativas)" : String.join(" | ", opciones))
                    + "\n\nRESPUESTA CORRECTA (no la cambies):\n" + respuesta).content();
        } catch (Exception e) {
            log.warn("[CALIDAD] El corrector de estilo no respondio: {}", e.getMessage());
            return false;
        }

        List<String> opcionesNuevas = reescrito.opciones();
        // Si la correcta se reescribió (por ejemplo, al condensarla), la clave es la nueva redacción
        // de la misma posición; si las alternativas se reordenaron, la guarda lo rechaza.
        String claveNueva = respuesta;
        int indiceClave = indiceDeLaClave(reactivo, tipoPregunta);
        if (!opciones.isEmpty() && opcionesNuevas != null && opcionesNuevas.size() == opciones.size() && indiceClave > 0
                && !opcionesNuevas.contains(respuesta) && mismasPosiciones(opciones, opcionesNuevas)) {
            claveNueva = opcionesNuevas.get(indiceClave - 1);
        }
        CorreccionEstiloGuard.Veredicto veredicto = CorreccionEstiloGuard.revisar(
                enunciado, opciones, claveNueva, reescrito.enunciado(), opcionesNuevas);
        if (!veredicto.valido() && !opciones.isEmpty()) {
            // Si solo estropeó las alternativas, el enunciado mejorado todavía sirve.
            CorreccionEstiloGuard.Veredicto soloEnunciado = CorreccionEstiloGuard.revisar(
                    enunciado, opciones, respuesta, reescrito.enunciado(), opciones);
            if (soloEnunciado.valido()) {
                veredicto = soloEnunciado;
                opcionesNuevas = opciones;
                claveNueva = respuesta;
            }
        }
        if (!veredicto.valido()) {
            log.info("[CALIDAD] Correccion descartada: {}", veredicto.motivo());
            return false;
        }

        Map<String, Object> copia = new LinkedHashMap<>(reactivo);
        copia.put("enunciado", reescrito.enunciado());
        if (!opciones.isEmpty() && opcionesNuevas != null && !opcionesNuevas.isEmpty()) {
            copia.put("opciones_o_respuesta", opcionesNuevas);
            copia.put("respuesta_correcta", claveNueva);
        }
        if (!pasaGuardasDeTipo(copia, tipoPregunta)) {
            log.info("[CALIDAD] Correccion descartada: no pasa la guarda de {}", tipoPregunta);
            return false;
        }

        synchronized (revisionCerrada) {
            if (revisionCerrada.get()) return false;
            reactivo.putAll(copia);
            reactivo.put("correccion_estilo", reescrito.cambios());
        }
        log.info("[CALIDAD] Reactivo recuperado por el corrector: {}", reescrito.cambios());
        return true;
    }

    private boolean pasaGuardasDeTipo(Map<String, Object> reactivo, String tipoPregunta) {
        if ("DETECCION_ERRORES".equalsIgnoreCase(tipoPregunta)) {
            return ReactivoDeteccionErroresGuard.revisar(reactivo).valido();
        }
        if ("OPCION_MULTIPLE".equalsIgnoreCase(tipoPregunta)) {
            return ReactivoOpcionMultipleGuard.revisar(reactivo).valido();
        }
        return true;
    }

    /** Mejor puntuacion del comite primero; a igualdad, el enunciado mas legible. */
    @SuppressWarnings("unchecked")
    private void ordenarPorCalidad(List<Object> preguntas) {
        List<Object> ordenadas = preguntas.stream()
                .sorted(Comparator
                        .comparingDouble((Object p) -> p instanceof Map<?, ?> m
                                ? -numero(((Map<String, Object>) m).get("puntuacion_comite"))
                                : 0)
                        .thenComparingDouble(p -> p instanceof Map<?, ?> m
                                ? -metricas.calcularPerspicuidadSzigriszt(texto((Map<String, Object>) m, "enunciado"))
                                : 0))
                .toList();
        preguntas.clear();
        preguntas.addAll(ordenadas);
    }

    @SuppressWarnings("unchecked")
    private long bajoUmbral(List<Object> preguntas, double umbral) {
        return bajoUmbral(preguntas, umbral, java.util.Set.of());
    }

    private long bajoUmbral(List<Object> preguntas, double umbral, java.util.Set<String> terminos) {
        return preguntas.stream()
                .filter(p -> p instanceof Map<?, ?>)
                .filter(p -> legibilidadSinTerminos(texto((Map<String, Object>) p, "enunciado"), terminos) < umbral)
                .count();
    }

    /**
     * Palabras largas del material (7 letras o más), normalizadas. Son el vocabulario del tema:
     * "dióxido", "temperatura", "conductividad". La prueba con material real del 15/11/2026 mostró
     * que, sin ellas, solo 2 de 30 preguntas de secundaria quedaban bajo el umbral, frente a 11 con
     * ellas: la fórmula de Szigriszt cuenta sílabas y castiga justo lo que no se debe simplificar.
     */
    private static final java.util.regex.Pattern PALABRA_DE_TEMA = java.util.regex.Pattern.compile("\\p{L}{7,}");

    static java.util.Set<String> terminosDelMaterial(String material) {
        java.util.Set<String> t = new java.util.HashSet<>();
        if (material == null) return t;
        // Desde 7 letras: "dióxido" y "carbono" tienen siete.
        java.util.regex.Matcher m = PALABRA_DE_TEMA.matcher(material);
        while (m.find()) t.add(normal(m.group()));
        return t;
    }

    /**
     * Legibilidad de Szigriszt con los términos del material reemplazados por una palabra corta: mide
     * cómo está escrito el enunciado, no el vocabulario técnico que el alumno debe aprender.
     */
    double legibilidadSinTerminos(String enunciado, java.util.Set<String> terminos) {
        if (enunciado == null) return 0;
        if (terminos == null || terminos.isEmpty()) return metricas.calcularPerspicuidadSzigriszt(enunciado);
        java.util.regex.Matcher m = PALABRA_DE_TEMA.matcher(enunciado);
        StringBuilder sb = new StringBuilder();
        while (m.find()) m.appendReplacement(sb, terminos.contains(normal(m.group())) ? "tema" : m.group());
        m.appendTail(sb);
        return metricas.calcularPerspicuidadSzigriszt(sb.toString());
    }

    @SuppressWarnings("unchecked")
    private double legibilidadMedia(List<Object> preguntas) {
        return preguntas.stream()
                .filter(p -> p instanceof Map<?, ?>)
                .mapToDouble(p -> metricas.calcularPerspicuidadSzigriszt(texto((Map<String, Object>) p, "enunciado")))
                .average().orElse(0.0);
    }

    private double promedio(Map<String, Integer> puntuaciones) {
        return puntuaciones.values().stream()
                .filter(v -> v != null && v >= 0)
                .mapToInt(Integer::intValue)
                .average().orElse(0.0);
    }

    private double numero(Object valor) {
        return valor instanceof Number n ? n.doubleValue() : 0.0;
    }

    private String texto(Map<String, Object> reactivo, String clave) {
        Object valor = reactivo.get(clave);
        return valor == null ? "" : String.valueOf(valor);
    }

    @SuppressWarnings("unchecked")
    private List<String> opciones(Map<String, Object> reactivo) {
        Object valor = reactivo.get("opciones_o_respuesta");
        if (valor instanceof List<?> lista) {
            return lista.stream().map(String::valueOf).toList();
        }
        return List.of();
    }
}
