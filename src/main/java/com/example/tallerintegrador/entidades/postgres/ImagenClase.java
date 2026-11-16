package com.example.tallerintegrador.entidades.postgres;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * Ilustración generada para un paso de la clase de Aria.
 *
 * Una imagen enseña tanto como el texto, y una generada puede dibujar algo falso. Por eso nunca se
 * muestra al alumno sin que el docente la apruebe: un agente la valida primero contra el paso y,
 * si pasa, queda PENDIENTE hasta que el docente la vea.
 */
@Getter
@Setter
@Entity
@Table(name = "imagen_clase", indexes = @Index(name = "idx_imagen_clase", columnList = "clase_id"))
public class ImagenClase {

    public static final String PENDIENTE = "PENDIENTE", APROBADA = "APROBADA", RECHAZADA = "RECHAZADA", FALLIDA = "FALLIDA";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "clase_id", nullable = false)
    private Long claseId;

    /** Índice del paso de la clase, desde 0. */
    @Column(nullable = false)
    private Integer paso;

    @Column(nullable = false, length = 20)
    private String estado;

    /** Estilo por edad: con animales hasta 1.° de secundaria, sobrio después. */
    @Column(length = 20)
    private String estilo;

    @Column(columnDefinition = "text")
    private String prompt;

    /** Lo que dijo el validador automático. */
    @Column(columnDefinition = "text")
    private String validacion;

    @Column(columnDefinition = "bytea")
    private byte[] datos;

    @Column(name = "creada_en", nullable = false)
    private LocalDateTime creadaEn;

    @Column(name = "revisada_por")
    private Long revisadaPor;
}
