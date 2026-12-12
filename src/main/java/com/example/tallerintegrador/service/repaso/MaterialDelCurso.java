package com.example.tallerintegrador.service.repaso;

import com.example.tallerintegrador.entidades.postgres.Grado;
import com.example.tallerintegrador.entidades.postgres.Rol;
import com.example.tallerintegrador.repository.GradoRepository;
import com.example.tallerintegrador.repository.MaterialRepository;
import com.example.tallerintegrador.repository.MatriculaRepository;
import com.example.tallerintegrador.service.ia.MarcoCneb;
import com.example.tallerintegrador.service.ia.PerfilAudiencia;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Lo que el trabajo de fondo necesita saber de un material: su semana, su curso y para qué grados
 * hay que preparar contenido. Se lee dentro de una transacción corta, porque el trabajo de fondo
 * corre fuera de cualquier petición y las relaciones del curso son perezosas.
 */
@Component
@RequiredArgsConstructor
public class MaterialDelCurso {

    private final MaterialRepository materiales;
    private final MatriculaRepository matriculas;
    private final GradoRepository grados;
    private final MarcoCneb marcoCneb;
    private final PlatformTransactionManager transacciones;

    public GradoRepository grados() {
        return grados;
    }

    public record Origen(Long materialId, String mongoId, Long semanaId, String curso, Long cursoId, Long gradoCurso) {}

    public Origen origen(Long materialId) {
        return new TransactionTemplate(transacciones).execute(s -> materiales.findById(materialId).map(m -> {
            var semana = m.getSemana();
            var curso = semana == null ? null : semana.getCurso();
            return new Origen(m.getId(), m.getMongoId(), semana == null ? null : semana.getId(),
                    curso == null ? "" : curso.getNombre(), curso == null ? null : curso.getId(),
                    curso == null || curso.getGrado() == null ? null : curso.getGrado().getId());
        }).orElse(null));
    }

    /** Id del material a partir de su archivo en Mongo. */
    public java.util.Optional<Long> materialPorMongo(String mongoId) {
        return materiales.findByMongoId(mongoId).map(m -> m.getId());
    }

    /** Un material visible de la semana (el más reciente), para volver a llenar su banco. */
    public java.util.Optional<Long> materialDeSemana(Long semanaId) {
        return materiales.findBySemanaId(semanaId).stream().filter(m -> m.isVisible())
                .max(java.util.Comparator.comparing(m -> m.getId())).map(m -> m.getId());
    }

    /** Grados de los alumnos matriculados; si ninguno tiene grado, el del curso; si tampoco, null. */
    public Set<Long> gradosDe(Origen o) {
        Set<Long> ids = new LinkedHashSet<>();
        if (o.cursoId() != null) {
            new TransactionTemplate(transacciones).executeWithoutResult(s -> matriculas.findByCursoId(o.cursoId()).stream()
                    .map(mt -> mt.getUsuario())
                    .filter(u -> u != null && u.getRol() == Rol.STUDENT && u.getGrado() != null)
                    .forEach(u -> ids.add(u.getGrado().getId())));
        }
        if (ids.isEmpty() && o.gradoCurso() != null) ids.add(o.gradoCurso());
        if (ids.isEmpty()) ids.add(null);
        return ids;
    }

    /** El estudiante de ese grado, con las competencias del currículo para el área del curso. */
    public PerfilAudiencia audienciaDe(Long gradoId, String curso) {
        if (gradoId == null) return PerfilAudiencia.GENERAL;
        PerfilAudiencia p = grados.findById(gradoId).map(Grado::getNombre).map(PerfilAudiencia::desdeNombreGrado)
                .orElse(PerfilAudiencia.GENERAL);
        return p.esConocido() ? p.conMarco(marcoCneb.instruccion(curso, p)) : p;
    }
}
