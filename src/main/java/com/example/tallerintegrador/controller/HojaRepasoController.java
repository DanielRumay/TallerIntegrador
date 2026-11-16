package com.example.tallerintegrador.controller;

import com.example.tallerintegrador.entidades.postgres.Rol;
import com.example.tallerintegrador.entidades.postgres.Usuario;
import com.example.tallerintegrador.service.academico.AccesoService;
import com.example.tallerintegrador.service.repaso.HojaRepasoService;
import com.example.tallerintegrador.service.util.IdHasher;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Hojas de repaso: el alumno ve las de su grado; el docente las revisa, edita, aprueba u oculta.
 */
@RestController
@RequestMapping("/hojas-repaso")
@RequiredArgsConstructor
public class HojaRepasoController {

    private final HojaRepasoService hojas;
    private final AccesoService acceso;
    private final IdHasher idHasher;

    /** Para el alumno: las hojas publicadas de su grado, y si todavía se están preparando. */
    @GetMapping("/semana/{semanaId}")
    public ResponseEntity<?> deSemana(@PathVariable String semanaId) {
        Long id = idHasher.decode(semanaId);
        acceso.exigirAccesoASemana(id);
        Usuario u = acceso.usuarioActual();
        if (u != null && u.getRol() != Rol.STUDENT) {
            return ResponseEntity.ok(new HojaRepasoService.ParaAlumno(
                    hojas.paraDocente(id).stream().filter(v -> !"OCULTA".equals(v.estado())).toList(), false));
        }
        return ResponseEntity.ok(hojas.paraAlumno(id, u));
    }

    /** Para el docente: todas, con estado, observaciones de la verificación y legibilidad. */
    @GetMapping("/semana/{semanaId}/revision")
    @PreAuthorize("hasAuthority('TEACHER') or hasAuthority('PERM_CURSOS_GESTIONAR')")
    public ResponseEntity<?> revision(@PathVariable String semanaId) {
        Long id = idHasher.decode(semanaId);
        acceso.exigirAccesoASemana(id);
        return ResponseEntity.ok(hojas.paraDocente(id));
    }

    @PutMapping("/{hojaId}")
    @PreAuthorize("hasAuthority('TEACHER') or hasAuthority('PERM_CURSOS_GESTIONAR')")
    public ResponseEntity<?> revisar(@PathVariable Long hojaId, @RequestBody RevisionRequest req) {
        try {
            acceso.exigirAccesoASemana(hojas.semanaDe(hojaId));
            Usuario u = acceso.usuarioActual();
            return ResponseEntity.ok(hojas.revisarComoDocente(hojaId, req.contenido(), req.estado(), u == null ? null : u.getId()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    /** Vuelve a escribir las hojas no aprobadas de la semana, en segundo plano. */
    @PostMapping("/semana/{semanaId}/regenerar")
    @PreAuthorize("hasAuthority('TEACHER') or hasAuthority('PERM_CURSOS_GESTIONAR')")
    public ResponseEntity<?> regenerar(@PathVariable String semanaId) {
        Long id = idHasher.decode(semanaId);
        acceso.exigirAccesoASemana(id);
        hojas.regenerar(id);
        return ResponseEntity.accepted().body(Map.of("mensaje", "Aria está escribiendo las hojas de nuevo."));
    }

    public record RevisionRequest(Map<String, Object> contenido, String estado) {}
}
