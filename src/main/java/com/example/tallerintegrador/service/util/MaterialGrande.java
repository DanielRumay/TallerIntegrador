package com.example.tallerintegrador.service.util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Prepara archivos de más de 15 MB: comprime o parte los PDF (límite de 16 MB de MongoDB). */
public final class MaterialGrande {

    private MaterialGrande() {}

    public static final long MAX_BYTES = 15L * 1024 * 1024;
    static final long MAX_BYTES_COMPRIMIR_ENTERO = 3 * MAX_BYTES;

    public record Pieza(String nombre, byte[] datos, int paginas) {}

    /** Motivo de rechazo, o null si se puede guardar. */
    public static String rechazo(String nombre, long tamano, byte[] cabeza) {
        if (tamano <= MAX_BYTES || PdfLiviano.esPdf(cabeza)) return null;
        return "«" + nombre + "» pesa " + Math.round(tamano / 1048576.0)
                + " MB y un Word o texto admite hasta 15 MB. Guárdalo como PDF y súbelo: los PDF grandes se parten solos.";
    }

    public static List<Pieza> preparar(String nombre, byte[] datos) throws IOException {
        if (datos.length <= MAX_BYTES) return List.of(new Pieza(nombre, datos, -1));
        String motivo = rechazo(nombre, datos.length, datos);
        if (motivo != null) throw new IllegalArgumentException(motivo);
        if (datos.length <= MAX_BYTES_COMPRIMIR_ENTERO) {
            byte[] liviano = PdfLiviano.comprimir(datos);
            if (liviano.length <= MAX_BYTES) return List.of(new Pieza(nombre, liviano, -1));
        }
        Path temporal = Files.createTempFile("material-", ".pdf");
        try {
            Files.write(temporal, datos);
            List<PdfEnPartes.Parte> partes = PdfEnPartes.partir(temporal, MAX_BYTES);
            List<Pieza> salida = new ArrayList<>();
            for (int i = 0; i < partes.size(); i++) {
                PdfEnPartes.Parte p = partes.get(i);
                String n = partes.size() == 1 ? nombre : PdfEnPartes.nombre(nombre, p, i + 1, partes.size());
                salida.add(new Pieza(n, p.datos(), p.hasta() - p.desde() + 1));
            }
            return salida;
        } finally {
            Files.deleteIfExists(temporal);
        }
    }
}
