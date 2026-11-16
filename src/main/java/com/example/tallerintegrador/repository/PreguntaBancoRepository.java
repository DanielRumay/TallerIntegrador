package com.example.tallerintegrador.repository;

import com.example.tallerintegrador.entidades.postgres.PreguntaBanco;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Repository
public interface PreguntaBancoRepository extends JpaRepository<PreguntaBanco, Long> {

    List<PreguntaBanco> findBySemanaIdAndGradoId(Long semanaId, Long gradoId);

    List<PreguntaBanco> findBySemanaIdAndGradoIdIsNull(Long semanaId);

    List<PreguntaBanco> findBySemanaId(Long semanaId);

    @Transactional
    @Modifying
    void deleteBySemanaId(Long semanaId);
}
