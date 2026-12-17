package com.example.tallerintegrador.service.util;

import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Parte un PDF pesado en tramos de páginas seguidas que no pasen del tope. */
public final class PdfEnPartes {

    private PdfEnPartes() {}

    public record Parte(byte[] datos, int desde, int hasta) {}

    public static List<Parte> partir(Path pdf, long maximo) throws IOException {
        try (PDDocument fuente = PDDocument.load(pdf.toFile(), MemoryUsageSetting.setupTempFileOnly())) {
            return partir(fuente, Files.size(pdf), maximo);
        }
    }

    public static List<Parte> partir(byte[] pdf, long maximo) throws IOException {
        try (PDDocument fuente = PDDocument.load(pdf)) {
            return partir(fuente, pdf.length, maximo);
        }
    }

    static List<Parte> partir(PDDocument fuente, long tamano, long maximo) throws IOException {
        int total = fuente.getNumberOfPages();
        if (total == 0) throw new IllegalArgumentException("El PDF no tiene páginas.");
        long objetivo = Math.max(1, maximo / 2);
        int trozos = (int) Math.min(total, Math.max(1, (tamano + objetivo - 1) / objetivo));
        int porTrozo = (total + trozos - 1) / trozos;
        List<Parte> salida = new ArrayList<>();
        for (int desde = 1; desde <= total; desde += porTrozo) {
            salida.addAll(tramo(fuente, desde, Math.min(total, desde + porTrozo - 1), maximo));
        }
        return juntar(salida, maximo);
    }

    /** Une partes vecinas mientras quepan. */
    static List<Parte> juntar(List<Parte> partes, long maximo) throws IOException {
        List<Parte> salida = new ArrayList<>();
        Parte actual = null;
        for (Parte p : partes) {
            if (actual != null && actual.datos().length + p.datos().length <= maximo) {
                byte[] unido = unir(actual.datos(), p.datos());
                if (unido.length <= maximo) {
                    actual = new Parte(unido, actual.desde(), p.hasta());
                    continue;
                }
            }
            if (actual != null) salida.add(actual);
            actual = p;
        }
        if (actual != null) salida.add(actual);
        return salida;
    }

    private static byte[] unir(byte[] a, byte[] b) throws IOException {
        org.apache.pdfbox.multipdf.PDFMergerUtility union = new org.apache.pdfbox.multipdf.PDFMergerUtility();
        union.addSource(new java.io.ByteArrayInputStream(a));
        union.addSource(new java.io.ByteArrayInputStream(b));
        ByteArrayOutputStream salida = new ByteArrayOutputStream();
        union.setDestinationStream(salida);
        union.mergeDocuments(MemoryUsageSetting.setupMainMemoryOnly());
        return salida.toByteArray();
    }

    private static List<Parte> tramo(PDDocument fuente, int desde, int hasta, long maximo) throws IOException {
        byte[] datos = cortar(fuente, desde, hasta);
        if (datos.length > maximo) datos = PdfLiviano.comprimir(datos);
        if (datos.length <= maximo) return List.of(new Parte(datos, desde, hasta));
        if (desde == hasta) {
            // Página sola demasiado pesada: se guarda como imagen.
            byte[] imagen = comoImagen(fuente, desde);
            if (imagen.length <= maximo) return List.of(new Parte(imagen, desde, hasta));
            throw new IllegalArgumentException("La página " + desde + " pesa " + Math.round(datos.length / 1048576.0)
                    + " MB aun comprimida, y un material admite hasta " + Math.round(maximo / 1048576.0) + " MB.");
        }
        int medio = (desde + hasta) / 2;
        List<Parte> partes = new ArrayList<>(tramo(fuente, desde, medio, maximo));
        partes.addAll(tramo(fuente, medio + 1, hasta, maximo));
        return partes;
    }

    static byte[] comoImagen(PDDocument fuente, int pagina) throws IOException {
        PDPage original = fuente.getPage(pagina - 1);
        java.awt.image.BufferedImage dibujo = new org.apache.pdfbox.rendering.PDFRenderer(fuente)
                .renderImageWithDPI(pagina - 1, 150, org.apache.pdfbox.rendering.ImageType.RGB);
        try (PDDocument nuevo = new PDDocument()) {
            PDRectangle caja = original.getCropBox();
            PDPage hoja = new PDPage(caja);
            hoja.setRotation(original.getRotation());
            nuevo.addPage(hoja);
            var imagen = org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory.createFromImage(nuevo, dibujo, 0.75f);
            try (PDPageContentStream lienzo = new PDPageContentStream(nuevo, hoja)) {
                lienzo.drawImage(imagen, 0, 0, caja.getWidth(), caja.getHeight());
            }
            ByteArrayOutputStream salida = new ByteArrayOutputStream();
            nuevo.save(salida);
            return salida.toByteArray();
        }
    }

    private static byte[] cortar(PDDocument fuente, int desde, int hasta) throws IOException {
        try (PDDocument nuevo = new PDDocument()) {
            for (int p = desde; p <= hasta; p++) nuevo.importPage(fuente.getPage(p - 1));
            ByteArrayOutputStream salida = new ByteArrayOutputStream();
            nuevo.save(salida);
            return salida.toByteArray();
        }
    }

    /** Ej.: «Ficha 4 (parte 2 de 3, págs. 21-40).pdf». */
    public static String nombre(String original, Parte p, int numero, int de) {
        String base = original == null || original.isBlank() ? "documento" : original.replaceAll("(?i)\\.pdf$", "");
        String paginas = p.desde() == p.hasta() ? "pág. " + p.desde() : "págs. " + p.desde() + "-" + p.hasta();
        return base + " (parte " + numero + " de " + de + ", " + paginas + ").pdf";
    }
}
