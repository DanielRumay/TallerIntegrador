package com.example.tallerintegrador.service.util;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

/**
 * Achica una imagen generada para que viaje y se guarde con menos datos.
 *
 * POR QUÉ. El generador devuelve PNG de unos 1 024 px y alrededor de 1 MB, y antes viajaban dentro
 * del JSON en base64, que agrega un tercio más. En la pantalla de la clase se ven a menos de 500 px:
 * a 768 px en JPEG pesan del orden de 100 KB. Menos datos por la red es menos energía en el
 * servidor, en la red y en el equipo del alumno.
 */
public final class ImagenLiviana {

    private ImagenLiviana() {}

    public static final int LADO_MAXIMO = 768;
    public static final float CALIDAD = 0.82f;

    public static boolean esJpeg(byte[] datos) {
        return datos != null && datos.length > 2 && (datos[0] & 0xFF) == 0xFF && (datos[1] & 0xFF) == 0xD8;
    }

    public static String tipo(byte[] datos) {
        return esJpeg(datos) ? "image/jpeg" : "image/png";
    }

    /** Devuelve la imagen en JPEG, con su lado mayor en LADO_MAXIMO como mucho; si falla, la original. */
    public static byte[] aJpeg(byte[] original) {
        if (original == null || esJpeg(original)) return original;
        try {
            BufferedImage leida = ImageIO.read(new ByteArrayInputStream(original));
            if (leida == null) return original;
            double escala = Math.min(1.0, (double) LADO_MAXIMO / Math.max(leida.getWidth(), leida.getHeight()));
            int ancho = Math.max(1, (int) Math.round(leida.getWidth() * escala));
            int alto = Math.max(1, (int) Math.round(leida.getHeight() * escala));
            // JPEG no tiene transparencia: se pinta sobre blanco.
            BufferedImage lienzo = new BufferedImage(ancho, alto, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = lienzo.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, ancho, alto);
            g.drawImage(leida, 0, 0, ancho, alto, null);
            g.dispose();
            ImageWriter escritor = ImageIO.getImageWritersByFormatName("jpg").next();
            ImageWriteParam parametros = escritor.getDefaultWriteParam();
            parametros.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            parametros.setCompressionQuality(CALIDAD);
            ByteArrayOutputStream salida = new ByteArrayOutputStream();
            try (ImageOutputStream flujo = ImageIO.createImageOutputStream(salida)) {
                escritor.setOutput(flujo);
                escritor.write(null, new IIOImage(lienzo, null, null), parametros);
            } finally {
                escritor.dispose();
            }
            byte[] jpeg = salida.toByteArray();
            return jpeg.length < original.length ? jpeg : original;
        } catch (IOException | RuntimeException e) {
            return original;
        }
    }
}
