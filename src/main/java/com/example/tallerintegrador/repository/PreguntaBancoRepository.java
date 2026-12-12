package com.example.tallerintegrador.repository;

import com.example.tallerintegrador.entidades.postgres.PreguntaBanco;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;

@Repository
public interface PreguntaBancoRepository extends JpaRepository<PreguntaBanco, Long> {

    List<PreguntaBanco> findBySemanaIdAndGradoId(Long semanaId, Long gradoId);

    List<PreguntaBanco> findBySemanaIdAndGradoIdIsNull(Long semanaId);

    List<PreguntaBanco> findBySemanaId(Long semanaId);

    /** Filas [semanaId, tipo, cantidad]: para contar el banco de varias semanas en una sola consulta. */
    @Query("select b.semanaId, b.tipo, count(b) from PreguntaBanco b where b.semanaId in :ids group by b.semanaId, b.tipo")
    List<Object[]> contarPorSemanaYTipo(@Param("ids") Collection<Long> ids);

    @Transactional
    @Modifying
    void deleteBySemanaId(Long semanaId);
}
