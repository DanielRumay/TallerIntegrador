package com.example.tallerintegrador.repository;

import com.example.tallerintegrador.entidades.postgres.MapaConceptual;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Repository
public interface MapaConceptualRepository extends JpaRepository<MapaConceptual, Long> {

    Optional<MapaConceptual> findFirstByMaterialIdOrderByIdDesc(Long materialId);

    List<MapaConceptual> findBySemanaIdOrderByIdAsc(Long semanaId);

    @Transactional
    @Modifying
    void deleteByMaterialId(Long materialId);
}
