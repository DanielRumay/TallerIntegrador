package com.example.tallerintegrador.service.repaso;

import com.example.tallerintegrador.entidades.postgres.Material;
import com.example.tallerintegrador.entidades.postgres.Semana;
import com.example.tallerintegrador.repository.MaterialRepository;
import com.example.tallerintegrador.repository.SemanaRepository;
import com.example.tallerintegrador.service.rag.IngestaAsincronaService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * En qué va la preparación de una semana: mapa, banco, clase y hojas, en ese orden.
 *
 * EL PROBLEMA. Todo eso se hace en segundo plano y en una sola fila (TrabajoDeFondo). Un material
 * con OCR puede tardar 20 minutos y, si hay otros delante, más. La pantalla solo decía «tarda unos
 * minutos», así que parecía que no pasaba nada. Esto lee la fila y dice qué etapa se está haciendo,
 * cuáles esperan y cuántos trabajos de otras semanas van antes.
 *
 * La primera fase, «guardar», es la subida misma (lectura del archivo, OCR e índice): todavía no
 * está en la fila, la lleva IngestaAsincronaService.
 */
@Service
@RequiredArgsConstructor
public class EstadoPreparacion {

    public static final String EN_CURSO = "en_curso";
    public static final String EN_COLA = "en_cola";
    public static final String HECHO = "hecho";

    private final TrabajoDeFondo fondo;
    private final MaterialRepository materiales;
    private final SemanaRepository semanas;
    private final IngestaAsincronaService ingesta;
    private final EstimadorTiempos estimador;

    /** Lo que hace falta para estimar el tiempo restante; separado para probarlo sin servidor. */
    record Tiempos(java.util.function.ToDoubleFunction<String> estimar, double segundosEnCurso,
                   double guardadoRestante, double trasGuardar) {}

    public Map<String, Object> deSemana(Long semanaId) {
        boolean sube = ingesta.subiendo(semanaId);
        // Lo que vendrá cuando termine de guardarse: mapa (según páginas), banco, clase y hojas.
        double tras = sube ? estimador.estimarMapa(ingesta.paginasSubiendo(semanaId)) + estimador.estimarTipo("banco")
                + estimador.estimarTipo("clase") + estimador.estimarTipo("hojas") : 0;
        Tiempos t = new Tiempos(estimador::estimar, fondo.segundosEnCurso(), ingesta.segundosRestantes(semanaId), tras);
        return calcular(semanaId, materialesDe(semanaId), fondo.cola(), fondo.actual(), sube, t);
    }

    /**
     * Las semanas del curso que tienen algo en preparación, para marcarlas en la lista de semanas.
     * Con la fila vacía y sin subidas no consulta la base: es el caso de casi todas las llamadas.
     */
    public List<Long> semanasEnPreparacion(Long cursoId) {
        List<String> cola = fondo.cola();
        if (cola.isEmpty() && !ingesta.haySubidas()) return List.of();
        String actual = fondo.actual();
        List<Long> salida = new ArrayList<>();
        for (Semana s : semanas.findByCursoId(cursoId)) {
            boolean sube = ingesta.subiendo(s.getId());
            if (Boolean.TRUE.equals(calcular(s.getId(), materialesDe(s.getId()), cola, actual, sube).get("activo"))) salida.add(s.getId());
        }
        return salida;
    }

    private Set<String> materialesDe(Long semanaId) {
        return materiales.findBySemanaId(semanaId).stream()
                .map(Material::getId).map(String::valueOf).collect(Collectors.toSet());
    }

    static Map<String, Object> calcular(Long semanaId, Set<String> mats, List<String> cola, String actual) {
        return calcular(semanaId, mats, cola, actual, false, null);
    }

    static Map<String, Object> calcular(Long semanaId, Set<String> mats, List<String> cola, String actual, boolean subiendo) {
        return calcular(semanaId, mats, cola, actual, subiendo, null);
    }

    /** Separado para probarlo sin la fila real. */
    static Map<String, Object> calcular(Long semanaId, Set<String> mats, List<String> cola, String actual,
                                        boolean subiendo, Tiempos tiempos) {
        Map<String, Predicate<String>> etapas = new LinkedHashMap<>();
        etapas.put("mapa", k -> k.startsWith("mapa:") && mats.contains(k.substring(5)));
        etapas.put("banco", k -> k.startsWith("banco:" + semanaId + ":"));
        etapas.put("clase", k -> k.startsWith("clase:" + semanaId + ":"));
        etapas.put("hojas", k -> (k.startsWith("hojas:") && mats.contains(k.split(":")[1]))
                || (k.startsWith("hojas-rehacer:") && mats.contains(k.substring(14))));

        List<Map<String, Object>> salida = new ArrayList<>();
        boolean activo = subiendo;
        salida.add(Map.of("etapa", "guardar", "estado", subiendo ? EN_CURSO : HECHO));
        for (Map.Entry<String, Predicate<String>> e : etapas.entrySet()) {
            // Mientras se guarda el archivo, lo demás aún no entró a la fila: espera, no está hecho.
            String estado = actual != null && e.getValue().test(actual) ? EN_CURSO
                    : cola.stream().anyMatch(e.getValue()) || subiendo ? EN_COLA : HECHO;
            if (!HECHO.equals(estado)) activo = true;
            salida.add(Map.of("etapa", e.getKey(), "estado", estado));
        }
        Predicate<String> deLaSemana = etapas.values().stream().reduce(k -> false, Predicate::or);
        int delante = 0;
        for (String k : cola) {
            if (deLaSemana.test(k)) break;
            delante++;
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("activo", activo);
        r.put("etapas", salida);
        r.put("delante", activo ? delante : 0);
        if (activo && tiempos != null) r.put("segundosRestantes", Math.round(restante(cola, actual, deLaSemana, subiendo, tiempos)));
        return r;
    }

    /**
     * La fila va en orden: lo de la semana termina cuando termina su último trabajo, y antes se
     * hace todo lo que va delante. Si aún se está guardando un material, sus fases entran a la
     * fila al final, cuando terminen de guardarse y de hacerse lo que ya esperaba.
     */
    static double restante(List<String> cola, String actual, Predicate<String> deLaSemana, boolean subiendo, Tiempos t) {
        int ultimo = -1;
        for (int i = 0; i < cola.size(); i++) if (deLaSemana.test(cola.get(i))) ultimo = i;
        int hasta = subiendo ? cola.size() - 1 : ultimo;
        double fila = 0;
        for (int i = 0; i <= hasta; i++) {
            String k = cola.get(i);
            double e = t.estimar().applyAsDouble(k);
            // Al trabajo en curso se le descuenta lo que ya lleva, sin bajar de 20 s.
            if (k.equals(actual)) e = Math.max(20, e - t.segundosEnCurso());
            fila += e;
        }
        return subiendo ? Math.max(t.guardadoRestante(), fila) + t.trasGuardar() : fila;
    }
}
