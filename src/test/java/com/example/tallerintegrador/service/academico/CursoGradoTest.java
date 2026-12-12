package com.example.tallerintegrador.service.academico;

import com.example.tallerintegrador.DTO.CursoRequestDTO;
import com.example.tallerintegrador.entidades.postgres.Curso;
import com.example.tallerintegrador.entidades.postgres.Grado;
import com.example.tallerintegrador.repository.CursoRepository;
import com.example.tallerintegrador.repository.GradoRepository;
import com.example.tallerintegrador.service.util.IdHasher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** El grado del curso se puede cambiar al editarlo: antes quedaba siempre en 1.° de secundaria. */
@ExtendWith(MockitoExtension.class)
class CursoGradoTest {

    @Mock CursoRepository cursos;
    @Mock GradoRepository grados;
    @Mock IdHasher idHasher;
    @InjectMocks CursoService servicio;

    private static Grado grado(long id, String nombre) {
        Grado g = new Grado();
        g.setId(id);
        g.setNombre(nombre);
        return g;
    }

    private static CursoRequestDTO pedido(Long gradoId) {
        return new CursoRequestDTO("Comunicación", null, 1L, gradoId, 1L, null, null, null);
    }

    @Test
    void editarCambiaElGrado() {
        Curso c = new Curso();
        c.setId(10L);
        c.setGrado(grado(1, "1er Año de Secundaria"));
        when(cursos.findById(10L)).thenReturn(Optional.of(c));
        when(grados.findById(4L)).thenReturn(Optional.of(grado(4, "4to Año de Secundaria")));
        when(cursos.save(any())).thenAnswer(i -> i.getArgument(0));

        servicio.actualizarCurso(10L, pedido(4L));

        assertEquals(4L, c.getGrado().getId());
    }

    @Test
    void sinGradoEnElPedidoNoLoToca() {
        Curso c = new Curso();
        c.setId(10L);
        c.setGrado(grado(4, "4to Año de Secundaria"));
        when(cursos.findById(10L)).thenReturn(Optional.of(c));
        when(cursos.save(any())).thenAnswer(i -> i.getArgument(0));

        servicio.actualizarCurso(10L, pedido(null));

        assertEquals(4L, c.getGrado().getId());
        verify(grados, never()).findById(any());
    }
}
