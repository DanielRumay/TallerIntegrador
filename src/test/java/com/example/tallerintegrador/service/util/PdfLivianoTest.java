package com.example.tallerintegrador.service.util;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

class PdfLivianoTest {

    /** Dos páginas con texto y la misma foto grande sin pérdida (como las fichas escaneadas). */
    private static byte[] pdfConFoto() throws Exception {
        BufferedImage foto = new BufferedImage(3000, 2000, BufferedImage.TYPE_INT_RGB);
        Random azar = new Random(7);
        for (int y = 0; y < foto.getHeight(); y++) {
            for (int x = 0; x < foto.getWidth(); x++) {
                // Degradado con un poco de grano: así se parece a una foto y no se comprime solo.
                int r = (x * 255 / foto.getWidth() + azar.nextInt(12)) & 0xFF;
                int g = (y * 255 / foto.getHeight() + azar.nextInt(12)) & 0xFF;
                foto.setRGB(x, y, (r << 16) | (g << 8) | 128);
            }
        }
        try (PDDocument doc = new PDDocument()) {
            PDImageXObject imagen = LosslessFactory.createFromImage(doc, foto);
            for (int i = 1; i <= 2; i++) {
                PDPage pagina = new PDPage();
                doc.addPage(pagina);
                try (PDPageContentStream s = new PDPageContentStream(doc, pagina)) {
                    s.drawImage(imagen, 50, 300, 500, 333);
                    s.beginText();
                    s.setFont(PDType1Font.HELVETICA, 12);
                    s.newLineAtOffset(72, 200);
                    s.showText("Pagina " + i + " de la ficha");
                    s.endText();
                }
            }
            ByteArrayOutputStream salida = new ByteArrayOutputStream();
            doc.save(salida);
            return salida.toByteArray();
        }
    }

    @Test
    @DisplayName("Achica un PDF pesado por sus imágenes y conserva el texto y las páginas")
    void achicaYConservaElTexto() throws Exception {
        byte[] original = pdfConFoto();
        byte[] liviano = PdfLiviano.comprimir(original);

        assertThat(liviano.length).isLessThan(original.length / 3);
        try (PDDocument doc = PDDocument.load(liviano)) {
            assertThat(doc.getNumberOfPages()).isEqualTo(2);
            String texto = new PDFTextStripper().getText(doc);
            assertThat(texto).contains("Pagina 1 de la ficha").contains("Pagina 2 de la ficha");
        }
    }

    @Test
    @DisplayName("Un dibujo de fondo copiado en cada página queda una sola vez, sin perder texto")
    void uneDibujosRepetidos() throws Exception {
        byte[] original;
        try (PDDocument doc = new PDDocument()) {
            for (int i = 1; i <= 4; i++) {
                PDPage pagina = new PDPage();
                doc.addPage(pagina);
                // Cada página trae su propia copia del mismo fondo (como las fichas separadas del cuadernillo).
                try (PDPageContentStream fondo = new PDPageContentStream(doc, pagina)) {
                    for (int k = 0; k < 4000; k++) {
                        fondo.moveTo(k % 600, (k * 7) % 780);
                        fondo.lineTo((k * 13) % 600, (k * 3) % 780);
                    }
                    fondo.stroke();
                }
                try (PDPageContentStream s = new PDPageContentStream(doc, pagina, PDPageContentStream.AppendMode.APPEND, true)) {
                    s.beginText();
                    s.setFont(PDType1Font.HELVETICA, 12);
                    s.newLineAtOffset(72, 40);
                    s.showText("Pagina " + i + " de la ficha");
                    s.endText();
                }
            }
            ByteArrayOutputStream salida = new ByteArrayOutputStream();
            doc.save(salida);
            original = salida.toByteArray();
        }

        byte[] liviano = PdfLiviano.comprimir(original);

        assertThat(liviano.length).isLessThan(original.length / 2);
        try (PDDocument doc = PDDocument.load(liviano)) {
            assertThat(doc.getNumberOfPages()).isEqualTo(4);
            String texto = new PDFTextStripper().getText(doc);
            for (int i = 1; i <= 4; i++) assertThat(texto).contains("Pagina " + i + " de la ficha");
        }
    }

    @Test
    @DisplayName("Lo que no es PDF o no mejora se devuelve tal cual")
    void sinCambios() {
        byte[] texto = "hola".getBytes();
        assertThat(PdfLiviano.comprimir(texto)).isSameAs(texto);
        assertThat(PdfLiviano.comprimir((byte[]) null)).isNull();
    }
}
