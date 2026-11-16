package com.example.tallerintegrador.controller;

import com.example.tallerintegrador.service.academico.AccesoService;
import com.example.tallerintegrador.service.academico.LibroService;
import com.example.tallerintegrador.service.util.IdHasher;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

/**
 * Subir un libro o cuaderno completo, elegir qué capítulos guardar y repartirlos en semanas.
 * Ver LibroService.
 */
@RestController
@RequestMapping("/libros")
@RequiredArgsConstructor
@PreAuthorize("hasAuthority('TEACHER')")
public class LibroController {

    private final LibroService libros;
    private final AccesoService acceso;
    private final IdHasher idHasher;

    @PostMapping(value = "/curso/{cursoId}/analizar", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> analizar(@PathVariable String cursoId, @RequestParam("archivo") MultipartFile archivo) {
        Long id = idHasher.decode(cursoId);
        acceso.exigirAccesoACurso(id);
        try {
            return ResponseEntity.ok(libros.analizar(archivo, id));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", "No se pudo leer el libro: " + e.getMessage()));
        }
    }

    @PostMapping("/{libroId}/repartir")
    public ResponseEntity<?> repartir(@PathVariable String libroId, @RequestBody Reparto req) {
        Long cursoId = idHasher.decode(req.cursoId());
        acceso.exigirAccesoACurso(cursoId);
        try {
            return ResponseEntity.ok(Map.of("partes", libros.repartir(libroId, cursoId, req.asignaciones())));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(Map.of("error", "No se pudo repartir el libro: " + e.getMessage()));
        }
    }

    public record Reparto(String cursoId, List<LibroService.Asignacion> asignaciones) {}
}
