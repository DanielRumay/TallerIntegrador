package com.example.tallerintegrador.repository;

import com.example.tallerintegrador.entidades.postgres.HojaRepaso;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface HojaRepasoRepository extends JpaRepository<HojaRepaso, Long> {

    List<HojaRepaso> findBySemanaIdOrderByGlobalDescIdAsc(Long semanaId);

    List<HojaRepaso> findByMaterialIdAndGradoId(Long materialId, Long gradoId);

    List<HojaRepaso> findByMaterialIdAndGradoIdIsNull(Long materialId);

    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying
    void deleteByMaterialId(Long materialId);
}
