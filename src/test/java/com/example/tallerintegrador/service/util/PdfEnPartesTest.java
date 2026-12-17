package com.example.tallerintegrador.service.util;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class PdfEnPartesTest {

    /** Páginas casi incomprimibles (~270 KB cada una). */
    private static byte[] pdf(int paginas) throws Exception {
        Random azar = new Random(7);
        try (PDDocument doc = new PDDocument()) {
            for (int i = 0; i < paginas; i++) {
                BufferedImage ruido = new BufferedImage(300, 300, BufferedImage.TYPE_INT_RGB);
                for (int x = 0; x < 300; x++) for (int y = 0; y < 300; y++) ruido.setRGB(x, y, azar.nextInt());
                PDPage hoja = new PDPage();
                doc.addPage(hoja);
                try (PDPageContentStream lienzo = new PDPageContentStream(doc, hoja)) {
                    lienzo.drawImage(LosslessFactory.createFromImage(doc, ruido), 50, 50, 300, 300);
                }
            }
            ByteArrayOutputStream salida = new ByteArrayOutputStream();
            doc.save(salida);
            return salida.toByteArray();
        }
    }

    @Test
    void parteEnTramosSeguidosQueCaben() throws Exception {
        byte[] original = pdf(12);
        long maximo = original.length / 3;
        List<PdfEnPartes.Parte> partes = PdfEnPartes.partir(original, maximo);

        assertTrue(partes.size() >= 3, "debió partirse: " + partes.size());
        int siguiente = 1, total = 0;
        for (PdfEnPartes.Parte p : partes) {
            assertTrue(p.datos().length <= maximo, "una parte no cabe: " + p.datos().length);
            assertEquals(siguiente, p.desde(), "los tramos deben ir seguidos");
            try (PDDocument d = PDDocument.load(p.datos())) {
                assertEquals(p.hasta() - p.desde() + 1, d.getNumberOfPages());
                total += d.getNumberOfPages();
            }
            siguiente = p.hasta() + 1;
        }
        assertEquals(12, total);
    }

    @Test
    void unaPaginaQueNoCabeSeGuardaComoImagen() throws Exception {
        byte[] original = pdf(2);
        long maximo = original.length / 3; // ni una página cabe tal cual
        List<PdfEnPartes.Parte> partes = PdfEnPartes.partir(original, maximo);
        int total = 0;
        for (PdfEnPartes.Parte p : partes) {
            assertTrue(p.datos().length <= maximo);
            try (PDDocument d = PDDocument.load(p.datos())) { total += d.getNumberOfPages(); }
        }
        assertEquals(2, total);
    }

    @Test
    void nombreDeCadaParte() {
        var p = new PdfEnPartes.Parte(new byte[0], 21, 40);
        assertEquals("Ficha 4 (parte 2 de 3, págs. 21-40).pdf", PdfEnPartes.nombre("Ficha 4.pdf", p, 2, 3));
    }

    @Test
    void unWordPesadoSeRechazaYUnPdfNo() {
        assertNotNull(MaterialGrande.rechazo("libro.docx", 20L * 1024 * 1024, new byte[]{'P', 'K', 3, 4, 0}));
        assertNull(MaterialGrande.rechazo("libro.pdf", 20L * 1024 * 1024, new byte[]{'%', 'P', 'D', 'F', '-'}));
        assertNull(MaterialGrande.rechazo("nota.docx", 1024, new byte[]{'P', 'K', 3, 4, 0}));
    }
}
