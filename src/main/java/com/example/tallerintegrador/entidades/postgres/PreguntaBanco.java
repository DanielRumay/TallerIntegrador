package com.example.tallerintegrador.entidades.postgres;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * Pregunta preparada al subir el material, para la primera charla de cada alumno de un grado.
 *
 * Con ella, la primera charla no se genera en el momento: se arma con preguntas del banco elegidas
 * al azar y con las alternativas mezcladas, así que dos compañeros no reciben la misma charla. Las
 * charlas siguientes ya dependen del dominio de cada alumno y se generan aparte.
 */
@Getter
@Setter
@Entity
@Table(name = "pregunta_banco", indexes = @Index(name = "idx_banco_semana_grado", columnList = "semana_id, grado_id"))
public class PreguntaBanco {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "semana_id", nullable = false)
    private Long semanaId;

    @Column(name = "grado_id")
    private Long gradoId;

    @Column(nullable = false, length = 40)
    private String tipo;

    @Column(nullable = false, length = 40)
    private String bloom;

    /** Nodo del mapa conceptual que evalúa, si se conoce. */
    @Column(length = 300)
    private String nodo;

    @Column(name = "pregunta_json", columnDefinition = "text", nullable = false)
    private String preguntaJson;

    @Column(name = "generada_en", nullable = false)
    private LocalDateTime generadaEn;

    /** Veces que se entregó: sirve para preferir las menos usadas y medir el reparto. */
    private Integer entregas;

    public static final String PENDIENTE = "PENDIENTE";
    public static final String APROBADA = "APROBADA";

    /**
     * Revisión del docente (04/12/2026): el docente decide qué preguntas llegan a sus alumnos.
     * PENDIENTE: Aria la preparó y espera al docente; el alumno no la recibe. APROBADA o null: el
     * alumno la recibe. null es el valor de las preguntas guardadas antes de existir la revisión,
     * que ya se estaban entregando y no se quitan de golpe.
     */
    @Column(length = 20)
    private String estado;

    /**
     * Cambios del docente que todavía no aprobó. Se guardan aparte para que el alumno siga viendo
     * la versión aprobada hasta que el docente apruebe; al aprobar, reemplazan a pregunta_json.
     */
    @Column(name = "borrador_json", columnDefinition = "text")
    private String borradorJson;

    @Column(name = "revisada_por")
    private Long revisadaPor;

    @Column(name = "revisada_en")
    private LocalDateTime revisadaEn;

    /** ¿Puede entregarse a un alumno? */
    public boolean aprobada() {
        return estado == null || APROBADA.equals(estado);
    }
}
