package com.example.tallerintegrador.service.repaso;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.awt.*;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ImagenesDelMaterialTest {

    /** Una ilustración de colores, como un dibujo de verdad. */
    private static BufferedImage dibujo(int ancho, int alto) {
        BufferedImage bi = new BufferedImage(ancho, alto, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = bi.createGraphics();
        g.setColor(new Color(120, 170, 220));
        g.fillRect(0, 0, ancho, alto);
        g.setColor(new Color(60, 60, 60));
        g.fillOval(ancho / 4, alto / 4, ancho / 2, alto / 2);
        g.dispose();
        return bi;
    }

    /** Un PDF con una página por elemento; cada página dibuja esa imagen (o nada si es null). */
    private static byte[] pdf(List<BufferedImage> porPagina, boolean mismaImagen) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDImageXObject compartida = null;
            for (BufferedImage bi : porPagina) {
                PDPage p = new PDPage();
                doc.addPage(p);
                if (bi == null) continue;
                PDImageXObject img = mismaImagen && compartida != null ? compartida : LosslessFactory.createFromImage(doc, bi);
                if (compartida == null) compartida = img;
                try (PDPageContentStream s = new PDPageContentStream(doc, p)) {
                    s.drawImage(img, 50, 300, bi.getWidth() / 2f, bi.getHeight() / 2f);
                }
            }
            ByteArrayOutputStream salida = new ByteArrayOutputStream();
            doc.save(salida);
            return salida.toByteArray();
        }
    }

    @Test
    @DisplayName("Extrae la ilustración grande y descarta la pequeña")
    void grandeSiPequenaNo() throws Exception {
        var c = new ImagenesDelMaterial().extraer(pdf(java.util.Arrays.asList(dibujo(600, 400), dibujo(120, 90), null), false));
        assertThat(c).hasSize(1);
        assertThat(c.get(0).pagina()).isEqualTo(1);
        assertThat(c.get(0).jpeg()).isNotEmpty();
    }

    @Test
    @DisplayName("Una imagen repetida en tres páginas es decoración (logo o fondo)")
    void repetidaNo() throws Exception {
        var c = new ImagenesDelMaterial().extraer(pdf(List.of(dibujo(600, 400), dibujo(600, 400), dibujo(600, 400)), true));
        assertThat(c).isEmpty();
    }

    @Test
    @DisplayName("Una imagen casi toda blanca es un fondo de página, no una ilustración")
    void casiVacia() {
        BufferedImage blanca = new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = blanca.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 400, 300);
        g.setColor(Color.YELLOW);
        g.fillRect(0, 0, 400, 30);
        g.dispose();
        assertThat(ImagenesDelMaterial.casiVacia(blanca)).isTrue();
        assertThat(ImagenesDelMaterial.casiVacia(dibujo(400, 300))).isFalse();
    }

    @Test
    @DisplayName("Los trazos cercanos forman un grupo; el grupo mayor es la ilustración")
    void grupoMayor() {
        Rectangle2D g = ImagenesDelMaterial.grupoMayor(List.of(
                new Rectangle2D.Double(100, 100, 20, 20), new Rectangle2D.Double(125, 105, 30, 30), new Rectangle2D.Double(150, 130, 40, 40),
                new Rectangle2D.Double(500, 600, 10, 10)), 10);
        assertThat(g.getMinX()).isEqualTo(100);
        assertThat(g.getMaxX()).isEqualTo(190);
    }

    @Test
    @DisplayName("Encuentra la página de una cita aunque cambien tildes o signos")
    void paginaDeLaCita() {
        List<String> textos = List.of("Presentación del cuaderno", "El oso de anteojos vive en los bosques andinos y come frutos.", "Otra página");
        assertThat(ImagenesDelMaterial.paginasDe("el oso de anteojos vive en los bosques", textos)).containsExactly(2);
        assertThat(ImagenesDelMaterial.paginasDe("algo que no está", textos)).isEmpty();
    }
}
