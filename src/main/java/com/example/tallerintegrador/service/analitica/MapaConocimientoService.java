package com.example.tallerintegrador.service.analitica;

import com.example.tallerintegrador.entidades.postgres.Curso;
import com.example.tallerintegrador.entidades.postgres.DominioConceptoAlumno;
import com.example.tallerintegrador.repository.DominioConceptoAlumnoRepository;
import com.example.tallerintegrador.service.util.IdHasher;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Mapa de conocimiento concepto × nivel de Bloom, agrupado por curso.
 *
 * El mapa de calor original (RendimientoService.obtenerMapaCalor) agrega por curso/semana
 * porque es lo único que el esquema anterior permitía: Pregunta no guardaba concepto ni
 * nivel de Bloom. Este servicio lee dominio_concepto_alumno (ver ConocimientoBktService) y
 * expone, por curso, cada tema con su probabilidad de dominio real — no un % de aciertos
 * crudo — para que el alumno vea explícitamente qué tema puntual le falta entender, no solo
 * "esta semana te fue regular".
 *
 * "intensidadCalor" = 1 − probabilidadDominio: es el eje visual pensado para el frontend
 * (mismo lenguaje que un mapa de calor real — cuanto más caliente/rojo, más urge repasar
 * ese tema, igual que en un mapa de densidad de incidentes un punto caliente es "aquí hay
 * más problema", no "aquí hay más de lo bueno").
 *
 * Endpoint nuevo y aditivo (GET /rendimiento/mapa-conocimiento/{usuarioId}): no reemplaza
 * /mapa-calor, que el frontend actual sigue consumiendo sin cambios.
 */
@Service
@RequiredArgsConstructor
public class MapaConocimientoService {

    private final DominioConceptoAlumnoRepository repository;
    private final IdHasher idHasher;

    private static final int OBSERVACIONES_MINIMAS_CONFIABLES = NivelDeLogro.OBSERVACIONES_MINIMAS;

    @Transactional(readOnly = true)
    public List<Map<String, Object>> obtenerMapaDeConocimiento(Long usuarioId) {
        List<DominioConceptoAlumno> registros = repository.findByUsuarioIdOrderByConceptoAsc(usuarioId);

        Map<String, List<DominioConceptoAlumno>> porCurso = registros.stream()
                .collect(Collectors.groupingBy(
                        this::claveCurso,
                        LinkedHashMap::new,
                        Collectors.toList()));

        return porCurso.entrySet().stream()
                .map(e -> aGrupoCurso(e.getValue()))
                .sorted(Comparator.comparing(g -> (String) g.get("cursoNombre"),
                        Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
    }

    private String claveCurso(DominioConceptoAlumno registro) {
        return registro.getCurso() != null ? String.valueOf(registro.getCurso().getId()) : "SIN_CURSO";
    }

    private Map<String, Object> aGrupoCurso(List<DominioConceptoAlumno> registrosDelCurso) {
        Curso curso = registrosDelCurso.get(0).getCurso();

        // Un concepto es UNA fila del mapa: antes cada nivel de Bloom salía como tema aparte y
        // bastaba uno fácil para pintarlo de verde.
        LocalDateTime ahora = LocalDateTime.now();
        List<Map<String, Object>> temas = registrosDelCurso.stream()
                .collect(Collectors.groupingBy(DominioConceptoAlumno::getConcepto, LinkedHashMap::new, Collectors.toList()))
                .values().stream()
                .map(filas -> aTema(filas, ahora))
                .sorted(Comparator.comparingDouble(t -> -(double) t.get("intensidadCalor"))) // más urgente primero
                .toList();

        long temasDebiles = temas.stream().filter(t -> "DEBIL".equals(t.get("nivel"))).count();
        OptionalDouble promedioDominio = registrosDelCurso.stream()
                .mapToDouble(DominioConceptoAlumno::getProbabilidadDominio)
                .average();

        Map<String, Object> grupo = new LinkedHashMap<>();
        grupo.put("cursoId", curso != null ? curso.getId() : null);
        grupo.put("cursoNombre", curso != null ? curso.getNombre() : "Sin curso asignado");
        grupo.put("cursoColor", curso != null ? curso.getColor() : "primary");
        grupo.put("cursoEmoji", curso != null ? curso.getEmoji() : "📚");
        grupo.put("totalTemas", temas.size());
        grupo.put("temasDebiles", temasDebiles);
        grupo.put("promedioDominio", promedioDominio.isPresent()
                ? Math.round(promedioDominio.getAsDouble() * 1000.0) / 1000.0 : null);
        grupo.put("temas", temas);
        return grupo;
    }

    private Map<String, Object> aTema(List<DominioConceptoAlumno> filas, LocalDateTime ahora) {
        NivelDeLogro.Evaluacion logro = NivelDeLogro.evaluar(filas, ahora);
        // La semana y la etiqueta salen de la fila practicada más recientemente.
        DominioConceptoAlumno registro = filas.stream()
                .max(Comparator.comparing(DominioConceptoAlumno::getFechaActualizacion, Comparator.nullsFirst(Comparator.naturalOrder())))
                .orElse(filas.get(0));
        double p = logro.probabilidad();
        boolean confiable = logro.observaciones() >= OBSERVACIONES_MINIMAS_CONFIABLES;
        String nivel = logro.nivelLegado();

        Map<String, Object> tema = new LinkedHashMap<>();
        // Se muestra la etiqueta legible; `concepto` es la clave de agrupacion, no un texto
        // para leer. Los registros anteriores a la canonizacion no tienen etiqueta: para
        // esos se recompone una a partir de la clave.
        tema.put("concepto",
                registro.getConceptoEtiqueta() != null && !registro.getConceptoEtiqueta().isBlank()
                        ? registro.getConceptoEtiqueta()
                        : com.example.tallerintegrador.service.util.NormalizadorConcepto
                                .paraMostrar(registro.getConcepto()));
        // Ejes del mapa temporal: sin estos dos, el frontend no puede situar el concepto en
        // una columna de semana y solo puede dibujar una nube sin orden.
        // El id de la semana viaja CODIFICADO, igual que en el resto de la API (SemanaMapper).
        // Con el id crudo, el filtro "solo esta semana" del frontend comparaba un numero contra
        // el hash de la URL, nunca coincidia, y "Como llevas esta semana" salia siempre vacio.
        tema.put("semanaId", registro.getSemana() != null ? idHasher.encode(registro.getSemana().getId()) : null);
        tema.put("semanaNumero", registro.getSemana() != null ? registro.getSemana().getNumSem() : null);
        tema.put("semanaTema", registro.getSemana() != null ? registro.getSemana().getNombreTema() : null);
        tema.put("nivelBloom", logro.nivelBloomMaximo());
        tema.put("dominio", logro.dominioMaximo());
        tema.put("probabilidadDominio", Math.round(p * 1000.0) / 1000.0);
        tema.put("intensidadCalor", Math.round((1 - p) * 1000.0) / 1000.0);
        tema.put("observaciones", logro.observaciones());
        tema.put("confiable", confiable);
        // El umbral viaja con el dato para que la interfaz pueda decir "te faltan 2 preguntas"
        // en vez de un "aún faltan datos" sin horizonte, y sin copiar el número en el frontend.
        tema.put("observacionesMinimas", OBSERVACIONES_MINIMAS_CONFIABLES);
        tema.put("nivel", nivel);
        tema.put("logro", logro.logro().name());
        tema.put("diasConEvidencia", logro.diasConEvidencia());
        tema.put("actualizadoEn", logro.ultimaEvidencia());
        return tema;
    }
}
