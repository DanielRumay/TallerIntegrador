package com.example.tallerintegrador.service.repaso;

import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.*;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.text.Normalizer;
import java.util.*;
import java.util.List;

/**
 * Las ilustraciones que ya trae el material del docente, para usarlas en la clase de Aria en vez de
 * generar otras. Salen más baratas (describir una imagen cuesta mucho menos que dibujarla) y son
 * fieles al material: el alumno ve el mismo dibujo que en su cuaderno.
 *
 * Hay dos clases de ilustración en un PDF:
 * - Imágenes incrustadas (fotos, dibujos escaneados): se extraen tal cual. Se descartan las
 *   pequeñas y las que se repiten en varias páginas, que son logos, bordes y fondos.
 * - Dibujos vectoriales (líneas y formas, como los diseña un libro maquetado): no hay archivo que
 *   extraer. Se dibuja la página y se recorta la zona donde se juntan los trazos.
 *
 * No usa IA. La elección de cuál sirve para cada paso la hace después el validador de imágenes.
 */
@Slf4j
@Component
public class ImagenesDelMaterial {

    /** Una ilustración candidata: su página (desde 1) y la imagen en JPEG. */
    public record Candidata(int pagina, byte[] jpeg, int ancho, int alto, boolean vectorial) {}

    static final int ANCHO_MINIMO = 300, ALTO_MINIMO = 200;
    static final int REPETIDA_EN_PAGINAS = 3;
    /** Trazos a partir de los cuales una página tiene una ilustración vectorial. */
    static final int TRAZOS_MINIMOS = 150;
    /** La zona de dibujo debe ocupar al menos esta fracción de la página. */
    static final double AREA_MINIMA = 0.12;
    static final int LADO_MAXIMO = 768;
    static final int MAX_POR_PAGINA = 3;

    public List<Candidata> extraer(byte[] pdf) {
        List<Candidata> salida = new ArrayList<>();
        if (pdf == null) return salida;
        try (PDDocument doc = PDDocument.load(new java.io.ByteArrayInputStream(pdf), MemoryUsageSetting.setupTempFileOnly())) {
            // Las imágenes que aparecen en muchas páginas son decoración.
            Map<Identidad, Integer> usos = new HashMap<>();
            for (PDPage p : doc.getPages()) {
                for (PDImageXObject img : imagenesDe(p.getResources())) usos.merge(new Identidad(img), 1, Integer::sum);
            }
            PDFRenderer renderer = new PDFRenderer(doc);
            int n = 0;
            for (PDPage p : doc.getPages()) {
                n++;
                int dePagina = 0;
                for (PDImageXObject img : imagenesDe(p.getResources())) {
                    if (dePagina >= MAX_POR_PAGINA) break;
                    if (img.getWidth() < ANCHO_MINIMO || img.getHeight() < ALTO_MINIMO) continue;
                    if (usos.getOrDefault(new Identidad(img), 0) >= REPETIDA_EN_PAGINAS) continue;
                    try {
                        BufferedImage bi = img.getImage();
                        if (casiVacia(bi)) continue; // fondos de página: casi todo blanco
                        salida.add(new Candidata(n, aJpeg(bi), bi.getWidth(), bi.getHeight(), false));
                        dePagina++;
                    } catch (IOException | RuntimeException e) {
                        log.debug("[IMAGENES] Imagen ilegible en la página {}: {}", n, e.getMessage());
                    }
                }
                if (dePagina == 0) {
                    Candidata vectorial = dibujoVectorial(renderer, p, n);
                    if (vectorial != null) salida.add(vectorial);
                }
            }
        } catch (IOException | RuntimeException e) {
            log.warn("[IMAGENES] No se pudieron leer las ilustraciones del material: {}", e.getMessage());
        }
        log.info("[IMAGENES] {} ilustraciones candidatas en el material ({} vectoriales)",
                salida.size(), salida.stream().filter(Candidata::vectorial).count());
        return salida;
    }

    /** Texto de cada página, para saber en cuál está la cita de cada concepto del mapa. */
    public List<String> textoDePaginas(byte[] pdf) {
        List<String> textos = new ArrayList<>();
        if (pdf == null) return textos;
        try (PDDocument doc = PDDocument.load(new java.io.ByteArrayInputStream(pdf), MemoryUsageSetting.setupTempFileOnly())) {
            PDFTextStripper lector = new PDFTextStripper();
            for (int p = 1; p <= doc.getNumberOfPages(); p++) {
                lector.setStartPage(p);
                lector.setEndPage(p);
                textos.add(lector.getText(doc));
            }
        } catch (IOException | RuntimeException e) {
            log.debug("[IMAGENES] Sin texto de páginas: {}", e.getMessage());
        }
        return textos;
    }

    /** Páginas (desde 1) donde aparece la cita; si no se encuentra, lista vacía. */
    public static List<Integer> paginasDe(String cita, List<String> textos) {
        List<Integer> paginas = new ArrayList<>();
        String c = normalizar(cita);
        if (c.isBlank()) return paginas;
        String[] palabras = c.split(" ");
        // Seis palabras seguidas bastan, como en MapaConceptualService.citaEnMaterial.
        String trozo = String.join(" ", Arrays.copyOfRange(palabras, 0, Math.min(6, palabras.length)));
        for (int i = 0; i < textos.size(); i++) {
            if (normalizar(textos.get(i)).contains(trozo)) paginas.add(i + 1);
        }
        return paginas;
    }

    // ── Detalles ────────────────────────────────────────────────────────────────────

    private static List<PDImageXObject> imagenesDe(PDResources recursos) {
        List<PDImageXObject> salida = new ArrayList<>();
        imagenesDe(recursos, salida, 0);
        return salida;
    }

    /**
     * Las imágenes de la página y las que están dentro de sus grupos de objetos (Form XObject): los
     * libros maquetados suelen guardar ahí las ilustraciones, y en el primer nivel no aparecen.
     */
    private static void imagenesDe(PDResources recursos, List<PDImageXObject> salida, int nivel) {
        if (recursos == null || nivel > 4) return;
        for (COSName nombre : recursos.getXObjectNames()) {
            try {
                PDXObject x = recursos.getXObject(nombre);
                if (x instanceof PDImageXObject img) salida.add(img);
                else if (x instanceof org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject forma) imagenesDe(forma.getResources(), salida, nivel + 1);
            } catch (IOException | RuntimeException ignorada) {
                // un recurso roto no impide leer los demás
            }
        }
    }

    /** Identidad de una imagen del PDF: el mismo objeto reutilizado en varias páginas. */
    private record Identidad(Object objeto) {
        Identidad(PDImageXObject img) { this((Object) img.getCOSObject()); }
    }

    /**
     * Si la página tiene un dibujo vectorial grande, la zona de ese dibujo como imagen.
     *
     * Cada trazo se mide por separado. Los que contienen texto son cajas o fondos de párrafos y se
     * descartan; los demás se agrupan cuando se tocan o están muy cerca, y el grupo más grande es
     * la ilustración.
     */
    private Candidata dibujoVectorial(PDFRenderer renderer, PDPage pagina, int numero) {
        try {
            Trazos t = new Trazos(pagina);
            t.processPage(pagina);
            Rectangle2D caja = pagina.getCropBox().toGeneralPath().getBounds2D();
            List<Point2D> letras = letrasDe(pagina, caja);
            List<Rectangle2D> dibujo = t.cajas.stream()
                    .filter(r -> r.getWidth() > 1.5 || r.getHeight() > 1.5)
                    .filter(r -> letras.stream().noneMatch(r::contains))
                    .toList();
            if (dibujo.size() < TRAZOS_MINIMOS) return null;
            Rectangle2D zona = grupoMayor(dibujo, 10);
            if (zona == null) return null;
            double area = (zona.getWidth() * zona.getHeight()) / (caja.getWidth() * caja.getHeight());
            if (area < AREA_MINIMA || area > 0.85) return null;
            float escala = 1.5f; // 108 ppp: suficiente para la pantalla
            BufferedImage completa = renderer.renderImage(numero - 1, escala);
            int x = (int) Math.max(0, (zona.getMinX() - caja.getMinX()) * escala);
            int y = (int) Math.max(0, (caja.getMaxY() - zona.getMaxY()) * escala);
            int ancho = (int) Math.min(completa.getWidth() - x, zona.getWidth() * escala);
            int alto = (int) Math.min(completa.getHeight() - y, zona.getHeight() * escala);
            if (ancho < ANCHO_MINIMO / 2 || alto < ALTO_MINIMO / 2) return null;
            BufferedImage recorte = completa.getSubimage(x, y, ancho, alto);
            return new Candidata(numero, aJpeg(recorte), ancho, alto, true);
        } catch (IOException | RuntimeException e) {
            log.debug("[IMAGENES] Sin dibujo vectorial en la página {}: {}", numero, e.getMessage());
            return null;
        }
    }

    /** Centro de cada letra de la página, en las mismas coordenadas que los trazos. */
    private static List<Point2D> letrasDe(PDPage pagina, Rectangle2D caja) throws IOException {
        List<Point2D> puntos = new ArrayList<>();
        PDFTextStripper lector = new PDFTextStripper() {
            @Override
            protected void writeString(String texto, List<org.apache.pdfbox.text.TextPosition> posiciones) {
                for (var tp : posiciones) {
                    if (tp.getUnicode() == null || tp.getUnicode().isBlank()) continue;
                    double x = tp.getXDirAdj() + tp.getWidthDirAdj() / 2 + caja.getMinX();
                    double y = caja.getMaxY() - (tp.getYDirAdj() - tp.getHeightDir() / 2);
                    puntos.add(new Point2D.Double(x, y));
                }
            }
        };
        try (PDDocument solo = new PDDocument()) {
            solo.importPage(pagina);
            lector.getText(solo);
        }
        return puntos;
    }

    /** Une los rectángulos que se tocan (con un margen) y devuelve el grupo de mayor área. */
    static Rectangle2D grupoMayor(List<Rectangle2D> cajas, double margen) {
        List<Rectangle2D> grupos = new ArrayList<>();
        for (Rectangle2D r : cajas) grupos.add((Rectangle2D) r.clone());
        boolean unidos = true;
        while (unidos && grupos.size() > 1) {
            unidos = false;
            outer:
            for (int a = 0; a < grupos.size(); a++) {
                Rectangle2D ga = grupos.get(a);
                Rectangle2D ampliada = new Rectangle2D.Double(ga.getX() - margen, ga.getY() - margen, ga.getWidth() + 2 * margen, ga.getHeight() + 2 * margen);
                for (int b = a + 1; b < grupos.size(); b++) {
                    if (ampliada.intersects(grupos.get(b))) {
                        ga.add(grupos.remove(b));
                        unidos = true;
                        break outer;
                    }
                }
            }
        }
        return grupos.stream().max(java.util.Comparator.comparingDouble(g -> g.getWidth() * g.getHeight())).orElse(null);
    }

    /** Mide cada trazo de la página por separado, sin dibujar nada. */
    private static final class Trazos extends PDFGraphicsStreamEngine {
        final List<Rectangle2D> cajas = new ArrayList<>();
        private Rectangle2D trazoActual;

        Trazos(PDPage pagina) { super(pagina); }

        private void sumar(double x, double y) {
            if (trazoActual == null) trazoActual = new Rectangle2D.Double(x, y, 0, 0);
            else trazoActual.add(x, y);
        }

        private void cerrarTrazo() {
            if (trazoActual != null) {
                // Los rectángulos que cubren casi toda la página (fondos) no cuentan como dibujo.
                Rectangle2D caja = getPage().getCropBox().toGeneralPath().getBounds2D();
                boolean fondo = trazoActual.getWidth() > caja.getWidth() * 0.8 && trazoActual.getHeight() > caja.getHeight() * 0.5;
                if (!fondo) cajas.add(trazoActual);
            }
            trazoActual = null;
        }

        @Override public void appendRectangle(Point2D p0, Point2D p1, Point2D p2, Point2D p3) {
            sumar(p0.getX(), p0.getY()); sumar(p1.getX(), p1.getY()); sumar(p2.getX(), p2.getY()); sumar(p3.getX(), p3.getY());
        }
        @Override public void drawImage(PDImage pdImage) { }
        @Override public void clip(int windingRule) { trazoActual = null; }
        @Override public void moveTo(float x, float y) { sumar(x, y); }
        @Override public void lineTo(float x, float y) { sumar(x, y); }
        @Override public void curveTo(float x1, float y1, float x2, float y2, float x3, float y3) { sumar(x1, y1); sumar(x2, y2); sumar(x3, y3); }
        @Override public Point2D getCurrentPoint() { return new Point2D.Float(0, 0); }
        @Override public void closePath() { }
        @Override public void endPath() { trazoActual = null; }
        @Override public void strokePath() { cerrarTrazo(); }
        @Override public void fillPath(int windingRule) { cerrarTrazo(); }
        @Override public void fillAndStrokePath(int windingRule) { cerrarTrazo(); }
        @Override public void shadingFill(COSName shadingName) { }
    }

    /** Más del 75 % de los puntos son casi blancos: un fondo o un marco, no una ilustración. */
    static boolean casiVacia(BufferedImage bi) {
        int paso = Math.max(1, Math.max(bi.getWidth(), bi.getHeight()) / 120);
        int total = 0, claros = 0;
        for (int y = 0; y < bi.getHeight(); y += paso) {
            for (int x = 0; x < bi.getWidth(); x += paso) {
                int rgb = bi.getRGB(x, y);
                int r = (rgb >> 16) & 0xff, g = (rgb >> 8) & 0xff, b = rgb & 0xff;
                total++;
                if (r > 235 && g > 235 && b > 235) claros++;
            }
        }
        return total > 0 && claros > total * 0.75;
    }

    static byte[] aJpeg(BufferedImage original) throws IOException {
        double escala = Math.min(1.0, (double) LADO_MAXIMO / Math.max(original.getWidth(), original.getHeight()));
        int ancho = Math.max(1, (int) Math.round(original.getWidth() * escala));
        int alto = Math.max(1, (int) Math.round(original.getHeight() * escala));
        BufferedImage lienzo = new BufferedImage(ancho, alto, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = lienzo.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, ancho, alto);
        g.drawImage(original, 0, 0, ancho, alto, null);
        g.dispose();
        ImageWriter escritor = ImageIO.getImageWritersByFormatName("jpg").next();
        ImageWriteParam parametros = escritor.getDefaultWriteParam();
        parametros.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        parametros.setCompressionQuality(0.82f);
        ByteArrayOutputStream salida = new ByteArrayOutputStream();
        try (ImageOutputStream flujo = ImageIO.createImageOutputStream(salida)) {
            escritor.setOutput(flujo);
            escritor.write(null, new IIOImage(lienzo, null, null), parametros);
        } finally {
            escritor.dispose();
        }
        return salida.toByteArray();
    }

    static String normalizar(String s) {
        return Normalizer.normalize(s == null ? "" : s.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }
}
