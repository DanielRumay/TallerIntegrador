package com.example.tallerintegrador.repository;

import com.example.tallerintegrador.entidades.postgres.ClaseAria;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface ClaseAriaRepository extends JpaRepository<ClaseAria, Long> {

    List<ClaseAria> findBySemanaIdOrderByIdAsc(Long semanaId);

    List<ClaseAria> findBySemanaIdAndGradoId(Long semanaId, Long gradoId);

    List<ClaseAria> findBySemanaIdAndGradoIdIsNull(Long semanaId);
}
