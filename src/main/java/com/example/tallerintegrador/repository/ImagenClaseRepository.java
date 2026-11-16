package com.example.tallerintegrador.repository;

import com.example.tallerintegrador.entidades.postgres.ImagenClase;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface ImagenClaseRepository extends JpaRepository<ImagenClase, Long> {

    List<ImagenClase> findByClaseIdOrderByPasoAsc(Long claseId);
}
