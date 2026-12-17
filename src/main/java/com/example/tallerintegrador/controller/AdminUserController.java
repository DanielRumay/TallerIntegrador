package com.example.tallerintegrador.controller;

import com.example.tallerintegrador.DTO.CreateUserRequest;
import com.example.tallerintegrador.DTO.UserResponseDTO;
import com.example.tallerintegrador.service.academico.AdminUserService;
import jakarta.validation.Valid;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/admin/usuarios")
@RequiredArgsConstructor
public class AdminUserController {

    @org.springframework.beans.factory.annotation.Value("${app.backup.descarga-habilitada:false}")
    private boolean descargaBackupHabilitada;


    private final AdminUserService adminUserService;
    private final Validator validator;

    @PreAuthorize("hasAuthority('PERM_CUENTAS_GESTIONAR')")
    @PostMapping("/crear")
    public ResponseEntity<?> crearUsuario(@Valid @RequestBody CreateUserRequest request) {
        try {
            return ResponseEntity.ok(adminUserService.registrarUsuario(request));
        } catch (com.example.tallerintegrador.exception.RecursoNoEncontradoException e) {
            throw e;
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    @PreAuthorize("hasAuthority('PERM_CUENTAS_GESTIONAR')")
    @DeleteMapping("/{id}")
    public ResponseEntity<?> eliminarUsuario(@PathVariable Long id) {
        try {
            adminUserService.eliminarUsuario(id);
            return ResponseEntity.ok(Map.of("message", "Usuario eliminado exitosamente"));
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.CONFLICT).body(Map.of(
                    "codigo", "USUARIO_CON_ACTIVIDAD",
                    "message", "Este usuario tiene actividad registrada (notas, accesos o matrículas). "
                            + "Para no perder su historial no se puede eliminar; puedes bloquear su cuenta."));
        } catch (com.example.tallerintegrador.exception.RecursoNoEncontradoException e) {
            throw e;
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    @PreAuthorize("hasAuthority('PERM_CUENTAS_GESTIONAR') or hasAuthority('PERM_CONTRASENAS_RESTABLECER')")
    @GetMapping
    public ResponseEntity<List<UserResponseDTO>> listarUsuarios() {
        return ResponseEntity.ok(adminUserService.obtenerTodosLosUsuarios());
    }

    public record AsignacionGrado(List<Long> ids, Long gradoId, Long seccionId) {}

    @PreAuthorize("hasAuthority('PERM_CUENTAS_GESTIONAR')")
    @GetMapping("/catalogo-academico")
    public ResponseEntity<?> catalogoAcademico() {
        return ResponseEntity.ok(adminUserService.catalogoAcademico());
    }

    @PreAuthorize("hasAuthority('PERM_CUENTAS_GESTIONAR')")
    @PutMapping("/grado-seccion")
    public ResponseEntity<?> asignarGradoSeccion(@RequestBody AsignacionGrado body) {
        try {
            int total = adminUserService.asignarGradoSeccion(body.ids(), body.gradoId(), body.seccionId());
            return ResponseEntity.ok(Map.of("message", "Grado asignado a " + total + (total == 1 ? " alumno." : " alumnos.")));
        } catch (com.example.tallerintegrador.exception.RecursoNoEncontradoException e) {
            throw e;
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @GetMapping("/metricas")
    public ResponseEntity<?> obtenerMetricasAdmin() {
        return ResponseEntity.ok(adminUserService.obtenerMetricasAdmin());
    }

    @PreAuthorize("hasAuthority('PERM_CUENTAS_GESTIONAR')")
    @PutMapping("/{id}/toggle-block")
    public ResponseEntity<?> toggleBlockUsuario(@PathVariable Long id) {
        try {
            boolean isBlocked = adminUserService.toggleBlockUsuario(id);
            return ResponseEntity.ok(Map.of(
                "message", "Estado de bloqueo actualizado", 
                "cuentaBloqueada", isBlocked
            ));
        } catch (com.example.tallerintegrador.exception.RecursoNoEncontradoException e) {
            throw e;
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    @PreAuthorize("hasAuthority('PERM_CUENTAS_GESTIONAR')")
    @PostMapping("/crear-masivo")
    public ResponseEntity<?> crearUsuariosMasivo(@RequestBody List<CreateUserRequest> requests) {
        if (requests != null) {
            for (CreateUserRequest req : requests) {
                var violations = validator.validate(req);
                if (!violations.isEmpty()) {
                    String msg = violations.iterator().next().getMessage();
                    return ResponseEntity.badRequest().body(Map.of("message", "Error en usuario " + req.name() + ": " + msg));
                }
            }
        }
        try {
            List<UserResponseDTO> creados = adminUserService.registrarUsuariosMasivo(requests);
            return ResponseEntity.ok(Map.of("message", "Se registraron " + creados.size() + " usuarios exitosamente.", "usuarios", creados));
        } catch (com.example.tallerintegrador.exception.RecursoNoEncontradoException e) {
            throw e;
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    @PreAuthorize("hasAuthority('PERM_CUENTAS_GESTIONAR')")
    @PutMapping("/{id}/desbloquear")
    public ResponseEntity<?> desbloquearUsuario(@PathVariable Long id) {
        try {
            adminUserService.desbloquearUsuario(id);
            return ResponseEntity.ok(Map.of("message", "Usuario desbloqueado exitosamente"));
        } catch (com.example.tallerintegrador.exception.RecursoNoEncontradoException e) {
            throw e;
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    @PreAuthorize("hasAuthority('PERM_CONTRASENAS_RESTABLECER')")
    @PutMapping("/{id}/change-password")
    public ResponseEntity<?> cambiarPasswordUsuario(@PathVariable Long id, @RequestBody Map<String, String> request) {
        try {
            String nuevaPassword = request.get("password");
            adminUserService.cambiarPasswordUsuario(id, nuevaPassword);
            return ResponseEntity.ok(Map.of("message", "Contraseña actualizada exitosamente"));
        } catch (com.example.tallerintegrador.exception.RecursoNoEncontradoException e) {
            throw e;
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    /**
     * Descarga de la base completa. Desactivada por defecto (RFS-11): una copia completa es
     * informacion muy sensible y no debe salir del servidor por la interfaz. El respaldo
     * programado sigue funcionando. Solo se habilita en local con BACKUP_DESCARGA=true.
     */
    @PreAuthorize("hasAuthority('SUPERADMIN')")
    @GetMapping("/backup")
    public ResponseEntity<?> backupDatabase() {
        if (!descargaBackupHabilitada) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "La descarga de la base de datos esta desactivada. "
                            + "Los respaldos se generan de forma automatica en el servidor."));
        }
        try {
            byte[] backupBytes = adminUserService.generarYGuardarBackup();
            String timestamp = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").format(java.time.LocalDateTime.now());
            String fileName = "colegio_db_backup_" + timestamp + ".sql";
            return ResponseEntity.ok()
                    .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + fileName + "\"")
                    .contentType(org.springframework.http.MediaType.parseMediaType("application/sql"))
                    .body(backupBytes);
        } catch (com.example.tallerintegrador.exception.RecursoNoEncontradoException e) {
            throw e;
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }
}