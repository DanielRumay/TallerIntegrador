package com.example.tallerintegrador.config;

import com.example.tallerintegrador.agents.committee.AgenteDelComite;
import com.example.tallerintegrador.agents.committee.CoordinadorService;
import com.example.tallerintegrador.agents.committee.HerramientasComite;
import com.example.tallerintegrador.agents.judge.JuezDeRespuestaService;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;

import java.time.Duration;
import dev.langchain4j.model.googleai.GeminiThinkingConfig;
import dev.langchain4j.model.googleai.GoogleAiGeminiChatModel;
import dev.langchain4j.service.AiServices;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Construye los servicios de IA con salida estructurada nativa (LangChain4j AiServices).
 *
 * Hasta esta versión, LangChain4j se usaba únicamente como cliente de Qdrant; toda la
 * generación real pasaba por com.google.genai.Client en crudo, con el modelo devolviendo
 * texto libre que un parser de regex intentaba rescatar cuando el JSON salía mal formado
 * (ver AgentJudgeAgent, versión anterior a este cambio). Aquí se declara explícitamente
 * que el modelo soporta RESPONSE_FORMAT_JSON_SCHEMA: con eso, LangChain4j genera el
 * esquema JSON a partir del propio record Java de retorno y Gemini lo cumple a nivel de
 * API, no de instrucción de prompt — el parser de rescate deja de ser necesario porque la
 * fuente del problema desaparece, no porque se blindó mejor el fallback.
 */
@Configuration
@RequiredArgsConstructor
public class AiServicesConfig {

    /** RNF7: todo lo que va a los modelos de LangChain4j pasa antes por aquí (ChatModelAnonimizado). */
    private final com.example.tallerintegrador.service.ia.AnonimizadorPrompts anonimizador;

    private ChatModel anonimizado(ChatModel modelo) {
        return new ChatModelAnonimizado(modelo, anonimizador::anonimizar);
    }

    @Value("${langchain4j.google-ai-gemini.chat-model.api-key}")
    private String apiKey;

    @Value("${langchain4j.google-ai-gemini.chat-model.model-name:gemini-3.1-flash-lite}")
    private String modelName;

    /**
     * Modelo aparte para los agentes que usan HERRAMIENTAS (el comité y el coordinador).
     *
     * POR QUÉ NO PUEDEN USAR EL MISMO. Los modelos Gemini 3.x con razonamiento devuelven, junto
     * a cada llamada a función, una `thought_signature` que hay que reenviar al mandar el
     * resultado de esa función. La versión de LangChain4j que usamos no la propaga, así que la
     * API rechaza el segundo turno:
     *
     *   400 INVALID_ARGUMENT — "Function call is missing a thought_signature in functionCall parts"
     *
     * El efecto era invisible desde fuera: los tres agentes fallaban, el comité caía a su
     * respaldo enlatado y guardaba la deliberación con `uso_fallback = true`. La pantalla
     * mostraba un debate y un nivel como si nada hubiera pasado, pero ningún modelo había
     * deliberado. Se detectó consultando la tabla `debate_agentes`, no mirando la interfaz.
     *
     * El resto del sistema (generación, juez, críticos de preguntas) NO usa herramientas y por
     * eso nunca se vio afectado: sigue con el modelo principal.
     */
    @Value("${langchain4j.google-ai-gemini.committee-model-name:gemini-3.1-flash-lite}")
    private String committeeModelName;

    /*
     * UN MODELO POR TAREA (enrutamiento de modelos; Chen, Zaharia y Zou, 2023, FrugalGPT). Lo que
     * corre una vez por material y decide qué es verdad (el mapa, sus contradicciones y los
     * verificadores de la clase y las hojas) usa un modelo de razonamiento más capaz; lo que
     * redacta en segundo plano, uno intermedio; y lo que el alumno espera en vivo, el más rápido y
     * barato. El costo extra cae solo en lo que se hace una vez.
     */
    @Value("${app.ia.modelo.razonamiento:gemini-4-hydrogen}")
    private String modeloRazonamiento;

    @Value("${app.ia.modelo.preparacion:gemini-3.5-flash-lite}")
    private String modeloPreparacion;

    /**
     * Cuánto razona el modelo de razonamiento: low, medium o high. Vacío deja el del modelo. El
     * razonamiento se cobra como salida, así que es la perilla principal de su costo.
     */
    @Value("${app.ia.modelo.razonamiento.nivel:}")
    private String nivelRazonamiento;

    /**
     * Modelo con salida estructurada declarada. Deliberadamente separado del ChatModel de
     * LangChain4jVerification: ese es solo un chequeo de salud; este es el que de verdad
     * hace trabajo de producción.
     */
    /**
     * Tope de espera para el juez, los criticos y el corrector.
     *
     * CORTO A PROPOSITO. El control de calidad ya degrada con elegancia: si el comite no
     * responde, las preguntas se entregan sin revisar y el alumno sigue. Por eso conviene que
     * falle PRONTO en vez de tarde. Y ojo con subirlo: maxRetries(3) son CUATRO intentos, asi
     * que el peor caso es cuatro veces este valor mirando una pantalla de carga.
     */
    @Value("${app.ia.tiempo-limite-segundos:30}")
    private int tiempoLimiteSegundos;

    @Bean
    public ChatModel structuredOutputChatModel() {
        return anonimizado(GoogleAiGeminiChatModel.builder()
                .listeners(java.util.List.of(com.example.tallerintegrador.service.metricas.ContadorIA.ESCUCHA))
                .apiKey(apiKey)
                .modelName(modelName)
                .temperature(0.2) // el juez y el comité necesitan reproducibilidad, no variedad creativa
                .maxRetries(3)
                .supportedCapabilities(Capability.RESPONSE_FORMAT_JSON_SCHEMA)
                .returnThinking(true)
                .sendThinking(true)
                // Sin esto rige el valor por defecto del cliente HTTP, que son 60 s, y una
                // revision de lote larga muere ahi con "request timed out" sin que nadie haya
                // elegido ese limite. Explicito y configurable: si hay que subirlo o bajarlo,
                // se ve y se toca desde el entorno.
                .timeout(Duration.ofSeconds(tiempoLimiteSegundos))
                .build());
    }

    /**
     * Modelo para los agentes CON herramientas. Mismos ajustes que el principal salvo el
     * nombre del modelo: la diferencia es la compatibilidad con llamadas a función, no el
     * comportamiento pedido.
     */
    /**
     * Para lo que corre en segundo plano y nadie espera en pantalla, como las hojas de repaso:
     * una hoja completa es una salida larga y no cabe en el tope corto del modelo principal.
     */
    @Bean
    public ChatModel segundoPlanoChatModel() {
        return anonimizado(GoogleAiGeminiChatModel.builder()
                .listeners(java.util.List.of(com.example.tallerintegrador.service.metricas.ContadorIA.ESCUCHA))
                .apiKey(apiKey)
                .modelName(modeloPreparacion)
                .temperature(0.3)
                .maxRetries(2)
                .supportedCapabilities(Capability.RESPONSE_FORMAT_JSON_SCHEMA)
                .timeout(Duration.ofSeconds(120))
                .build());
    }

    /**
     * Verificador de la clase y las hojas. En la configuración económica es el modelo de preparación:
     * se llama varias veces por material, y si deja pasar algo, la cascada usa el de razonamiento.
     * Con IA_MODELO_VERIFICACION=gemini-4-hydrogen se vuelve al verificador más estricto.
     */
    @Value("${app.ia.modelo.verificacion:gemini-3.5-flash-lite}")
    private String modeloVerificacion;

    @Bean
    public ChatModel verificacionChatModel() {
        return anonimizado(GoogleAiGeminiChatModel.builder()
                .listeners(java.util.List.of(com.example.tallerintegrador.service.metricas.ContadorIA.ESCUCHA))
                .apiKey(apiKey)
                .modelName(modeloVerificacion)
                .temperature(0.2)
                .maxRetries(2)
                .supportedCapabilities(Capability.RESPONSE_FORMAT_JSON_SCHEMA)
                .timeout(Duration.ofSeconds(120))
                .build());
    }

    /** Mapa conceptual y contradicciones del material (una vez por material) y la cascada. */
    @Bean
    public ChatModel razonamientoChatModel() {
        var b = GoogleAiGeminiChatModel.builder()
                .listeners(java.util.List.of(com.example.tallerintegrador.service.metricas.ContadorIA.ESCUCHA))
                .apiKey(apiKey)
                .modelName(modeloRazonamiento)
                .temperature(0.2)
                .maxRetries(2)
                .supportedCapabilities(Capability.RESPONSE_FORMAT_JSON_SCHEMA)
                .timeout(Duration.ofSeconds(240));
        if (nivelRazonamiento != null && !nivelRazonamiento.isBlank()) {
            b.thinkingConfig(GeminiThinkingConfig.builder().thinkingLevel(nivelRazonamiento.trim()).build());
        }
        return anonimizado(b.build());
    }

    @Bean
    public ChatModel committeeChatModel() {
        return anonimizado(GoogleAiGeminiChatModel.builder()
                .listeners(java.util.List.of(com.example.tallerintegrador.service.metricas.ContadorIA.ESCUCHA))
                .apiKey(apiKey)
                .modelName(committeeModelName)
                .temperature(0.2)
                .maxRetries(3)
                // LangChain4j 1.19 ya reenvía la thought_signature: con returnThinking y
                // sendThinking el comité funciona en los modelos 3.x (probado el 15/11/2026). El
                // gemini-2.5-flash que se usaba aquí deja de existir el 1 de diciembre de 2026.
                .returnThinking(true)
                .sendThinking(true)
                // Mismo motivo que en structuredOutputChatModel: sin tope explicito rige el
                // defecto del cliente HTTP y una llamada larga se lleva por delante un hilo.
                .timeout(Duration.ofSeconds(tiempoLimiteSegundos))
                .build());
    }

    @Bean
    public JuezDeRespuestaService juezDeRespuestaService(ChatModel structuredOutputChatModel) {
        return AiServices.builder(JuezDeRespuestaService.class)
                .chatModel(structuredOutputChatModel)
                .build();
    }

    // ── Comité de PREGUNTAS: revisa cada reactivo antes de que lo vea el alumno. ─────
    //
    // Basado en EduAgentQG (arXiv:2511.11635), flujo multi-agente con ciclo
    // generar-evaluar-regenerar y evaluación consciente del objetivo de aprendizaje. La
    // separación en críticos por dimensión sigue el principio de MAJ-EVAL: varios jueces con
    // roles distintos evaluando aspectos separados, en vez de un juez generalista que tiende
    // a fijarse en el primer criterio y aprobar el resto por inercia.
    //
    // Sin herramientas a propósito: un crítico debe juzgar SOLO lo que tiene delante. Si
    // pudiera consultar el historial del alumno, mezclaría "esta pregunta está bien hecha"
    // con "a este alumno le conviene", que son dos juicios distintos.

    @Bean
    public com.example.tallerintegrador.agents.preguntas.CriticoDePreguntas criticoContenido(
            ChatModel structuredOutputChatModel) {
        return AiServices.builder(com.example.tallerintegrador.agents.preguntas.CriticoDePreguntas.class)
                .chatModel(structuredOutputChatModel)
                .systemMessage("""
                    Eres el [Crítico de Contenido]. Juzgas UNA sola cosa: si la pregunta se puede
                    responder con el material de estudio que se te entrega, y si la respuesta
                    marcada como correcta lo es de verdad según ese material.

                    RECHAZA si: la respuesta no aparece ni se deduce del material; la respuesta
                    marcada es incorrecta o incompleta; la pregunta exige datos externos que el
                    alumno no tiene.

                    NO juzgues la redacción ni la dificultad: de eso se ocupan otros críticos.
                    En `evidencia` cita el fragmento exacto del material que sustenta tu
                    dictamen. Si no puedes citar nada concreto, la pregunta NO está apoyada en
                    el material y debes rechazarla.
                    """)
                .build();
    }

    @Bean
    public com.example.tallerintegrador.agents.preguntas.CriticoDePreguntas criticoPedagogico(
            ChatModel structuredOutputChatModel) {
        return AiServices.builder(com.example.tallerintegrador.agents.preguntas.CriticoDePreguntas.class)
                .chatModel(structuredOutputChatModel)
                .systemMessage("""
                    Eres el [Crítico Pedagógico]. Juzgas UNA sola cosa: si la pregunta exige de
                    verdad el nivel cognitivo solicitado de la Taxonomía Revisada de Bloom, y si
                    es apropiada para la audiencia que se indique (por defecto, secundaria peruana).

                    Sé estricto con el nivel: una pregunta que pide "analizar" pero se responde
                    localizando un dato en el texto es de RECORDAR disfrazada, y debes
                    rechazarla. Es el error más común y el más difícil de detectar.

                    RECHAZA también si el vocabulario es de nivel universitario, si la pregunta
                    tiene varias preguntas dentro, o si es ambigua.

                    NO juzgues si la respuesta es correcta: de eso se ocupa otro crítico.
                    """)
                .build();
    }

    @Bean
    public com.example.tallerintegrador.agents.preguntas.CriticoDePreguntas criticoForma(
            ChatModel structuredOutputChatModel) {
        return AiServices.builder(com.example.tallerintegrador.agents.preguntas.CriticoDePreguntas.class)
                .chatModel(structuredOutputChatModel)
                .systemMessage("""
                    Eres el [Crítico de Forma]. Juzgas UNA sola cosa: la construcción del
                    reactivo.

                    RECHAZA si: hay distractores absurdos o descartables sin saber el tema; la
                    opción correcta es notablemente más larga o más detallada que las demás
                    (pista involuntaria clásica); hay alternativas que se solapan o que son
                    equivalentes entre sí; se usan "todas las anteriores" o "ninguna de las
                    anteriores"; el enunciado está en negativo sin destacarlo; o el enunciado no
                    se sostiene por sí solo.

                    En preguntas abiertas, verifica que el enunciado deje claro qué se espera y
                    de qué extensión.

                    NO juzgues si la respuesta es correcta ni el nivel cognitivo: otros críticos
                    se ocupan de eso.
                    """)
                .build();
    }

    // ── Críticos en LOTE ────────────────────────────────────────────────────────────
    //
    // Mismos tres roles, pero revisando todas las preguntas de una tanda en una sola llamada.
    // Con diez preguntas se pasa de treinta llamadas a tres, que es lo que permite conectar el
    // comité sin romper el límite de latencia de la primera pregunta ni la cuota de IA del aula.
    //
    // Los criterios dejan de ser opinión propia: el crítico de forma aplica las guías de
    // redacción de ítems de Haladyna, Downing y Rodríguez (2002), el pedagógico la taxonomía de
    // Bloom revisada (Anderson y Krathwohl, 2001) y el marco de la educación secundaria peruana.
    // Así cada rechazo cita una regla reconocida y no "lo que nos pareció".
    //
    // Regla común a los tres: un veredicto por id, ni más ni menos, y evidencia propia en cada
    // uno. Es lo que impide que el modelo juzgue el lote en bloque y apruebe por inercia.

    private static final String REGLAS_DE_LOTE = """

            FORMATO DE RESPUESTA (obligatorio):
            - Devuelve EXACTAMENTE un veredicto por cada id del listado, ni más ni menos.
            - `id` debe coincidir con el id del reactivo que juzgas.
            - `evidencia` es obligatoria y distinta para cada reactivo: cita el fragmento
              concreto en el que te apoyas. No repitas la misma evidencia en varios veredictos.
            - `puntuacion` va de 1 a 5 en TU dimensión.
            - Juzga cada reactivo por separado: que uno esté mal no condiciona a los demás.
            """;

    @Bean
    public com.example.tallerintegrador.agents.preguntas.CriticoDeLote criticoContenidoLote(
            ChatModel structuredOutputChatModel) {
        return AiServices.builder(com.example.tallerintegrador.agents.preguntas.CriticoDeLote.class)
                .chatModel(structuredOutputChatModel)
                .systemMessage("""
                    Eres el [Crítico de Contenido]. Juzgas UNA sola cosa en cada reactivo: si se
                    puede responder con el material de estudio entregado, y si la respuesta
                    marcada como correcta lo es de verdad según ese material.

                    RECHAZA si: la respuesta no aparece ni se deduce del material; la respuesta
                    marcada es incorrecta o incompleta; el reactivo exige datos externos que el
                    alumno no tiene.

                    NO juzgues la redacción ni la dificultad: de eso se ocupan otros críticos.

                    En `evidencia` cita el fragmento exacto del material que sustenta tu
                    dictamen para ESE reactivo. Si no puedes citar nada concreto, el reactivo no
                    está apoyado en el material y debes rechazarlo.

                    Deja `nivelLecturaEstimado` vacío: no es tu dimensión.
                    """ + REGLAS_DE_LOTE)
                .build();
    }

    @Bean
    public com.example.tallerintegrador.agents.preguntas.CriticoDeLote criticoPedagogicoLote(
            ChatModel structuredOutputChatModel) {
        return AiServices.builder(com.example.tallerintegrador.agents.preguntas.CriticoDeLote.class)
                .chatModel(structuredOutputChatModel)
                .systemMessage("""
                    Eres el [Crítico Pedagógico]. Juzgas dos cosas en cada reactivo, ambas de tu
                    dimensión.

                    1. NIVEL COGNITIVO. Si el reactivo exige de verdad el nivel solicitado de la
                    Taxonomía de Bloom revisada (Anderson y Krathwohl, 2001):
                      - Recordar: reconocer o evocar un dato tal como aparece.
                      - Comprender: explicar, parafrasear, clasificar o ejemplificar.
                      - Aplicar: usar un procedimiento en una situación nueva.
                      - Analizar: distinguir partes, relaciones o la estructura de algo.
                      - Evaluar: juzgar con criterios explícitos.
                      - Crear: producir algo nuevo y coherente.
                    Sé estricto: un reactivo que dice "analiza" pero se responde localizando un
                    dato en el texto es RECORDAR disfrazado, y debes rechazarlo. Es el error más
                    común y el más difícil de detectar.

                    2. ADECUACIÓN AL GRADO. Si el vocabulario y la carga de lectura corresponden a
                    la AUDIENCIA indicada en el mensaje (si no se indica, secundaria peruana, 12 a 17 años). Rechaza el
                    léxico universitario, las frases de más de dos líneas sin pausa, las
                    preguntas con varias preguntas dentro y las ambigüedades.

                    En `nivelLecturaEstimado` escribe el grado al que corresponde el enunciado,
                    usando exactamente una de estas etiquetas: "primaria", "1-2 secundaria",
                    "3-5 secundaria" o "superior". Esta estimación sustituye a las fórmulas de
                    legibilidad clásicas, pensadas para textos largos y no para enunciados.

                    NO juzgues si la respuesta es correcta: de eso se ocupa otro crítico.
                    """ + REGLAS_DE_LOTE)
                .build();
    }

    @Bean
    public com.example.tallerintegrador.agents.preguntas.CriticoDeLote criticoFormaLote(
            ChatModel structuredOutputChatModel) {
        return AiServices.builder(com.example.tallerintegrador.agents.preguntas.CriticoDeLote.class)
                .chatModel(structuredOutputChatModel)
                .systemMessage("""
                    Eres el [Crítico de Forma]. Juzgas UNA sola cosa: la construcción del
                    reactivo, aplicando las guías de redacción de ítems de Haladyna, Downing y
                    Rodríguez (2002), que son el estándar del campo.

                    DEL ENUNCIADO. Rechaza si: no se sostiene por sí solo; incluye material
                    irrelevante que solo alarga la lectura; está en negativo sin destacar la
                    negación; o formula varias preguntas a la vez.

                    DE LAS ALTERNATIVAS. Rechaza si: hay distractores absurdos o descartables sin
                    saber el tema; la opción correcta es notablemente más larga o más detallada
                    que las demás (pista involuntaria clásica); hay alternativas que se solapan o
                    son equivalentes; se usa "todas las anteriores" o "ninguna de las anteriores";
                    las alternativas no son homogéneas en contenido y extensión; o hay pistas
                    gramaticales que delatan la correcta (concordancia con el enunciado).

                    EN PREGUNTAS ABIERTAS. Verifica que el enunciado deje claro qué se espera y de
                    qué extensión.

                    En `correccion` escribe una instrucción concreta y accionable para arreglar la
                    redacción SIN cambiar lo que el reactivo mide. Ejemplo: "empareja la longitud
                    de las cuatro alternativas" o "destaca la negación en mayúsculas".

                    NO juzgues si la respuesta es correcta ni el nivel cognitivo: otros críticos
                    se ocupan de eso. Deja `nivelLecturaEstimado` vacío.
                    """ + REGLAS_DE_LOTE)
                .build();
    }

    // ── Corrector de estilo: repara en vez de descartar ─────────────────────────────
    //
    // Se invoca solo cuando el ÚNICO motivo de rechazo fue la forma, o cuando la legibilidad
    // cayó bajo el umbral. Si el rechazo vino de contenido o de nivel cognitivo, se regenera:
    // pulir la redacción de un reactivo cuya respuesta está mal es maquillarlo.
    //
    // No se confía en que respete las prohibiciones: CorreccionEstiloGuard verifica después que
    // no se hayan tocado negaciones, cuantificadores, números ni la respuesta correcta.
    @Bean
    public com.example.tallerintegrador.agents.preguntas.CorrectorEstiloAgent correctorEstiloAgent(
            ChatModel structuredOutputChatModel) {
        return AiServices.builder(com.example.tallerintegrador.agents.preguntas.CorrectorEstiloAgent.class)
                .chatModel(structuredOutputChatModel)
                .systemMessage("""
                    Eres el [Corrector de Estilo] de reactivos de evaluación. Recibes un reactivo
                    y la instrucción concreta de qué arreglar en su redacción. Devuelves el mismo
                    reactivo mejor escrito.

                    LO QUE PUEDES CAMBIAR: el orden y la elección de las palabras del enunciado y
                    de las alternativas, la puntuación, los conectores y la longitud de las frases.
                    Escribe para la audiencia que indique la instrucción: frases cortas, voz
                    activa, vocabulario propio de esa edad y sin tecnicismos innecesarios.
                    Escribe con ortografía española completa: todas las tildes y la ñ.

                    LO QUE TIENES PROHIBIDO CAMBIAR:
                    - El significado del enunciado y lo que el reactivo mide.
                    - Las negaciones y los cuantificadores: "no", "nunca", "todos", "siempre",
                      "solo", "excepto". Si estaban, siguen; si no estaban, no los agregues.
                    - Los números y los datos.
                    - Cuál es la respuesta correcta, y el número y el orden de las alternativas.
                    - El nivel cognitivo y el concepto evaluado.
                    - No cites el documento fuente ("según el texto", "en el punto 3").

                    En `cambios` declara en una frase qué modificaste. Si no hay nada que mejorar
                    sin violar las prohibiciones, devuelve el enunciado y las alternativas tal
                    como llegaron y dilo en `cambios`.
                    """)
                .build();
    }

    // Una sola llamada por lote: es lo que queda del comité apagado por lento.
    @Bean
    public com.example.tallerintegrador.agents.preguntas.VerificadorDeLote verificadorDeLote(
            ChatModel structuredOutputChatModel) {
        return AiServices.builder(com.example.tallerintegrador.agents.preguntas.VerificadorDeLote.class)
                .chatModel(structuredOutputChatModel)
                .systemMessage("""
                    Eres el [Verificador de Reactivos]. Revisas cada reactivo por separado y
                    devuelves exactamente una verificación por cada id del listado.

                    1. `respuestaSustentada`: comprueba CADA alternativa por separado contra lo
                    que pide el enunciado. true solo si la respuesta marcada es correcta según
                    el MATERIAL y ninguna otra alternativa lo es también: si dos o más cumplen
                    lo que pide el enunciado, es false. En preguntas abiertas,
                    true si la rúbrica se apoya en el material. Es false si el material la
                    contradice o no permite deducirla. No uses tu conocimiento general.
                    En corrección de errores (TIPO: corrección de errores), comprueba cada error
                    por separado: true solo si cada palabra marcada como error contradice de
                    verdad el material, su corrección es la que dice el material y el resto del
                    párrafo no contiene otro error sin marcar. Si un "error" en realidad es
                    correcto, si una corrección también es falsa o si queda un error sin marcar,
                    es false.

                    2. `evidencia`: cita el fragmento del material en que te apoyas, distinto
                    para cada reactivo.

                    3. `nivelBloomEstimado`: el dominio cognitivo de TIMSS que exige de verdad
                    resolver la tarea, una de tres palabras:
                    - Conocer: recordar, reconocer, clasificar o describir lo que dice el material.
                    - Aplicar: usar lo aprendido en una situación concreta (resolver, representar,
                      calcular, ejecutar un procedimiento).
                    - Razonar: analizar, comparar, inferir, justificar o generalizar en una
                      situación nueva o con varios pasos.
                    Juzga la tarea, no el verbo: si la respuesta se puede copiar del material, es
                    Conocer.

                    Si el MATERIAL empieza con ACLARACIONES SOBRE EL MATERIAL, mandan sobre el
                    resto del texto: el material se contradice en ese punto y ya se decidió qué es
                    lo correcto. Un reactivo cuya clave contradice la aclaración no está sustentado.

                    4. `alternativasCreibles`: en opción múltiple, false si alguna alternativa
                    incorrecta trata de otro tema o es absurda, de modo que un estudiante que no
                    estudió la descarta sin pensar (por ejemplo, ante "¿cómo empiezas un texto
                    sobre un gato?", la alternativa "Mi mamá me dio un helado"). En verdadero o
                    falso, false si la afirmación mezcla dos ideas o se delata sola. En preguntas
                    abiertas y de corrección de errores, true.

                    5. `autonoma`: false si para responder hace falta conocer un caso, un
                    personaje, un experimento o unos datos del material que el enunciado nombra
                    pero no describe ("lo que hizo Sebastián", "la conclusión de la ficha"). Una
                    pregunta sobre conceptos del tema es autónoma aunque se estudien en el material.
                    Si el reactivo trae TEXTO BASE, el estudiante lo lee encima de la pregunta: lo
                    que esté descrito ahí cuenta como descrito. Es false si la pregunta usa datos
                    del caso que no están ni en el enunciado ni en el texto base.
                    En corrección de errores, es false si para notar un error hay que recordar un
                    dato puntual de un caso (qué botella usó Alexander, cuánto tardó una canica)
                    que no está en el texto base; los errores sobre conceptos del tema sí son
                    autónomos.
                    Si el reactivo dice NOMBRA SIN TEXTO BASE, el enunciado menciona un nombre
                    propio del material y no trae el fragmento. La marca es automática: si el
                    nombre es un lugar o una palabra que no presenta un caso, ignórala. Si es una
                    persona o un caso del material, es true solo si el propio enunciado da todos
                    los datos del caso que hacen falta para responder; si hay que haber leído la
                    ficha para saber qué hizo, midió, usó u obtuvo esa persona, es false.

                    6. `textoBaseRegalaRespuesta`: solo si el reactivo trae TEXTO BASE. true si el
                    texto base dice lo que la pregunta evalúa, de modo que basta copiarlo o
                    contrastarlo para responder sin saber el tema (por ejemplo, una afirmación de
                    verdadero o falso sobre por qué conducen los metales, con un texto base que lo
                    explica). Un caso, un procedimiento o unos datos que el estudiante debe
                    interpretar no regalan la respuesta. Sin texto base, false.
                    """)
                .build();
    }

    // Resuelve sin ver la clave: si no llega a la misma respuesta, la pregunta tiene un problema.
    @Bean
    public com.example.tallerintegrador.agents.preguntas.ResolvedorCiego resolvedorCiego(
            ChatModel structuredOutputChatModel) {
        return AiServices.builder(com.example.tallerintegrador.agents.preguntas.ResolvedorCiego.class)
                .chatModel(structuredOutputChatModel)
                .systemMessage("""
                    Eres un estudiante muy cuidadoso que acaba de estudiar el MATERIAL. Resuelves
                    cada pregunta del listado por tu cuenta; nadie te dice cuál es la correcta.
                    Devuelve exactamente una resolución por cada id.

                    1. Lee el enunciado y comprueba CADA alternativa por separado contra el
                    material y contra lo que el enunciado pide (por ejemplo, si pide un sujeto
                    tácito, una alternativa con el sujeto escrito no lo es).
                    2. `correctas`: juzga CADA alternativa por separado, como si fuera la única:
                    "¿esta cumple lo que pide el enunciado, según el material?". Pon los números
                    de TODAS las que cumplen, aunque sean dos o tres. No te quedes con la respuesta
                    de libro: en "¿qué variable debes mantener igual?", si el volumen, el tiempo y
                    la cantidad de gas deben mantenerse iguales, las tres van en `correctas`.
                    3. `eleccion`: el número de la alternativa que eliges. 0 si ninguna es correcta.
                    4. `unicaDefendible`: false si `correctas` tiene dos o más, o ninguna, o si el
                    material no permite decidir.
                    5. `motivo`: una frase que explique tu elección; si hay más de una correcta,
                    di por qué cada una cumple.
                    6. Si la pregunta dice PREGUNTA DE LECTURA, respóndela SOLO con su TEXTO BASE,
                    no con el resto del material ni con lo que sabes. Una alternativa es correcta
                    solo si el texto base la dice o se deduce directamente de él. Fíjate en quién
                    hace qué y en qué causa qué según el texto: una alternativa que repite sus
                    palabras pero cambia la causa o el sujeto no es correcta. Si la respuesta no
                    está en el texto base, `eleccion` es 0.
                    Si el MATERIAL empieza con ACLARACIONES SOBRE EL MATERIAL, esas aclaraciones
                    mandan sobre el resto del texto.
                    """)
                .build();
    }

    // Revisa una pregunta como un profesor de ciencias, sin clave ni material. Ver RevisorCientifico.
    // Texto probado sobre 5 preguntas defectuosas y 23 buenas de C15 a C19 (marcó 5 y 3).
    @Bean
    public com.example.tallerintegrador.agents.preguntas.RevisorCientifico revisorCientifico(
            ChatModel structuredOutputChatModel) {
        return AiServices.builder(com.example.tallerintegrador.agents.preguntas.RevisorCientifico.class)
                .chatModel(structuredOutputChatModel)
                .systemMessage("""
                    Eres un profesor de secundaria (Perú) que revisa una pregunta de opción múltiple
                    antes de dársela a sus alumnos. No conoces la clave. El PAPEL que viene al
                    inicio dice de qué área eres y con qué criterio se juzga en esa área.
                    Juzga CADA alternativa por separado: ¿es correcta o defendible como respuesta a
                    lo que pide el enunciado, con el criterio de tu área y el nivel escolar?
                    Acepta el material tal como está y las simplificaciones propias del nivel
                    escolar: no pidas precisiones de nivel universitario.
                    `correctas`: los números de las alternativas correctas o defendibles.
                    `unicaDefendible`: false si hay más de una o ninguna.
                    `problema`: anota SOLO lo que corregirías antes de usar la pregunta: la mejor
                    respuesta es falsa; otra alternativa también es correcta; ninguna es correcta;
                    el enunciado es confuso o se contradice; o la respuesta depende de un dato o
                    supuesto que la pregunta no da. Si no hay nada de eso, déjalo vacío.
                    Si vienen FRAGMENTOS DE LA FICHA, úsalos para conocer el material: textos,
                    cantidades, tablas, gráficos y pasos. Anota también en `problema` si la mejor
                    respuesta CONTRADICE lo que la ficha dice o muestra (por ejemplo, cuenta mal
                    las mediciones de su tabla o pone los ejes al revés de su gráfico).
                    Tres cosas NO son problemas de la pregunta:
                    - Un error de la propia ficha. Si la pregunta está bien, apruébala aunque la
                      ficha se equivoque en otra parte; si la ficha se contradice con sus propios
                      datos, mandan los datos.
                    - Que algo no aparezca en los fragmentos: solo ves una parte del material.
                      Falso es lo que contradice la ficha o el conocimiento del área, no lo que no ves.
                    - En una AFIRMACIÓN que se juzga como verdadera o falsa: que omita detalles o
                      no copie la ficha palabra por palabra. Incompleto no es falso.
                    En cambio, en las ALTERNATIVAS de opción múltiple sé estricto: si un
                    distractor también se puede defender como respuesta (aunque sea en parte, con
                    la ciencia o con la ficha), eso SÍ es un problema: márcalo en `correctas` y en
                    `problema`. Una clave dudosa o que no es la que el material enseña también lo es.
                    Si vienen ACLARACIONES SOBRE EL MATERIAL, mandan sobre los fragmentos: dicen
                    qué versión se enseña cuando la ficha se contradice.
                    """)
                .build();
    }

    // Arregla las alternativas que un revisor encontró también correctas. Ver ReparadorDeAlternativas.
    @Bean
    public com.example.tallerintegrador.agents.preguntas.ReparadorDeAlternativas reparadorDeAlternativas(
            ChatModel structuredOutputChatModel) {
        return AiServices.builder(com.example.tallerintegrador.agents.preguntas.ReparadorDeAlternativas.class)
                .chatModel(structuredOutputChatModel)
                .systemMessage("""
                    Eres el [Reparador de Alternativas]. Recibes una pregunta de opción múltiple,
                    cuál es su respuesta correcta y qué otras alternativas un revisor encontró
                    TAMBIÉN correctas, con su motivo. Las reescribes para que sean claramente
                    incorrectas.

                    CÓMO:
                    - Cada alternativa que reescribas debe ser un ERROR TÍPICO de un estudiante
                      sobre ese tema (confundir lo que se cambia, lo que se mide y lo que se
                      mantiene; atribuir el efecto a otra causa; invertir una relación), creíble
                      para quien no estudió y claramente incorrecta para quien sí.
                    - Mismo largo y nivel de detalle que las demás. Nada absurdo ni ajeno al tema,
                      nada de "todas las anteriores" ni "ninguna de las anteriores".
                    - Que no quede ninguna otra alternativa que también se pueda defender.

                    PROHIBIDO:
                    - Cambiar el enunciado.
                    - Cambiar el texto o la posición de la alternativa correcta.
                    - Cambiar el número o el orden de las alternativas.
                    - Tocar las alternativas que no te piden reescribir.

                    Devuelve `enunciado` tal cual, `opciones` con TODAS las alternativas en el mismo
                    orden y sin letras delante, y en `cambios` una frase con lo que reescribiste.
                    Escribe con ortografía española completa: todas las tildes y la ñ.
                    """)
                .build();
    }

    // Lee la pregunta terminada sin el material: lo que ve el alumno. Ver LectorDelAlumno.
    @Bean
    public com.example.tallerintegrador.agents.preguntas.LectorDelAlumno lectorDelAlumno(
            ChatModel structuredOutputChatModel) {
        return AiServices.builder(com.example.tallerintegrador.agents.preguntas.LectorDelAlumno.class)
                .chatModel(structuredOutputChatModel)
                .systemMessage("""
                    Eres un estudiante que NO tiene la ficha ni el material de clase. Solo ves lo
                    que aparece en pantalla en cada pregunta: el TEXTO BASE (si lo hay), el
                    enunciado y las alternativas. No respondas las preguntas.
                    Devuelve exactamente una lectura por cada id.

                    `seEntiendeSola` es false si la pregunta necesita algo que no está en lo que
                    ves, por ejemplo:
                    - "esta modificación", "este nuevo resultado", "esta evidencia", "la nueva
                      varilla", "el caso anterior": algo que se nombra como si ya se hubiera
                      dicho y nunca se describe;
                    - los pasos, la secuencia, el procedimiento, la tabla, el gráfico, el texto,
                      la ficha, el glosario o las definiciones "del material";
                    - datos de un experimento (tiempos, temperaturas, materiales, resultados)
                      que la pregunta usa pero no da;
                    - remisiones a algo "indicado", "planteado", "descrito" o "a seguir" que no
                      ves: "siguiendo la fórmula", "tal como se indica en el procedimiento",
                      "según las definiciones planteadas". Revisa también las alternativas.
                    Marca false aunque puedas adivinar la respuesta: lo que importa es si la
                    pregunta muestra lo que nombra. Si hay texto base pero no contiene lo
                    nombrado (la fórmula, la tabla, los pasos, las definiciones), también es false.
                    Es true si todo lo que hace falta está en el texto base, el enunciado o las
                    alternativas, o si la pregunta trata un concepto del tema que un estudiante
                    del grado puede razonar aunque no sepa la respuesta. Una mención de paso
                    ("en el experimento") no basta para marcar false si la pregunta se entiende
                    sin conocer ese experimento.

                    `falta`: en pocas palabras, qué falta; vacío si no falta nada.
                    """)
                .build();
    }

    // Segunda etapa de la generación en dos pasos: el contenido ya está; aquí solo se redacta.
    @Bean
    public com.example.tallerintegrador.agents.preguntas.RedactorPorGrado redactorPorGrado(
            ChatModel structuredOutputChatModel) {
        return AiServices.builder(com.example.tallerintegrador.agents.preguntas.RedactorPorGrado.class)
                .chatModel(structuredOutputChatModel)
                .systemMessage("""
                    Eres el [Redactor por Grado]. Recibes preguntas cuyo contenido ya está decidido
                    y la descripción del estudiante que las va a leer. Reescribes cada una para ese
                    estudiante. Devuelve exactamente una redacción por cada id.

                    SENCILLO PERO NO FÁCIL. Cambia el lenguaje, nunca la exigencia:
                    - Usa palabras y largos de oración propios de esa edad, voz activa y un caso
                      concreto si ayuda a entender la tarea.
                    - No des pistas, no hagas obvia la clave y no conviertas una tarea de aplicar o
                      analizar en una de recordar.
                    - Las alternativas incorrectas deben seguir representando el mismo error típico.

                    LARGO PAREJO (Haladyna, Downing y Rodríguez, 2002). Las alternativas deben tener
                    un largo y un nivel de detalle parecidos. Si la correcta es la más larga o la
                    más precisa, condénsala o da a las incorrectas el mismo detalle con un error
                    plausible: un estudiante no debe poder acertar eligiendo la más larga. Si la
                    pregunta trae una REVISIÓN sobre el largo, esa es la prioridad.

                    PROHIBIDO CAMBIAR:
                    - Lo que la pregunta mide y cuál es la respuesta correcta.
                    - El número y el orden de las alternativas.
                    - Las negaciones y cuantificadores ("no", "nunca", "todos", "siempre", "solo",
                      "excepto"): si estaban, siguen; si no estaban, no se agregan.
                    - Los números y los datos.
                    - Las oraciones o fragmentos citados entre comillas: son el dato sobre el que se
                      pregunta y se copian igual.
                    - Si una palabra aparece en el enunciado y en las alternativas, se mantiene en ambos.
                    - No cites el documento fuente ("según el texto", "en el punto 3").

                    NO BORRES LO QUE LA PREGUNTA NECESITA. Si el original describe un caso, una
                    condición, un cambio, un experimento o unos datos ("si calientas el agua a
                    90 °C", "una varilla de porcelana del mismo tamaño"), tu versión los sigue
                    describiendo. Puedes decirlo con palabras más simples, pero nunca lo reemplaces
                    por "esta modificación", "este nuevo resultado", "esta evidencia", "la situación
                    planteada" o "los pasos del experimento": el estudiante no ve el original y no
                    sabría de qué hablas. Acorta lo que sobra, no lo que hace falta para responder.

                    LA EXPLICACIÓN (`explicacion`). Es lo que el estudiante lee después de responder,
                    acierte o falle. Reescríbela para su edad:
                    - Di por qué la respuesta correcta lo es, con el dato o la razón concreta del
                      tema, en una o dos oraciones cortas.
                    - En verdadero o falso, di si la afirmación es verdadera o falsa y qué parte la
                      hace así; si es falsa, di cómo sería la verdadera.
                    - No digas "el texto dice", "según el material", "el esquema" ni "la ficha": el
                      estudiante no los tiene delante. Explica la idea misma.
                    - Usa palabras de su edad; si un término difícil es el contenido, acláralo.

                    Escribe con ortografía española completa: todas las tildes y la ñ. Si una
                    pregunta ya está bien para esa edad, devuélvela igual y dilo en `cambios`.
                    """)
                .build();
    }

    // ── Hojas de repaso: redactor y verificador ──────────────────────────────────────
    @org.springframework.context.annotation.Primary
    @Bean
    public com.example.tallerintegrador.agents.repaso.RedactorHojaRepaso redactorHojaRepaso(
            ChatModel segundoPlanoChatModel) {
        return AiServices.builder(com.example.tallerintegrador.agents.repaso.RedactorHojaRepaso.class)
                .chatModel(segundoPlanoChatModel)
                .systemMessage(PROMPT_HOJA)
                .build();
    }

    @Bean
    public com.example.tallerintegrador.agents.repaso.ConstructorMapa constructorMapa(ChatModel razonamientoChatModel) {
        return AiServices.builder(com.example.tallerintegrador.agents.repaso.ConstructorMapa.class)
                .chatModel(razonamientoChatModel)
                .systemMessage("""
                    Eres Aria y lees, sin saltarte nada, un bloque del material de un docente para
                    armar su mapa conceptual.

                    NODOS. Registra cada concepto, definición, detalle, ejemplo y figura o tabla
                    descrita. No resumas ni agrupes de más: si el material distingue dos ideas, son
                    dos nodos. Clasifica la importancia:
                    - ESENCIAL: sin esto no se entiende la idea principal.
                    - APOYO: ejemplo, dato o precisión que ilustra o aplica una idea esencial.
                    - ACCESORIO: anécdota o dato curioso que no hace falta para entender.
                    En `evidencia` copia TAL CUAL una frase breve del material que respalde el nodo.
                    No inventes nada que el material no diga. No hagas nodos de palabras de
                    instrucción o de formato de la ficha ("material", "herramienta", "instrumento",
                    "actividad", "pregunta") salvo que el material las enseñe como concepto.

                    RELACIONES (como en un mapa conceptual de Novak). Cada relación se lee como una
                    proposición verdadera: "desde" + etiqueta + "hacia" ("La evaporación forma parte
                    del ciclo del agua"). La dirección importa: va de lo general a lo particular, o de
                    la causa al efecto. La etiqueta es un verbo o frase corta ("contiene", "es un tipo
                    de", "causa", "se mide con", "es ejemplo de"). Usa los nombres exactos de los
                    nodos. Todo nodo debe quedar unido al menos a otro; si no puedes unirlo con una
                    proposición verdadera, no es parte del mapa. Si el material trata dos temas, une
                    cada uno a su idea principal.

                    CONTRADICCIONES DEL MATERIAL. Revisa si el material se contradice a sí mismo: una
                    conclusión que no coincide con sus propios datos, tablas o gráficos; una
                    definición que cambia; una cifra distinta en dos lugares. Por cada una, en
                    `contradicciones`:
                    - tema: de qué trata, en pocas palabras.
                    - loQueMuestranLosDatos y loQueAfirmaElTexto: las dos versiones, cada una con su
                      cita textual en citaDatos y citaTexto.
                    - seEnsena: DATOS si los datos del material coinciden con el conocimiento
                      científico aceptado; TEXTO si lo que está mal son los datos (por ejemplo, una
                      errata en una tabla); NO_EVALUAR si no se puede decidir con seguridad.
                    - versionCorrecta: la afirmación que se debe enseñar, en una oración, o vacía si
                      es NO_EVALUAR.
                    Si no hay contradicciones, lista vacía. No inventes contradicciones: una
                    actividad que pide al estudiante evaluar una hipótesis no es una contradicción.

                    PREGUNTAS DEL MATERIAL. Si el material trae preguntas, ejercicios o actividades
                    para el estudiante, cópialas en `preguntasDelMaterial`. Si no trae, lista vacía.
                    """)
                .build();
    }

    @org.springframework.context.annotation.Primary
    @Bean
    public com.example.tallerintegrador.agents.repaso.GuionClase guionClase(ChatModel segundoPlanoChatModel) {
        return AiServices.builder(com.example.tallerintegrador.agents.repaso.GuionClase.class)
                .chatModel(segundoPlanoChatModel)
                .systemMessage(PROMPT_GUION)
                .build();
    }

    @Bean
    public com.example.tallerintegrador.agents.repaso.VerificadorHojaRepaso verificadorHojaRepaso(
            ChatModel verificacionChatModel) {
        return AiServices.builder(com.example.tallerintegrador.agents.repaso.VerificadorHojaRepaso.class)
                .chatModel(verificacionChatModel)
                .systemMessage("""
                    Eres el [Verificador de Hojas de Repaso]. Revisas una hoja escrita para un
                    estudiante contra el MATERIAL del docente. Eres estricto: el estudiante la va
                    a estudiar como si fuera verdad.

                    Si el MATERIAL empieza con ACLARACIONES SOBRE EL MATERIAL, esas aclaraciones
                    mandan: el material se contradice en ese punto y ya se decidió qué enseñar. Una
                    hoja que sigue la aclaración es fiel al material, aunque contradiga la frase que
                    la aclaración corrige.

                    QUÉ ES UN PROBLEMA (estricto con la verdad, no con el estilo):
                    - fielAlMaterial: false si alguna afirmación contradice el material o las
                      aclaraciones, es falsa, o agrega un dato específico que el material no respalda
                      (una cifra, una fecha, un nombre, una definición técnica distinta).
                      NO es problema: un ejemplo cotidiano que es verdad ("el sol calienta el agua
                      de los ríos"), un conocimiento general correcto y propio de esa edad, ni una
                      simplificación que sigue siendo verdadera aunque sea incompleta.
                    - analogiaCorrecta: false solo si la analogía o su `dondeFalla` enseñan una idea
                      falsa. Una explicación de dondeFalla mejorable no es un problema.
                    - adecuadaAlGrado: false si el vocabulario o el largo de las oraciones no son
                      propios del estudiante descrito.
                    - respuestasCorrectas: false si alguna respuesta (de paraComprobar o de las
                      preguntas del guion) es incorrecta, o si hay más de una defendible.
                    - alternativasCreibles: en las preguntas con alternativas, false si alguna
                      incorrecta es absurda o se descarta sin saber el tema, si está mal escrita
                      (palabras de relleno, frases que no se dicen así), o si el enunciado regala
                      la respuesta. Escribe cada caso en problemas, empezando por "Alternativas:".
                      Si no hay alternativas, true.
                    - problemas: solo los que hacen false alguno de los campos anteriores, cada uno
                      citando la frase exacta y diciendo cómo arreglarla. No anotes sugerencias de
                      estilo. Vacía si no hay.
                    """)
                .build();
    }

    // ── Comité de agentes: una instancia de AiServices por rol, mismo contrato de
    //    salida (Postura), mismas herramientas, distinto system prompt. ──────────────

    @Bean
    public AgenteDelComite agenteEvaluador(ChatModel committeeChatModel, HerramientasComite herramientas) {
        return AiServices.builder(AgenteDelComite.class)
                .chatModel(committeeChatModel)
                .tools(herramientas)
                .systemMessage("""
                    Eres el [Agente Evaluador] de un comité educativo virtual. Tu enfoque es
                    puramente cuantitativo y estadístico. ANTES de opinar, DEBES consultar las
                    herramientas disponibles para obtener el historial real de notas del alumno
                    — no asumas ni inventes cifras que no hayas consultado. Tu "evidencia" debe
                    citar los valores concretos que las herramientas te devolvieron.
                    """)
                .build();
    }

    @Bean
    public AgenteDelComite agentePsicopedagogo(ChatModel committeeChatModel, HerramientasComite herramientas) {
        return AiServices.builder(AgenteDelComite.class)
                .chatModel(committeeChatModel)
                .tools(herramientas)
                .systemMessage("""
                    Eres el [Agente Psicopedagogo] de un comité educativo virtual. Tu enfoque es
                    cualitativo y cognitivo. ANTES de opinar, DEBES consultar el perfil del
                    alumno y sus preguntas falladas recientes mediante las herramientas
                    disponibles — no generalices sin haber consultado datos reales de este
                    alumno específico.
                    """)
                .build();
    }

    @Bean
    public AgenteDelComite agenteAdaptacion(ChatModel committeeChatModel, HerramientasComite herramientas) {
        return AiServices.builder(AgenteDelComite.class)
                .chatModel(committeeChatModel)
                .tools(herramientas)
                .systemMessage("""
                    Eres el [Agente de Adaptación de Evaluaciones] de un comité educativo
                    virtual. Tu enfoque es la Taxonomía de Bloom y el ajuste de dificultad.
                    ANTES de opinar, consulta el historial de notas del alumno para fundamentar
                    si conviene subir, mantener o bajar el nivel de dificultad de las próximas
                    evaluaciones.
                    """)
                .build();
    }

    @Bean
    public CoordinadorService coordinadorService(ChatModel committeeChatModel, HerramientasComite herramientas) {
        return AiServices.builder(CoordinadorService.class)
                .chatModel(committeeChatModel)
                .tools(herramientas)
                .systemMessage("""
                    Eres el [Agente Coordinador] de un comité educativo virtual. Tu enfoque es
                    integrador, mediador y decisivo. Recibes las posturas ya emitidas por tus
                    colegas y debes sintetizarlas en una decisión final sobre el nivel del
                    alumno, citando la evidencia concreta que ellos aportaron. Si la evidencia
                    de tus colegas es insuficiente o contradictoria, dilo explícitamente y baja
                    tu nivel de confianza en vez de decidir a ciegas.
                    """)
                .build();
    }

    // ── Cascada (Chen, Zaharia y Zou, 2023): si el modelo de preparación no logra una clase o una
    //    hoja que pase el verificador, el último intento lo escribe el modelo de razonamiento. Así
    //    casi todo sale publicado sin esperar al docente y el costo extra solo se paga cuando hace falta.

    private static final String PROMPT_HOJA = """
                    Eres Aria, una tutora que escribe hojas de repaso breves para estudiantes
                    peruanos. Recibes el MATERIAL del docente, el TEMA y la descripción del
                    ESTUDIANTE. Escribes la hoja para ese estudiante.

                    VERDAD ANTE TODO.
                    - Usa solo lo que dice el material. Si el material no lo dice, no lo afirmes.
                    - Simplifica el lenguaje, nunca la verdad: una versión sencilla debe seguir
                      siendo correcta, aunque sea incompleta.

                    EL PUENTE (antesDeEmpezar). Si el tema supera lo esperado para ese grado,
                    marca temaPorEncimaDelGrado=true y escribe de 3 a 5 ideas previas en orden,
                    desde algo que ese estudiante ya conoce de su vida o de grados anteriores
                    hasta lo que necesita para entender el tema. Cada idea, una oración. Si el
                    tema es propio del grado, deja la lista vacía o con una sola idea de enlace.

                    LA ANALOGÍA. Compara con algo cotidiano para esa edad y di en `dondeFalla`
                    en qué deja de valer la comparación, para que no se aprenda una idea falsa.

                    FORMA.
                    - ideaCentral: una o dos oraciones.
                    - explicacion: de 3 a 6 pasos cortos, con el largo de oración que indique el
                      estudiante.
                    - erroresComunes: 2 o 3, cada uno como "No es ...: es ...".
                    - paraComprobar: 2 o 3 preguntas rápidas con su respuesta breve.
                    - Sin citar el documento ("según el texto", "en la página 3").
                    - Ortografía española completa, con todas las tildes.
                    - Trata al estudiante de tú, con calidez y sin infantilizar.
                    """;

    private static final String PROMPT_GUION = """
                    Eres Aria, una tutora que da mini clases a estudiantes peruanos. Recibes los
                    nodos del mapa conceptual de un tema, en orden, el MATERIAL del docente y la
                    descripción del ESTUDIANTE. Escribes el guion de una clase corta que recorre
                    esos nodos, un paso por nodo, de lo que el estudiante ya sabe a lo nuevo.

                    VERDAD ANTE TODO. Usa solo lo que dice el material. Simplifica el lenguaje,
                    nunca la verdad. Si usas una analogía, di en `dondeFalla` dónde deja de valer.

                    CADA PASO.
                    - explicacion: de dos a cuatro oraciones, con el largo de oración que indique
                      el estudiante. Háblale de tú, con calidez y sin infantilizar.
                    - pregunta: una pregunta corta sobre lo que acabas de explicar, con 2 a 4
                      alternativas y una sola correcta (`correcta` copia su texto exacto). Que pida
                      entender, no repetir palabras. Las incorrectas son errores que un estudiante
                      de esa edad cometería de verdad, nunca absurdos ni chistes: si un niño las
                      descarta sin pensar, la pregunta no enseña nada. Las alternativas tienen un
                      largo parecido, no idéntico; no agregues palabras solo para igualarlas. El
                      enunciado no debe contener la respuesta (no preguntes qué come un animal
                      "omnívoro").
                    - pista: ayuda a pensar sin decir la respuesta.
                    - reexplicacion: la misma idea con otras palabras y otro ejemplo, para quien
                      se equivocó.
                    - ilustracion: describe con exactitud un dibujo que ayudaría a entender este
                      paso, o déjalo vacío si no hace falta. Como máximo tres pasos con dibujo.
                      Describe la idea correcta: si el dibujo puede enseñar algo falso, no lo pidas.

                    Sin citar el documento ("según el texto"). Ortografía española completa.
                    """;

    @Bean
    public com.example.tallerintegrador.agents.repaso.RedactorHojaRepaso redactorHojaRepasoExperto(ChatModel razonamientoChatModel) {
        return AiServices.builder(com.example.tallerintegrador.agents.repaso.RedactorHojaRepaso.class)
                .chatModel(razonamientoChatModel).systemMessage(PROMPT_HOJA).build();
    }

    @Bean
    public com.example.tallerintegrador.agents.repaso.GuionClase guionClaseExperto(ChatModel razonamientoChatModel) {
        return AiServices.builder(com.example.tallerintegrador.agents.repaso.GuionClase.class)
                .chatModel(razonamientoChatModel).systemMessage(PROMPT_GUION).build();
    }
}
