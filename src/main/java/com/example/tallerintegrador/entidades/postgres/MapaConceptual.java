package com.example.tallerintegrador.entidades.postgres;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * Mapa conceptual de un material: todos sus conceptos y detalles, con su importancia, sus
 * relaciones y la cita del material que respalda cada uno.
 *
 * Es la base de lo que se prepara al subir un material: el banco de preguntas y la clase de Aria
 * se arman sobre él. El docente lo revisa: puede aprobarlo, corregir la importancia de un nodo o
 * pedir que se rehaga. Estado como texto por la misma razón que HojaRepaso.
 */
@Getter
@Setter
@Entity
@Table(name = "mapa_conceptual", indexes = {
        @Index(name = "idx_mapa_material", columnList = "material_id"),
        @Index(name = "idx_mapa_semana", columnList = "semana_id")})
public class MapaConceptual {

    public static final String PUBLICADO = "PUBLICADO", BORRADOR = "BORRADOR", APROBADO = "APROBADO", OCULTO = "OCULTO";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "material_id", nullable = false)
    private Long materialId;

    @Column(name = "semana_id", nullable = false)
    private Long semanaId;

    @Column(name = "contenido_json", columnDefinition = "text", nullable = false)
    private String contenidoJson;

    @Column(nullable = false, length = 20)
    private String estado;

    /** Nodos cuya cita no aparece en el material: posibles invenciones que el docente debe ver. */
    @Column(name = "nodos_sin_evidencia")
    private Integer nodosSinEvidencia;

    private Integer nodos;

    /** Secciones del material con al menos un nodo, sobre el total: cuánto del material quedó mapeado. */
    @Column(name = "secciones_cubiertas")
    private Integer seccionesCubiertas;

    @Column(name = "secciones_total")
    private Integer seccionesTotal;

    @Column(name = "generado_en", nullable = false)
    private LocalDateTime generadoEn;

    @Column(name = "revisado_por")
    private Long revisadoPor;

    @Column(name = "revisado_en")
    private LocalDateTime revisadoEn;

    public boolean visibleParaAlumno() {
        return PUBLICADO.equals(estado) || APROBADO.equals(estado);
    }
}
