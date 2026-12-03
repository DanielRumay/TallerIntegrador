package com.example.tallerintegrador.controller;

import com.example.tallerintegrador.agents.TutorConversacionalAgent;
import com.example.tallerintegrador.service.academico.ArchivoService;

import com.example.tallerintegrador.agents.EvaluationOrchestratorAgent;
import com.example.tallerintegrador.service.rag.RagIngestionService;
import com.example.tallerintegrador.service.spike.SpikeService;
import lombok.RequiredArgsConstructor;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import com.example.tallerintegrador.service.analitica.CustodiaRondaService;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

@RestController
@RequestMapping("/archivos")
@RequiredArgsConstructor
public class ArchivosIaController {

    private final ArchivoService archivoService;
    private final com.example.tallerintegrador.repository.MaterialRepository materialRepository;
    private final SpikeService spikeService;
    private final CustodiaRondaService custodia;
    private final RagIngestionService ragIngestionService;
    private final EvaluationOrchestratorAgent evaluationOrchestratorAgent;
    private final TutorConversacionalAgent tutorConversacionalAgent;

    @PreAuthorize("hasAuthority('TEACHER') or hasAuthority('PERM_CURSOS_GESTIONAR')")
    @PostMapping("/subir")
    public ResponseEntity<?> subirArchivos(
            @RequestParam("archivos") List<MultipartFile> archivos) {
        if (archivos != null) {
            for (MultipartFile archivo : archivos) {
                if (archivo.getSize() > 15 * 1024 * 1024) {
                    return ResponseEntity.badRequest().body("El archivo " + archivo.getOriginalFilename() + " excede el límite de 15MB.");
                }
            }
        }
        try {
            archivoService.guardarArchivos(archivos);
            return ResponseEntity.ok("Archivos guardados");
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(e.getMessage());
        }
    }

    @PreAuthorize("hasAuthority('TEACHER') or hasAuthority('PERM_CURSOS_GESTIONAR')")
    @GetMapping("/listar")
    public ResponseEntity<?> listarArchivos() {
        // Solo los archivos de materiales de cursos del colegio de quien consulta.
        java.util.Set<String> delColegio = materialRepository.mongoIdsDelColegio(
                com.example.tallerintegrador.seguridad.ColegioGuard.colegioObligatorio());
        return ResponseEntity.ok(archivoService.listarArchivos().stream()
                .filter(a -> delColegio.contains(a.id()))
                .toList());
    }

    @PreAuthorize("hasAuthority('TEACHER') or hasAuthority('PERM_CURSOS_GESTIONAR') or hasAuthority('STUDENT')")
    @PostMapping("/una-tecnica-pdf-id")
    public ResponseEntity<?> unaTecnicaPdfId(
            @RequestParam String mongoId,
            @RequestParam(defaultValue = "OPCION_MULTIPLE") String tipo,
            @RequestParam(defaultValue = "3") int cantidad,
            @RequestParam(required = false) String tema) {
        if (!com.example.tallerintegrador.service.util.TiposDePregunta.activo(tipo)) {
            return ResponseEntity.badRequest().body("La detección de errores no está disponible por ahora.");
        }
        try {
            String correo = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication().getName();
            var acceso = custodia.accesoDe(correo, mongoId);
            Map<String, Object> resultado = spikeService.ejecutarTecnicaConPdfId(mongoId, tipo, cantidad, tema, correo);
            return ResponseEntity.ok(acceso.isPresent() ? custodia.protegerGenerada(acceso.get(), tipo, resultado) : resultado);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body("Error: " + e.getMessage());
        }
    }

    @PreAuthorize("hasAuthority('TEACHER') or hasAuthority('STUDENT')")
    @GetMapping(value = "/stream-tecnica-pdf", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> unaTecnicaPdfIdStream(
            @RequestParam String mongoId,
            @RequestParam(defaultValue = "OPCION_MULTIPLE") String tipo,
            @RequestParam(defaultValue = "3") int cantidad,
            @RequestParam(required = false) String tema) {
        String correo = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication().getName();
        SseEmitter emitter = new SseEmitter(600_000L);
        if (!com.example.tallerintegrador.service.util.TiposDePregunta.activo(tipo)) {
            try {
                emitter.send(SseEmitter.event().name("error").data("La detección de errores no está disponible por ahora."));
            } catch (IOException ignored) {}
            emitter.complete();
            return ResponseEntity.ok().body(emitter);
        }
        com.example.tallerintegrador.seguridad.ContextoAsincrono.runAsync(() -> {
            try {
                spikeService.ejecutarTecnicaConPdfIdStream(mongoId, tipo, cantidad, tema, emitter, correo);
            } catch (Exception e) {
                try {
                    emitter.send(SseEmitter.event().name("error").data("Error: " + e.getMessage()));
                } catch (IOException ignored) {}
                emitter.complete();
            }
        });
        return ResponseEntity.ok()
                .header("X-Accel-Buffering", "no")
                .body(emitter);
    }

    @PreAuthorize("hasAuthority('TEACHER') or hasAuthority('STUDENT')")
    @GetMapping("/generar-imagen")
    public ResponseEntity<?> generarImagen(@RequestParam String prompt) {
        try {
            String base64 = spikeService.generarImagenDirecta(prompt);
            return ResponseEntity.ok(Map.of("base64", base64));
        } catch (Exception e) {
            return ResponseEntity.status(500).body(Map.of("error", e.getMessage()));
        }
    }

    @PreAuthorize("hasAuthority('TEACHER') or hasAuthority('PERM_CURSOS_GESTIONAR')")
    @PostMapping("/ingestar")
    public ResponseEntity<?> ingestarArchivo(@RequestParam("archivo") MultipartFile archivo) {
        if (archivo == null || archivo.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Archivo vacío o no proporcionado."));
        }
        if (archivo.getSize() > 15 * 1024 * 1024) {
            return ResponseEntity.badRequest().body(Map.of("error", "El archivo excede el límite de 15MB."));
        }
        var resultado = ragIngestionService.ingestarArchivo(archivo);
        return resultado.exitoso()
                ? ResponseEntity.ok(resultado)
                : ResponseEntity.status(500).body(Map.of("error", resultado.errorMensaje()));
    }

    @PreAuthorize("hasAuthority('TEACHER') or hasAuthority('PERM_CURSOS_GESTIONAR')")
    @PostMapping("/generar-evaluacion")
    public ResponseEntity<?> generarEvaluacion(@RequestBody GenerarEvaluacionRequest req) {
        if (!com.example.tallerintegrador.service.util.TiposDePregunta.activo(req.tipoPregunta())) {
            return ResponseEntity.badRequest().body(Map.of("error", "La detección de errores no está disponible por ahora."));
        }
        String correo = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication().getName();
        var resultado = evaluationOrchestratorAgent.generarEvaluacion(
                req.tema(),
                req.archivoId(),
                req.tipoPregunta(),
                req.nivelBloom(),
                req.tecnica(),
                req.cantidad(),
                correo
        );
        return ResponseEntity.ok(resultado);
    }

    @PreAuthorize("hasAuthority('TEACHER') or hasAuthority('PERM_CURSOS_GESTIONAR')")
    @PostMapping("/evaluar-respuestas")
    public ResponseEntity<?> evaluarRespuestas(@RequestBody List<Map<String, String>> respuestas) {
        return ResponseEntity.ok(evaluationOrchestratorAgent.evaluarRespuestas(respuestas));
    }

    // Records para los requests
    public record GenerarEvaluacionRequest(
            String tema,
            String archivoId,    // puede ser null
            String tipoPregunta,
            String nivelBloom,
            String tecnica,
            int    cantidad
    ) {}

    // Endpoint 1: genera la pregunta del tutor
    @PostMapping("/tutor/pregunta")
    public ResponseEntity<?> generarPreguntaTutor(@RequestBody PreguntaTutorRequest req) {
        String correo = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication().getName();
        try {
            var acceso = custodia.accesoDe(correo, req.mongoId());
            Map<String, Object> pregunta = new java.util.LinkedHashMap<>(tutorConversacionalAgent.generarPreguntaTutor(
                    req.tema(), req.mongoId(), req.turno(), req.preguntasEvitar(), correo));
            if (acceso.isPresent()) {
                pregunta.putAll(custodia.registrarPreguntaTutor(acceso.get(), req.rondaId(),
                        req.totalTurnos() == null ? CustodiaRondaService.CANTIDAD_MINIMA : req.totalTurnos(),
                        String.valueOf(pregunta.get("pregunta"))));
            }
            return ResponseEntity.ok(pregunta);
        } catch (SecurityException e) {
            return ResponseEntity.status(403).body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException | java.util.NoSuchElementException e) {
            return ResponseEntity.status(409).body(Map.of("error", e.getMessage()));
        }
    }

    // Endpoint 2: analiza la respuesta oral del estudiante (SSE)
    @PostMapping(value = "/tutor/analizar", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter analizarRespuestaOral(@RequestBody AnalisisOralRequest req) {
        SseEmitter emitter = new SseEmitter(120_000L);
        // El correo se captura AQUI, en el hilo de la peticion: el SecurityContext no viaja
        // solo al hilo de runAsync, asi que leerlo dentro del lambda devolveria anonymousUser.
        final String correo = org.springframework.security.core.context.SecurityContextHolder
                .getContext().getAuthentication().getName();
        final TurnoSeguro turno = turnoSeguro(correo, req.pregunta(), req.escalon(), req.rondaId(), req.turnoIndice(), emitter);
        if (turno == null) return emitter;
        com.example.tallerintegrador.seguridad.ContextoAsincrono.runAsync(() ->
                tutorConversacionalAgent.analizarRespuestaOral(
                        turno.pregunta(),
                        req.respuestaEstudiante(),
                        req.tema(),
                        req.nivelDificultad(),
                        turno.escalon(),
                        req.pistaDisponible(),
                        correo,
                        emitter,
                        turno.alDecidir()
                )
        );
        return emitter;
    }

    // Endpoint 3: analiza la respuesta de audio directo del estudiante (SSE)
    @PostMapping(value = "/tutor/analizar-audio", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter analizarAudioTutor(
            @RequestParam("audio") MultipartFile audio,
            @RequestParam("pregunta") String pregunta,
            @RequestParam("tema") String tema,
            @RequestParam("nivelDificultad") String nivelDificultad,
            // Opcionales: si el frontend no los envía se asume el primer intento, que es el
            // comportamiento previo a la tutoría socrática.
            @RequestParam(value = "escalon", required = false) Integer escalon,
            @RequestParam(value = "pistaDisponible", required = false) String pistaDisponible,
            @RequestParam(value = "rondaId", required = false) String rondaId,
            @RequestParam(value = "turnoIndice", required = false) Integer turnoIndice) {
        SseEmitter emitter = new SseEmitter(120_000L);
        final String correo = org.springframework.security.core.context.SecurityContextHolder
                .getContext().getAuthentication().getName();
        final TurnoSeguro turno = turnoSeguro(correo, pregunta, escalon, rondaId, turnoIndice, emitter);
        if (turno == null) return emitter;
        com.example.tallerintegrador.seguridad.ContextoAsincrono.runAsync(() -> {
            try {
                tutorConversacionalAgent.analizarAudioTutor(
                        turno.pregunta(),
                        audio,
                        tema,
                        nivelDificultad,
                        turno.escalon(),
                        pistaDisponible,
                        correo,
                        emitter,
                        turno.alDecidir()
                );
            } catch (Exception e) {
                try {
                    emitter.send(SseEmitter.event().name("error").data("Error de audio: " + e.getMessage()));
                } catch (IOException ignored) {}
                emitter.complete();
            }
        });
        return emitter;
    }

    private record TurnoSeguro(String pregunta, Integer escalon,
                               java.util.function.BiConsumer<TutorConversacionalAgent.VeredictoTurno, String> alDecidir) {}

    /**
     * Para un alumno, la pregunta y el escalón salen de su sesión y el veredicto queda registrado
     * en ella. Devuelve null, tras avisar por el stream, si la sesión no es válida.
     */
    private TurnoSeguro turnoSeguro(String correo, String pregunta, Integer escalon, String rondaId,
                                    Integer indice, SseEmitter emitter) {
        var alumno = custodia.idDeAlumno(correo);
        if (alumno.isEmpty()) return new TurnoSeguro(pregunta, escalon, null);
        try {
            if (indice == null) throw new IllegalArgumentException("Falta el turno de la sesión.");
            var turno = custodia.turnoTutor(alumno.get(), rondaId, indice);
            return new TurnoSeguro(turno.enunciado(), turno.escalon(),
                    (veredicto, respuesta) -> custodia.registrarVeredicto(rondaId, indice, respuesta, veredicto));
        } catch (RuntimeException e) {
            try {
                emitter.send(SseEmitter.event().name("error").data(e.getMessage()));
            } catch (IOException ignored) {}
            emitter.complete();
            return null;
        }
    }

    // Records:
    public record PreguntaTutorRequest(String tema, String mongoId, int turno, List<String> preguntasEvitar,
                                       String rondaId, Integer totalTurnos) {}
    public record AnalisisOralRequest(
            String pregunta,
            String respuestaEstudiante,
            String tema,
            String nivelDificultad,
            // Intento del alumno en ESTA misma pregunta (1..3). Nullable: si el frontend no
            // lo envía, se asume el primer intento y el comportamiento es el de siempre.
            Integer escalon,
            // La pista que generarPreguntaTutor ya había producido para esta pregunta.
            String pistaDisponible,
            String rondaId,
            Integer turnoIndice
    ) {}
}
