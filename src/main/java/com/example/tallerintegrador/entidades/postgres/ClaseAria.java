package com.example.tallerintegrador.entidades.postgres;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * Mini clase en que Aria expone el mapa conceptual de una semana a un grado, con preguntas
 * intercaladas. Mismos estados que las hojas de repaso: se publica sola si pasa la verificación
 * contra el material; si no, espera al docente.
 */
@Getter
@Setter
@Entity
@Table(name = "clase_aria", indexes = @Index(name = "idx_clase_semana_grado", columnList = "semana_id, grado_id"))
public class ClaseAria {

    public static final String PUBLICADA = "PUBLICADA", BORRADOR = "BORRADOR", APROBADA = "APROBADA", OCULTA = "OCULTA";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "semana_id", nullable = false)
    private Long semanaId;

    @Column(name = "grado_id")
    private Long gradoId;

    @Column(name = "contenido_json", columnDefinition = "text", nullable = false)
    private String contenidoJson;

    @Column(nullable = false, length = 20)
    private String estado;

    @Column(columnDefinition = "text")
    private String observaciones;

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
