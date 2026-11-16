package com.example.tallerintegrador.entidades.postgres;

import jakarta.persistence.*;
import java.util.List;

@lombok.Getter
@lombok.Setter
@Entity
@Table(name = "grado")
public class Grado {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "nombre")
    private String nombre;

    @OneToMany(mappedBy = "grado")
    private List<Usuario> alumnos;

    @ManyToMany
    @JoinTable(name = "grado_curso", joinColumns = @JoinColumn(name = "grado_id"), inverseJoinColumns = @JoinColumn(name = "curso_id"))
    private List<Curso> cursos;
}