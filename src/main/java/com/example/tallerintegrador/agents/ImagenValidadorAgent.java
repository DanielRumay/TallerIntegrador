package com.example.tallerintegrador.agents;

import com.example.tallerintegrador.entidades.postgres.EventoMetricaIA;
import com.example.tallerintegrador.entidades.postgres.TipoEventoIA;
import com.example.tallerintegrador.service.ia.GeminiService;
import com.example.tallerintegrador.service.metricas.TelemetriaIAService;
import com.example.tallerintegrador.service.util.JsonParsingUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Base64;
import java.util.List;

/**
 * ImagenValidadorAgent — patrón generador-crítico (generate-then-verify) para las imágenes
 * pedagógicas.
 *
 * generarImagenConImagen3() solo comprueba que la API de Gemini devolvió ALGÚN byte de
 * imagen; nunca comprueba que esa imagen contenga lo que el enunciado dice que contiene.
 * El síntoma reportado —preguntas tipo "observa el diagrama y responde según lo indicado"
 * sobre una imagen genérica o sin relación— viene de ahí: el generador de imágenes y el
 * generador de preguntas son independientes y nadie cierra el lazo entre ambos.
 *
 * Este agente cierra ese lazo con una segunda llamada multimodal, más barata que regenerar
 * a ciegas: le muestra al modelo la imagen ya generada junto con el enunciado que la
 * referencia y le pide un veredicto binario y explicado. Es el mismo principio que ya se
 * aplica al reactivo textual con el AgentJudgeAgent, aplicado ahora a la imagen.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ImagenValidadorAgent {

    private final GeminiService geminiService;
    private final TelemetriaIAService telemetriaIAService;
    private final ObjectMapper mapper = new ObjectMapper();

    public record Veredicto(boolean valida, String motivo) {
        static Veredicto valida(String motivo) { return new Veredicto(true, motivo); }
        static Veredicto invalida(String motivo) { return new Veredicto(false, motivo); }
    }

    /**
     * @param promptImagenSolicitado la descripción que se le pidió al generador de imágenes
     * @param enunciadoPregunta      el enunciado que hace referencia a la imagen ante el alumno
     * @param base64Imagen           la imagen ya generada, en base64
     */
    public Veredicto validar(String promptImagenSolicitado, String enunciadoPregunta, String base64Imagen, Long usuarioId) {
        if (base64Imagen == null || base64Imagen.isBlank()) {
            registrar(usuarioId, "SIN_IMAGEN");
            return Veredicto.invalida("No se generó ninguna imagen para validar.");
        }

        String prompt = """
                Actúa como revisor de material educativo. Se te muestra una imagen generada por IA
                y el contexto pedagógico en el que se usará.

                DESCRIPCIÓN SOLICITADA AL GENERADOR DE IMÁGENES:
                "%s"

                ENUNCIADO QUE EL ALUMNO LEERÁ JUNTO A ESTA IMAGEN:
                "%s"

                Evalúa ÚNICAMENTE tres cosas:
                1. Si la imagen contiene, de forma reconocible, los elementos visuales que el enunciado
                   exige observar para responder (por ejemplo: si el enunciado dice "la flecha marcada
                   con un signo de interrogación", esa flecha debe estar presente y ser identificable).
                2. Si la imagen NO contiene texto en inglés visible ni texto ilegible o corrupto.
                3. Si la imagen NO REVELA LA RESPUESTA. Es inválida cuando muestra la situación ya
                   resuelta junto a la original: composiciones 'antes y después', dípticos
                   comparativos, paneles divididos, versiones 'correcta vs incorrecta', o
                   etiquetas del tipo 'ANTES'/'DESPUÉS'. Si el enunciado pregunta qué debería
                   cambiar o cómo se corregiría, dibujar el resultado corregido convierte la
                   pregunta en un ejercicio de describir el segundo panel, y deja de medir si el
                   alumno entendió el concepto.

                No evalúes el estilo artístico ni la composición. Si la imagen es genérica, borrosa,
                irrelevante al enunciado, o si el enunciado exige un elemento que no aparece, marca
                la imagen como inválida.

                Responde ÚNICAMENTE con JSON, sin markdown:
                {"valida": boolean, "motivo": "una oración explicando qué elemento falta o confirma"}
                """.formatted(promptImagenSolicitado, enunciadoPregunta);

        try {
            byte[] bytes = Base64.getDecoder().decode(base64Imagen);
            var respuesta = geminiService.askGeminiConImagen(prompt, bytes, "image/png");
            String limpio = JsonParsingUtils.cleanJsonString(respuesta.text());
            JsonNode root = mapper.readTree(limpio);

            boolean valida = root.path("valida").asBoolean(true);
            String motivo = root.path("motivo").asText("Sin motivo especificado.");

            registrar(usuarioId, valida ? "VALIDA" : "INVALIDA");
            return new Veredicto(valida, motivo);
        } catch (Exception e) {
            log.warn("[ImagenValidador] No se pudo verificar la imagen, se acepta por defecto: {}", e.getMessage());
            registrar(usuarioId, "ERROR_VALIDACION");
            // Fallar abierto: un error del validador no debe bloquear la entrega del reactivo,
            // pero queda registrado para no confundir "validado" con "no se pudo validar".
            return Veredicto.valida("No se pudo ejecutar la validación automática; aceptada por defecto.");
        }
    }

    /**
     * Para ilustraciones de una clase, no de una pregunta: aquí no hay respuesta que revelar, y
     * una secuencia "antes y después" puede ser justo lo que explica un proceso. Lo que importa es
     * que el dibujo no enseñe algo falso y que no tenga texto. Si el estilo pide animales como
     * personajes, no cuentan como distractores.
     */
    public Veredicto validarIlustracion(String descripcion, String idea, boolean conAnimales, String base64Imagen) {
        if (base64Imagen == null || base64Imagen.isBlank()) return Veredicto.invalida("No se generó ninguna imagen.");
        String prompt = """
                Actúa como revisor de material educativo. Se te muestra una ilustración generada por
                IA para una clase, y la idea que debe ayudar a entender.

                QUÉ SE PIDIÓ DIBUJAR: "%s"
                IDEA QUE EL ESTUDIANTE DEBE ENTENDER: "%s"
                %s

                Es inválida SOLO si ocurre alguna de estas cosas:
                1. Enseña algo falso sobre la idea (por ejemplo, partículas que se atraen dibujadas
                   repeliéndose, o un proceso mostrado en el orden equivocado).
                2. Tiene texto, letras, palabras o números visibles, en cualquier idioma.
                3. No se reconoce en ella lo que se pidió dibujar.

                No evalúes el estilo artístico. Los elementos decorativos no la invalidan si no
                confunden la idea.

                Responde ÚNICAMENTE con JSON, sin markdown:
                {"valida": boolean, "motivo": "una oración: qué está mal o por qué sirve"}
                """.formatted(descripcion, idea, conAnimales
                ? "ESTILO PEDIDO: personajes de perritos y gatitos representando las partes; eso está permitido."
                : "ESTILO PEDIDO: ilustración sobria de libro de texto.");
        try {
            var respuesta = geminiService.askGeminiConImagen(prompt, Base64.getDecoder().decode(base64Imagen), "image/png");
            JsonNode root = mapper.readTree(JsonParsingUtils.cleanJsonString(respuesta.text()));
            boolean valida = root.path("valida").asBoolean(false);
            registrar(null, valida ? "ILUSTRACION_VALIDA" : "ILUSTRACION_INVALIDA");
            return new Veredicto(valida, root.path("motivo").asText("Sin motivo especificado."));
        } catch (Exception e) {
            // A diferencia de las preguntas, aquí se falla cerrado: igual la revisará el docente.
            registrar(null, "ERROR_VALIDACION");
            return Veredicto.invalida("No se pudo validar automáticamente: " + e.getMessage());
        }
    }

    public record Eleccion(int elegida, String motivo) {}

    /**
     * Entre varias imágenes del propio material, cuál ilustra mejor un paso de la clase. A diferencia
     * de las generadas, estas pueden traer texto (rótulos del libro), pero no deben dejar ver la
     * respuesta de la pregunta del paso. Devuelve 0 si ninguna sirve.
     */
    public Eleccion elegirDelMaterial(String descripcion, String idea, String pregunta, List<byte[]> candidatas) {
        if (candidatas == null || candidatas.isEmpty()) return new Eleccion(0, "No hay imágenes en esas páginas.");
        String prompt = """
                Actúa como revisor de material educativo. Arriba hay %d imágenes tomadas del material
                del docente. Elige la que mejor ilustra este paso de una clase, o ninguna.

                TEMA DEL PASO (una idea de dibujo, no un requisito): "%s"
                IDEA QUE EL ESTUDIANTE DEBE ENTENDER: "%s"
                PREGUNTA QUE EL ESTUDIANTE RESPONDERÁ DESPUÉS DE VERLA: "%s"

                Estas imágenes no se dibujaron para este paso: son las del libro. Por eso no tienen que
                coincidir con cada detalle del tema; basta con que se reconozca en ellas lo que el
                paso explica y que ayuden a entenderlo (por ejemplo, el animal del que se habla, el
                experimento que se describe). No sirve si:
                - no tiene relación con el paso, o es decoración (logos, bordes, fondos, íconos);
                - es casi solo texto, o un ejercicio para completar;
                - deja ver la respuesta de la pregunta (por ejemplo, un rótulo con la respuesta).
                Los rótulos del libro están permitidos si no dan la respuesta.

                Responde ÚNICAMENTE con JSON, sin markdown:
                {"elegida": número de la imagen (1 a %d) o 0 si ninguna sirve, "motivo": "una oración"}
                """.formatted(candidatas.size(), descripcion, idea, pregunta, candidatas.size());
        try {
            var respuesta = geminiService.askGeminiConImagenes(prompt, candidatas, "image/jpeg");
            JsonNode root = mapper.readTree(JsonParsingUtils.cleanJsonString(respuesta.text()));
            int elegida = root.path("elegida").asInt(0);
            if (elegida < 0 || elegida > candidatas.size()) elegida = 0;
            registrar(null, elegida > 0 ? "IMAGEN_MATERIAL_ELEGIDA" : "IMAGEN_MATERIAL_NINGUNA");
            return new Eleccion(elegida, root.path("motivo").asText(""));
        } catch (Exception e) {
            registrar(null, "ERROR_VALIDACION");
            return new Eleccion(0, "No se pudo revisar: " + e.getMessage());
        }
    }

    private void registrar(Long usuarioId, String etiqueta) {
        EventoMetricaIA evento = EventoMetricaIA.de(TipoEventoIA.VALIDACION_IMAGEN, etiqueta);
        evento.setUsuarioId(usuarioId);
        telemetriaIAService.registrar(evento);
    }
}
