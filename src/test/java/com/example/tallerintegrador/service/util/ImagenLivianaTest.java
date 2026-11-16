package com.example.tallerintegrador.service.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

class ImagenLivianaTest {

    private static byte[] png(int lado) throws Exception {
        BufferedImage img = new BufferedImage(lado, lado, BufferedImage.TYPE_INT_ARGB);
        Random azar = new Random(1);
        for (int y = 0; y < lado; y++) for (int x = 0; x < lado; x++) {
            img.setRGB(x, y, new Color((x * 255) / lado, (y * 255) / lado, azar.nextInt(60) + 120).getRGB());
        }
        ByteArrayOutputStream salida = new ByteArrayOutputStream();
        ImageIO.write(img, "png", salida);
        return salida.toByteArray();
    }

    @Test
    @DisplayName("Una ilustración de 1024 px en PNG queda en JPEG de 768 px y mucho más liviana")
    void achica() throws Exception {
        byte[] original = png(1024);
        byte[] liviana = ImagenLiviana.aJpeg(original);
        BufferedImage leida = ImageIO.read(new ByteArrayInputStream(liviana));
        assertThat(ImagenLiviana.esJpeg(liviana)).isTrue();
        assertThat(Math.max(leida.getWidth(), leida.getHeight())).isEqualTo(768);
        assertThat(liviana.length).isLessThan(original.length / 3);
        assertThat(ImagenLiviana.tipo(liviana)).isEqualTo("image/jpeg");
    }

    @Test
    @DisplayName("Lo que ya es JPEG o no es imagen se devuelve tal cual")
    void noRompe() throws Exception {
        byte[] jpeg = ImagenLiviana.aJpeg(png(200));
        assertThat(ImagenLiviana.aJpeg(jpeg)).isSameAs(jpeg);
        byte[] basura = {1, 2, 3, 4};
        assertThat(ImagenLiviana.aJpeg(basura)).isSameAs(basura);
    }
}
