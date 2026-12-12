package com.example.tallerintegrador.service.repaso;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Cuánto suele tardar cada fase, para decirle al docente «faltan unos 10 minutos».
 *
 * Cada vez que una fase termina se mide y el promedio se ajusta (promedio móvil: pesa más lo
 * reciente). Guardar el material y el mapa dependen de las páginas, porque los dos leen el PDF
 * entero (con OCR si es escaneado); el banco, la clase y las hojas se miden por trabajo (uno por
 * grado). Vive en memoria: al reiniciar el servidor vuelve a los valores iniciales, tomados de
 * una ficha de 26 páginas con OCR medida en el servidor (unos 5 minutos solo de lectura).
 */
@Component
public class EstimadorTiempos {

    static final double PESO_NUEVO = 0.3;
    static final int PAGINAS_POR_DEFECTO = 20;

    /** Segundos por página (guardar, mapa) o por trabajo (el resto). */
    private static final Map<String, Double> INICIAL = Map.of(
            "guardar", 10.0, "mapa", 14.0, "banco", 180.0, "clase", 150.0, "hojas", 120.0, "otro", 60.0);

    private final Map<String, Double> promedio = new ConcurrentHashMap<>(INICIAL);
    private final Map<String, Integer> paginasPorMaterial = new ConcurrentHashMap<>();

    static String tipo(String clave) {
        if (clave == null) return "otro";
        String t = clave.contains(":") ? clave.substring(0, clave.indexOf(':')) : clave;
        if (t.equals("hojas-rehacer")) return "hojas";
        return INICIAL.containsKey(t) ? t : "otro";
    }

    public void recordarPaginas(Long materialId, int paginas) {
        if (materialId != null && paginas > 0) paginasPorMaterial.put(String.valueOf(materialId), paginas);
    }

    private int paginasDe(String clave) {
        String[] p = clave.split(":");
        return p.length > 1 ? paginasPorMaterial.getOrDefault(p[1], PAGINAS_POR_DEFECTO) : PAGINAS_POR_DEFECTO;
    }

    /** Segundos que suele tardar el trabajo de la fila con esta clave. */
    public double estimar(String clave) {
        String t = tipo(clave);
        double base = promedio.get(t);
        return t.equals("mapa") ? base * paginasDe(clave) : base;
    }

    public double estimarGuardado(int paginas) {
        return promedio.get("guardar") * Math.max(1, paginas);
    }

    /** El mapa de un material que aún se está guardando. */
    public double estimarMapa(int paginas) {
        return promedio.get("mapa") * Math.max(1, paginas);
    }

    public double estimarTipo(String tipo) {
        return promedio.getOrDefault(tipo, promedio.get("otro"));
    }

    public void registrar(String clave, double segundos) {
        String t = tipo(clave);
        ajustar(t, t.equals("mapa") ? segundos / paginasDe(clave) : segundos);
    }

    public void registrarGuardado(int paginas, double segundos) {
        ajustar("guardar", segundos / Math.max(1, paginas));
    }

    private void ajustar(String tipo, double valor) {
        if (valor <= 0 || Double.isNaN(valor)) return;
        promedio.merge(tipo, valor, (viejo, nuevo) -> viejo * (1 - PESO_NUEVO) + nuevo * PESO_NUEVO);
    }
}
