package com.example.tallerintegrador.entidades.postgres;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * Hoja de repaso de un tema, escrita para un grado concreto a partir del material del docente.
 *
 * POR GRADO. La misma lección de "el sujeto" se explica distinto a 3.° de primaria que a
 * 2.° de secundaria, así que hay una hoja por tema y por grado matriculado en el curso.
 *
 * ESTADO. PUBLICADA si pasó la verificación automática contra el material; BORRADOR si no la
 * pasó y espera al docente; APROBADA si el docente la revisó; OCULTA si el docente la retiró.
 * Se guarda como texto y no como enum para no arrastrar la restricción CHECK que Hibernate crea
 * con ddl-auto, que obliga a migrar cada vez que se añade un estado.
 */
@Getter
@Setter
@Entity
@Table(name = "hoja_repaso", indexes = {
        @Index(name = "idx_hoja_material_grado", columnList = "material_id, grado_id"),
        @Index(name = "idx_hoja_semana", columnList = "semana_id")})
public class HojaRepaso {

    public static final String PUBLICADA = "PUBLICADA", BORRADOR = "BORRADOR", APROBADA = "APROBADA", OCULTA = "OCULTA";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "material_id", nullable = false)
    private Long materialId;

    @Column(name = "semana_id", nullable = false)
    private Long semanaId;

    /** Null si el grado no se conoce: entonces se escribe para secundaria en general. */
    @Column(name = "grado_id")
    private Long gradoId;

    @Column(nullable = false, length = 300)
    private String tema;

    /** Resumen de todo el material, que el alumno puede elegir en lugar de un tema. */
    @Column(nullable = false)
    private boolean global;

    @Column(name = "contenido_json", columnDefinition = "text", nullable = false)
    private String contenidoJson;

    @Column(nullable = false, length = 20)
    private String estado;

    /** Lo que la verificación automática encontró, para que el docente lo vea. */
    @Column(columnDefinition = "text")
    private String observaciones;

    /** Si el tema supera lo esperado para el grado y la hoja trae una ruta de ideas previas. */
    @Column(name = "con_puente")
    private Boolean conPuente;

    /** Índice de Szigriszt de la explicación, para comparar con el umbral del ciclo. */
    private Double legibilidad;

    private Integer intentos;

    @Column(name = "generada_en", nullable = false)
    private LocalDateTime generadaEn;

    @Column(name = "revisada_por")
    private Long revisadaPor;

    @Column(name = "revisada_en")
    private LocalDateTime revisadaEn;

    public boolean visibleParaAlumno() {
        return PUBLICADA.equals(estado) || APROBADA.equals(estado);
    }
}
