package com.example.tallerintegrador.service.academico;

import com.example.tallerintegrador.entidades.postgres.Grado;
import com.example.tallerintegrador.entidades.postgres.Seccion;
import com.example.tallerintegrador.repository.GradoRepository;
import com.example.tallerintegrador.repository.SeccionRepository;
import com.example.tallerintegrador.service.ia.PerfilAudiencia;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Grados de 1.° a 6.° de primaria y de 1.° a 5.° de secundaria, y secciones de la A a la Z.
 * Se completan al arrancar sin tocar los registros que ya existen, porque hay cursos y alumnos
 * que apuntan a ellos. El nombre del grado es lo que decide la adaptación por edad.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CatalogoAcademicoService implements ApplicationRunner {

    static final int GRADOS_PRIMARIA = 6;
    static final int GRADOS_SECUNDARIA = 5;

    private final GradoRepository grados;
    private final SeccionRepository secciones;

    public record OpcionGrado(Long id, String nombre, String etapa, int numero) {}
    public record OpcionSeccion(Long id, String nombre) {}

    @Override
    public void run(ApplicationArguments args) {
        try {
            completar();
        } catch (RuntimeException e) {
            log.warn("[CATALOGO] No se pudo completar grados y secciones: {}", e.getMessage());
        }
    }

    private void completar() {
        Set<String> existentes = grados.findAll().stream().map(g -> clave(g.getNombre())).filter(Objects::nonNull).collect(Collectors.toSet());
        // Secundaria primero: en una base vacía, el curso con grado fijo 1 sigue siendo de 1.° de secundaria.
        for (int n = 1; n <= GRADOS_SECUNDARIA; n++) crearSiFalta(existentes, "SECUNDARIA", n);
        for (int n = 1; n <= GRADOS_PRIMARIA; n++) crearSiFalta(existentes, "PRIMARIA", n);

        Set<String> letras = secciones.findAll().stream().map(Seccion::getNombre).filter(Objects::nonNull)
                .map(s -> s.trim().toUpperCase(Locale.ROOT)).collect(Collectors.toSet());
        for (char letra = 'A'; letra <= 'Z'; letra++) {
            if (letras.contains(String.valueOf(letra))) continue;
            Seccion s = new Seccion();
            s.setNombre(String.valueOf(letra));
            secciones.save(s);
        }
    }

    private void crearSiFalta(Set<String> existentes, String etapa, int numero) {
        if (existentes.contains(etapa + numero)) return;
        Grado g = new Grado();
        g.setNombre(numero + ".° de " + ("PRIMARIA".equals(etapa) ? "Primaria" : "Secundaria"));
        grados.save(g);
    }

    /** "PRIMARIA3" o "SECUNDARIA2"; null si el nombre no identifica un grado válido. */
    private static String clave(String nombre) {
        if (nombre == null) return null;
        String n = nombre.toLowerCase(Locale.ROOT);
        boolean primaria = n.contains("prim");
        if (!primaria && !n.contains("sec")) return null;
        Integer numero = PerfilAudiencia.desdeNombreGrado(nombre).grado();
        return numero == null ? null : (primaria ? "PRIMARIA" : "SECUNDARIA") + numero;
    }

    /** Etiqueta uniforme aunque en la base convivan "1er Año de Secundaria" y "1.° de Secundaria". */
    public static String etiqueta(String nombre) {
        String clave = clave(nombre);
        if (clave == null) return nombre;
        boolean primaria = clave.startsWith("PRIMARIA");
        return clave.replaceAll("\\D", "") + ".° de " + (primaria ? "Primaria" : "Secundaria");
    }

    public Map<String, Object> listar() {
        Map<String, OpcionGrado> unicos = new TreeMap<>();
        grados.findAll().stream().sorted(Comparator.comparing(Grado::getId)).forEach(g -> {
            String clave = clave(g.getNombre());
            if (clave == null) return;
            boolean primaria = clave.startsWith("PRIMARIA");
            int numero = Integer.parseInt(clave.replaceAll("\\D", ""));
            unicos.putIfAbsent(clave, new OpcionGrado(g.getId(), etiqueta(g.getNombre()), primaria ? "PRIMARIA" : "SECUNDARIA", numero));
        });
        List<OpcionGrado> listaGrados = new ArrayList<>(unicos.values());
        listaGrados.sort(Comparator.comparing(OpcionGrado::etapa).thenComparing(OpcionGrado::numero));

        Map<String, OpcionSeccion> letras = new TreeMap<>();
        secciones.findAll().stream().sorted(Comparator.comparing(Seccion::getId)).forEach(s -> {
            String letra = s.getNombre() == null ? "" : s.getNombre().trim().toUpperCase(Locale.ROOT);
            if (letra.matches("[A-Z]")) letras.putIfAbsent(letra, new OpcionSeccion(s.getId(), letra));
        });
        Map<String, Object> salida = new LinkedHashMap<>();
        salida.put("grados", listaGrados);
        salida.put("secciones", new ArrayList<>(letras.values()));
        return salida;
    }

    public Grado grado(Long id) {
        Grado g = id == null ? null : grados.findById(id).orElse(null);
        if (g == null || clave(g.getNombre()) == null) throw new IllegalArgumentException("Elige un grado válido.");
        return g;
    }

    /** La sección es opcional: null deja al alumno sin sección. */
    public Seccion seccion(Long id) {
        if (id == null) return null;
        Seccion s = secciones.findById(id).orElse(null);
        if (s == null || s.getNombre() == null || !s.getNombre().trim().toUpperCase(Locale.ROOT).matches("[A-Z]")) {
            throw new IllegalArgumentException("Elige una sección válida, de la A a la Z.");
        }
        return s;
    }
}
