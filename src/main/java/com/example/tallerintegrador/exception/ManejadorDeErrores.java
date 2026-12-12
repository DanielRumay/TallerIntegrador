package com.example.tallerintegrador.exception;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Traduce los fallos de la capa de IA a una respuesta que la interfaz sepa interpretar.
 *
 * El codigo IA_NO_DISPONIBLE es el contrato con el frontend: cuando llega, la aplicacion
 * muestra a Aria descansando y le dice al estudiante que vuelva en unos minutos, en vez de
 * una pantalla de error generica.
 */
@Slf4j
@RestControllerAdvice
public class ManejadorDeErrores {

    public static final String CODIGO_IA_NO_DISPONIBLE = "IA_NO_DISPONIBLE";

    @ExceptionHandler(RecursoNoEncontradoException.class)
    public ResponseEntity<Map<String, Object>> noEncontrado(RecursoNoEncontradoException e) {
        log.warn("[404] {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                "codigo", "RECURSO_NO_ENCONTRADO",
                "mensaje", e.getMessage(),
                "reintentable", false
        ));
    }

    /**
     * Un formulario con datos que no pasan las validaciones (@Valid), por ejemplo una contraseña
     * de menos de 6 caracteres al crear un alumno. Sin esto, Spring respondía un 400 sin el texto
     * de la validación y la interfaz solo mostraba "error 400". Se devuelve el primer mensaje en
     * "message" (lo que leen los formularios) y todos por campo en "errores".
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> datosInvalidos(MethodArgumentNotValidException e) {
        Map<String, String> errores = new LinkedHashMap<>();
        for (FieldError f : e.getBindingResult().getFieldErrors()) {
            errores.putIfAbsent(f.getField(), f.getDefaultMessage());
        }
        String mensaje = errores.isEmpty()
                ? e.getBindingResult().getAllErrors().stream().findFirst()
                        .map(ObjectError::getDefaultMessage).orElse("Revisa los datos del formulario.")
                : errores.values().iterator().next();
        log.info("[400] Datos inválidos: {}", errores.isEmpty() ? mensaje : errores.keySet());
        return ResponseEntity.badRequest().body(Map.of(
                "codigo", "DATOS_INVALIDOS",
                "message", mensaje,
                "mensaje", mensaje,
                "errores", errores,
                "reintentable", false
        ));
    }

    @ExceptionHandler(IaNoDisponibleException.class)
    public ResponseEntity<Map<String, Object>> iaNoDisponible(IaNoDisponibleException e) {
        log.warn("[IA] Servicio no disponible: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                "codigo", CODIGO_IA_NO_DISPONIBLE,
                "mensaje", "Aria esta descansando. Vuelve a intentarlo en unos minutos.",
                "reintentable", true
        ));
    }
}
