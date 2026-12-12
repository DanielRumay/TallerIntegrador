package com.example.tallerintegrador.controller;

import com.example.tallerintegrador.entidades.postgres.RegistroAuditoria;
import com.example.tallerintegrador.entidades.postgres.Rol;
import com.example.tallerintegrador.service.academico.AuditoriaService;
import com.example.tallerintegrador.entidades.postgres.Usuario;
import com.example.tallerintegrador.service.academico.AccesoService;
import com.example.tallerintegrador.service.repaso.BancoCharlaService;
import com.example.tallerintegrador.service.repaso.ClaseAriaService;
import com.example.tallerintegrador.service.repaso.MapaConceptualService;
import com.example.tallerintegrador.service.repaso.PreparacionDeMaterial;
import com.example.tallerintegrador.service.repaso.EstadoPreparacion;
import com.example.tallerintegrador.service.util.IdHasher;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Lo que se prepara al subir un material: el mapa conceptual y la clase de Aria. El alumno ve lo
 * publicado de su grado; el docente revisa, corrige, aprueba, oculta o pide que se rehaga.
 */
@RestController
@RequiredArgsConstructor
public class PreparacionController {

    private static final String DOCENTE = "hasAuthority('TEACHER') or hasAuthority('PERM_CURSOS_GESTIONAR')";

    private final MapaConceptualService mapas;
    private final ClaseAriaService clases;
    private final BancoCharlaService banco;
    private final PreparacionDeMaterial preparacion;
    private final EstadoPreparacion estadoPreparacion;
    private final AccesoService acceso;
    private final IdHasher idHasher;
    private final AuditoriaService auditoria;

    // ── Mapa conceptual ─────────────────────────────────────────────────────────────

    @GetMapping("/mapas/semana/{semanaId}")
    public ResponseEntity<?> mapas(@PathVariable String semanaId) {
        Long id = idHasher.decode(semanaId);
        acceso.exigirAccesoASemana(id);
        Usuario u = acceso.usuarioActual();
        boolean alumno = u == null || u.getRol() == Rol.STUDENT;
        return ResponseEntity.ok(alumno ? mapas.paraAlumno(id) : mapas.paraDocente(id));
    }

    @PutMapping("/mapas/{mapaId}")
    @PreAuthorize(DOCENTE)
    public ResponseEntity<?> revisarMapa(@PathVariable Long mapaId, @RequestBody RevisionMapa req) {
        try {
            acceso.exigirAccesoASemana(mapas.semanaDe(mapaId));
            Usuario u = acceso.usuarioActual();
            Long docenteId = u == null ? null : u.getId();
            boolean decisionCambiada = mapas.decidir(mapaId, req.decisiones(), docenteId);
            decisionCambiada |= mapas.corregirVersiones(mapaId, req.versiones(), docenteId);
            boolean editado = req.nodos() != null || req.relaciones() != null;
            if (editado) mapas.editar(mapaId, req.nodos(), req.relaciones(), docenteId);
            var vista = mapas.revisar(mapaId, req.importancias(), req.quitar(), req.estado(), docenteId);
            if (decisionCambiada) preparacion.decisionCambiada(mapaId);
            if (editado) auditoria.registrar(RegistroAuditoria.Accion.MAPA_EDITADO, "mapa_conceptual", mapaId, null);
            boolean cambioContenido = editado || (req.importancias() != null && !req.importancias().isEmpty()) || (req.quitar() != null && !req.quitar().isEmpty());
            if (cambioContenido) preparacion.mapaCorregido(mapaId);
            return ResponseEntity.ok(vista);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/mapas/{mapaId}/regenerar")
    @PreAuthorize(DOCENTE)
    public ResponseEntity<?> regenerarMapa(@PathVariable Long mapaId) {
        acceso.exigirAccesoASemana(mapas.semanaDe(mapaId));
        preparacion.regenerarMapa(mapaId);
        return ResponseEntity.accepted().body(Map.of("mensaje", "Aria está leyendo el material de nuevo."));
    }

    // ── Clase de Aria ───────────────────────────────────────────────────────────────

    @GetMapping("/clases/semana/{semanaId}")
    public ResponseEntity<?> clase(@PathVariable String semanaId) {
        Long id = idHasher.decode(semanaId);
        acceso.exigirAccesoASemana(id);
        return ResponseEntity.ok(clases.paraAlumno(id, acceso.usuarioActual()));
    }

    @GetMapping("/clases/semana/{semanaId}/revision")
    @PreAuthorize(DOCENTE)
    public ResponseEntity<?> revisionClases(@PathVariable String semanaId) {
        Long id = idHasher.decode(semanaId);
        acceso.exigirAccesoASemana(id);
        return ResponseEntity.ok(Map.of("clases", clases.paraDocente(id), "banco", banco.resumen(id)));
    }

    /** En qué va la preparación en segundo plano de la semana (mapa, banco, clase, hojas). */
    @GetMapping("/clases/semana/{semanaId}/preparacion")
    @PreAuthorize(DOCENTE)
    public ResponseEntity<?> estadoPreparacion(@PathVariable String semanaId) {
        Long id = idHasher.decode(semanaId);
        acceso.exigirAccesoASemana(id);
        return ResponseEntity.ok(estadoPreparacion.deSemana(id));
    }

    /** Las semanas del curso con preparación en curso; la ven docente y alumno en la lista de semanas. */
    @GetMapping("/clases/curso/{cursoId}/preparacion")
    public ResponseEntity<?> semanasEnPreparacion(@PathVariable String cursoId) {
        Long id = idHasher.decode(cursoId);
        acceso.exigirAccesoACurso(id);
        return ResponseEntity.ok(Map.of("semanas", estadoPreparacion.semanasEnPreparacion(id).stream().map(idHasher::encode).toList()));
    }

    /** Las preguntas que Aria preparó para las charlas de la semana, para revisarlas. */
    @GetMapping("/clases/semana/{semanaId}/banco")
    @PreAuthorize(DOCENTE)
    public ResponseEntity<?> bancoDeCharla(@PathVariable String semanaId) {
        Long id = idHasher.decode(semanaId);
        acceso.exigirAccesoASemana(id);
        return ResponseEntity.ok(Map.of("preguntas", banco.paraDocente(id)));
    }

    // ── Revisión del banco: el docente decide qué preguntas llegan a sus alumnos ──────

    /** Guarda cambios como borrador; el alumno sigue viendo la versión aprobada hasta aprobar. */
    @PutMapping("/clases/banco/{preguntaId}")
    @PreAuthorize(DOCENTE)
    public ResponseEntity<?> editarPreguntaBanco(@PathVariable Long preguntaId, @RequestBody Map<String, Object> cambios) {
        try {
            acceso.exigirAccesoASemana(banco.semanaDe(preguntaId));
            banco.editar(preguntaId, cambios);
            auditoria.registrar(RegistroAuditoria.Accion.BANCO_PREGUNTA_EDITADA, "pregunta_banco", preguntaId, null);
            return ResponseEntity.ok(Map.of("guardada", true));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @DeleteMapping("/clases/banco/{preguntaId}/borrador")
    @PreAuthorize(DOCENTE)
    public ResponseEntity<?> descartarCambiosBanco(@PathVariable Long preguntaId) {
        try {
            acceso.exigirAccesoASemana(banco.semanaDe(preguntaId));
            banco.descartarBorrador(preguntaId);
            return ResponseEntity.ok(Map.of("descartados", true));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/clases/banco/{preguntaId}/aprobar")
    @PreAuthorize(DOCENTE)
    public ResponseEntity<?> aprobarPreguntaBanco(@PathVariable Long preguntaId) {
        try {
            acceso.exigirAccesoASemana(banco.semanaDe(preguntaId));
            Usuario u = acceso.usuarioActual();
            banco.aprobar(preguntaId, u == null ? null : u.getId());
            auditoria.registrar(RegistroAuditoria.Accion.BANCO_PREGUNTA_APROBADA, "pregunta_banco", preguntaId, null);
            return ResponseEntity.ok(Map.of("aprobada", true));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @DeleteMapping("/clases/banco/{preguntaId}")
    @PreAuthorize(DOCENTE)
    public ResponseEntity<?> rechazarPreguntaBanco(@PathVariable Long preguntaId) {
        try {
            acceso.exigirAccesoASemana(banco.semanaDe(preguntaId));
            banco.rechazar(preguntaId);
            auditoria.registrar(RegistroAuditoria.Accion.BANCO_PREGUNTA_RECHAZADA, "pregunta_banco", preguntaId, null);
            return ResponseEntity.ok(Map.of("rechazada", true));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    /** Aprueba de una vez las pendientes y los cambios guardados de la semana. */
    @PostMapping("/clases/semana/{semanaId}/banco/aprobar")
    @PreAuthorize(DOCENTE)
    public ResponseEntity<?> aprobarLoteBanco(@PathVariable String semanaId) {
        Long id = idHasher.decode(semanaId);
        acceso.exigirAccesoASemana(id);
        Usuario u = acceso.usuarioActual();
        int n = banco.aprobarLote(id, u == null ? null : u.getId());
        auditoria.registrar(RegistroAuditoria.Accion.BANCO_LOTE_APROBADO, "semana", id, n + " preguntas");
        return ResponseEntity.ok(Map.of("aprobadas", n));
    }

    /** Vuelve a llenar las celdas cortas (tras rechazar). Gasta llamadas a Gemini; corre en segundo plano. */
    @PostMapping("/clases/semana/{semanaId}/banco/reponer")
    @PreAuthorize(DOCENTE)
    public ResponseEntity<?> reponerBanco(@PathVariable String semanaId) {
        Long id = idHasher.decode(semanaId);
        acceso.exigirAccesoASemana(id);
        if (!banco.reponer(id)) return ResponseEntity.badRequest().body(Map.of("error", "La semana no tiene material visible."));
        auditoria.registrar(RegistroAuditoria.Accion.BANCO_REPUESTO, "semana", id, null);
        return ResponseEntity.accepted().body(Map.of("reponiendo", true));
    }

    @PutMapping("/clases/{claseId}")
    @PreAuthorize(DOCENTE)
    public ResponseEntity<?> revisarClase(@PathVariable Long claseId, @RequestBody Map<String, String> req) {
        try {
            acceso.exigirAccesoASemana(clases.semanaDe(claseId));
            Usuario u = acceso.usuarioActual();
            return ResponseEntity.ok(clases.revisar(claseId, req.get("estado"), u == null ? null : u.getId()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PutMapping("/clases/imagen/{imagenId}")
    @PreAuthorize(DOCENTE)
    public ResponseEntity<?> revisarImagen(@PathVariable Long imagenId, @RequestBody Map<String, String> req) {
        try {
            acceso.exigirAccesoASemana(clases.semanaDeImagen(imagenId));
            Usuario u = acceso.usuarioActual();
            clases.revisarImagen(imagenId, req.get("estado"), u == null ? null : u.getId());
            return ResponseEntity.ok(Map.of("estado", req.get("estado")));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    /** La imagen aparte del JSON, con caché del navegador: si se vuelve a dibujar, cambia su `url`. */
    @GetMapping("/clases/imagen/{imagenId}/archivo")
    public ResponseEntity<?> archivoImagen(@PathVariable Long imagenId) {
        try {
            acceso.exigirAccesoASemana(clases.semanaDeImagen(imagenId));
            Usuario u = acceso.usuarioActual();
            var a = clases.archivo(imagenId, u != null && u.getRol() != Rol.STUDENT);
            return ResponseEntity.ok()
                    .contentType(org.springframework.http.MediaType.parseMediaType(a.tipo()))
                    .cacheControl(org.springframework.http.CacheControl.maxAge(java.time.Duration.ofDays(7)).cachePrivate())
                    .body(a.datos());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @PostMapping("/clases/imagen/{imagenId}/otra")
    @PreAuthorize(DOCENTE)
    public ResponseEntity<?> otraImagen(@PathVariable Long imagenId) {
        try {
            acceso.exigirAccesoASemana(clases.semanaDeImagen(imagenId));
            clases.otraImagen(imagenId);
            return ResponseEntity.accepted().body(Map.of("mensaje", "Aria está dibujando otra versión."));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    /** @param decisiones tema de la contradicción → DATOS, TEXTO o NO_EVALUAR */
    public record RevisionMapa(Map<String, String> importancias, List<String> quitar, String estado, Map<String, String> decisiones,
                               List<Map<String, Object>> nodos, List<Map<String, Object>> relaciones, Map<String, String> versiones) {}
}
