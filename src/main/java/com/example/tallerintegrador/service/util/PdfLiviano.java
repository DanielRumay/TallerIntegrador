package com.example.tallerintegrador.service.util;

import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSObject;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Achica un PDF pesado volviendo a guardar sus imágenes en JPEG y a menor resolución.
 *
 * POR QUÉ. Cada material se guarda en MongoDB como un documento, que no puede pasar de 16 MB (por
 * eso el tope de 15 MB). Las fichas del Minedu pesan sobre todo por sus ilustraciones. El texto, las
 * fuentes y los dibujos vectoriales no se tocan, así que lo que lee la IA no cambia.
 *
 * CÓMO. Se recorren todos los objetos del archivo, no solo los que cuelgan de cada página: en el
 * cuaderno de Comunicación 2.° más de la mitad de las imágenes estaban dentro de máscaras de
 * transparencia y patrones. Cada imagen se reescribe en su mismo objeto, así que todo lo que la
 * usaba sigue apuntando a ella. Las máscaras suaves (transparencia) se achican sin pérdida y se
 * conservan: el recorte de las ilustraciones no cambia.
 *
 * Una imagen se reemplaza solo si la versión nueva pesa menos; una que no se puede leer se deja.
 * Si nada mejora, se devuelve el PDF original.
 */
public final class PdfLiviano {

    private PdfLiviano() {}

    /** Lado mayor de la imagen recomprimida: unos 150 ppp en una página A4, de sobra para leer. */
    static final int LADO_MAXIMO = 1600;
    static final float CALIDAD = 0.7f;
    /** Imágenes más livianas que esto no valen el trabajo. */
    static final int BYTES_MINIMOS = 16 * 1024;

    public static boolean esPdf(byte[] datos) {
        return datos != null && datos.length > 4 && datos[0] == '%' && datos[1] == 'P' && datos[2] == 'D' && datos[3] == 'F';
    }

    /** Devuelve el PDF con sus imágenes recomprimidas; si no logra achicarlo, el original. */
    public static byte[] comprimir(byte[] original) {
        if (!esPdf(original)) return original;
        try (PDDocument doc = PDDocument.load(original)) {
            byte[] nuevo = comprimir(doc);
            return nuevo.length < original.length ? nuevo : original;
        } catch (IOException | RuntimeException e) {
            return original;
        }
    }

    /** Une los objetos repetidos, recomprime las imágenes del documento abierto y lo guarda. */
    public static byte[] comprimir(PDDocument doc) throws IOException {
        unirRepetidos(doc);
        List<COSStream> imagenes = new ArrayList<>();
        Set<COSStream> mascaras = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<COSBase> intocables = Collections.newSetFromMap(new IdentityHashMap<>());
        for (COSObject objeto : doc.getDocument().getObjects()) {
            COSBase base = objeto.getObject();
            if (base instanceof COSStream s && COSName.IMAGE.equals(s.getCOSName(COSName.SUBTYPE))) {
                imagenes.add(s);
                if (s.getDictionaryObject(COSName.SMASK) instanceof COSStream m) mascaras.add(m);
            }
            // Máscara de transparencia de un estado gráfico (/SMask con /G): lo que se dibuja dentro
            // vale por su tono exacto. Recomprimirlo dejaba un recuadro gris detrás de los títulos.
            if (base instanceof COSDictionary d && !(base instanceof COSStream) && d.getDictionaryObject(COSName.G) instanceof COSStream grupo
                    && d.containsKey(COSName.S)) {
                juntarImagenes(grupo, intocables);
            }
        }
        for (COSStream s : imagenes) {
            if (intocables.contains(s)) continue;
            try {
                if (mascaras.contains(s)) achicarMascara(doc, s);
                else achicarImagen(doc, s);
            } catch (IOException | RuntimeException ignorada) {
                // Una imagen que no se puede leer se deja como está.
            }
        }
        ByteArrayOutputStream salida = new ByteArrayOutputStream();
        doc.save(salida);
        return salida.toByteArray();
    }

    /**
     * Deja una sola copia de cada flujo repetido byte a byte (dibujos de fondo, marcos, logos) y
     * quita los metadatos XMP de los objetos internos.
     *
     * POR QUÉ. Las fichas de Comunicación separadas del cuadernillo traían en cada página su propia
     * copia de los mismos dibujos vectoriales: la Ficha 1 de 2.° pesaba 18 MB, 15,6 de ellos en 176
     * flujos de dibujo que eran 55 distintos. Unirlos no cambia nada de lo que se ve ni del texto.
     *
     * @return cuántos flujos repetidos se unieron
     */
    static int unirRepetidos(PDDocument doc) throws IOException {
        java.util.Map<String, COSObject> primero = new java.util.HashMap<>();
        java.util.Map<String, COSObject> reemplazo = new java.util.HashMap<>();
        List<COSObject> objetos = new ArrayList<>(doc.getDocument().getObjects());
        java.security.MessageDigest sha;
        try {
            sha = java.security.MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException e) {
            return 0;
        }
        for (COSObject o : objetos) {
            if (!(o.getObject() instanceof COSStream s)) continue;
            byte[] datos;
            try (InputStream entrada = s.createRawInputStream()) {
                datos = entrada.readAllBytes();
            } catch (IOException e) {
                continue;
            }
            StringBuilder clave = new StringBuilder(java.util.HexFormat.of().formatHex(sha.digest(datos)));
            for (java.util.Map.Entry<COSName, COSBase> e : s.entrySet()) {
                if (COSName.LENGTH.equals(e.getKey())) continue;
                clave.append('|').append(e.getKey().getName()).append('=').append(e.getValue());
            }
            COSObject canonico = primero.putIfAbsent(clave.toString(), o);
            if (canonico != null) reemplazo.put(llave(o), canonico);
        }
        COSBase catalogo = doc.getDocumentCatalog().getCOSObject();
        for (COSObject o : objetos) {
            COSBase base = o.getObject();
            if (base instanceof COSDictionary d && base != catalogo && d.containsKey(COSName.METADATA)) d.removeItem(COSName.METADATA);
            if (!reemplazo.isEmpty()) repuntar(base, reemplazo);
        }
        if (!reemplazo.isEmpty()) repuntar(doc.getDocument().getTrailer(), reemplazo);
        return reemplazo.size();
    }

    private static String llave(COSObject o) {
        return o.getObjectNumber() + " " + o.getGenerationNumber();
    }

    /** Cambia, dentro de un objeto (sin entrar a otros objetos indirectos), las referencias a copias por la original. */
    private static void repuntar(COSBase base, java.util.Map<String, COSObject> reemplazo) {
        if (base instanceof COSDictionary d) {
            for (COSName k : new ArrayList<>(d.keySet())) {
                COSBase v = d.getItem(k);
                if (v instanceof COSObject ref) {
                    COSObject nuevo = reemplazo.get(llave(ref));
                    if (nuevo != null) d.setItem(k, nuevo);
                } else {
                    repuntar(v, reemplazo);
                }
            }
        } else if (base instanceof org.apache.pdfbox.cos.COSArray a) {
            for (int i = 0; i < a.size(); i++) {
                COSBase v = a.get(i);
                if (v instanceof COSObject ref) {
                    COSObject nuevo = reemplazo.get(llave(ref));
                    if (nuevo != null) a.set(i, nuevo);
                } else {
                    repuntar(v, reemplazo);
                }
            }
        }
    }

    /** Todas las imágenes que dibuja un formulario, también dentro de sus formularios y patrones. */
    private static void juntarImagenes(COSStream formulario, Set<COSBase> salida) {
        if (!salida.add(formulario)) return;
        if (!(formulario.getDictionaryObject(COSName.RESOURCES) instanceof COSDictionary recursos)) return;
        for (COSName tipo : List.of(COSName.XOBJECT, COSName.PATTERN)) {
            if (!(recursos.getDictionaryObject(tipo) instanceof COSDictionary lista)) continue;
            for (COSName nombre : lista.keySet()) {
                if (lista.getDictionaryObject(nombre) instanceof COSStream s) {
                    salida.add(s);
                    if (s.getDictionaryObject(COSName.SMASK) instanceof COSStream m) salida.add(m);
                    juntarImagenes(s, salida);
                }
            }
        }
    }

    /** Una imagen de color: a JPEG, con su lado mayor en LADO_MAXIMO como mucho. Su máscara se conserva. */
    static void achicarImagen(PDDocument doc, COSStream s) throws IOException {
        long peso = s.getLength();
        if (peso < BYTES_MINIMOS) return;
        // Recortes de un bit y máscaras por color: en JPEG perderían el borde.
        if (s.getBoolean(COSName.IMAGE_MASK, false) || s.getInt(COSName.BITS_PER_COMPONENT) == 1
                || s.containsKey(COSName.MASK)) return;
        PDImageXObject imagen = new PDImageXObject(new PDStream(s), null);
        BufferedImage leida;
        if (s.containsKey(COSName.SMASK)) {
            leida = imagen.getOpaqueImage();
        } else {
            // Submuestreo al leer: una foto de 6000 px no se carga entera en memoria (el backend tiene 1,5 GB).
            int submuestreo = Math.max(1, Math.max(imagen.getWidth(), imagen.getHeight()) / LADO_MAXIMO);
            leida = imagen.getImage(null, submuestreo);
        }
        if (leida == null) return;
        PDImageXObject jpeg = JPEGFactory.createFromImage(doc, achicada(leida, BufferedImage.TYPE_INT_RGB), CALIDAD);
        reemplazar(s, jpeg.getCOSObject(), COSName.DCT_DECODE, COSName.DEVICERGB);
    }

    /** Una máscara de transparencia: más chica y sin pérdida, para que el recorte no se deforme. */
    static void achicarMascara(PDDocument doc, COSStream s) throws IOException {
        if (s.getLength() < BYTES_MINIMOS) return;
        PDImageXObject mascara = new PDImageXObject(new PDStream(s), null);
        BufferedImage alfa = mascara.getImage();
        if (alfa == null) return;
        if (Math.max(alfa.getWidth(), alfa.getHeight()) <= LADO_MAXIMO) return; // Ya es chica: comprimirla igual no gana.
        PDImageXObject gris = LosslessFactory.createFromImage(doc, achicada(alfa, BufferedImage.TYPE_BYTE_GRAY));
        reemplazar(s, gris.getCOSObject(), COSName.FLATE_DECODE, COSName.DEVICEGRAY);
    }

    /**
     * Pone en el objeto original los datos ya codificados de la imagen nueva, si pesan menos. Se
     * reescribe en su sitio para que todo lo que apuntaba a la imagen la siga encontrando.
     */
    private static void reemplazar(COSStream destino, COSStream nueva, COSName filtro, COSName espacio) throws IOException {
        if (nueva.getLength() >= destino.getLength()) return;
        byte[] datos;
        try (InputStream entrada = nueva.createRawInputStream()) {
            datos = entrada.readAllBytes();
        }
        try (OutputStream salida = destino.createRawOutputStream()) {
            salida.write(datos);
        }
        COSDictionary d = destino;
        d.setItem(COSName.FILTER, filtro);
        d.removeItem(COSName.DECODE_PARMS);
        d.removeItem(COSName.DECODE);
        d.setInt(COSName.WIDTH, nueva.getInt(COSName.WIDTH));
        d.setInt(COSName.HEIGHT, nueva.getInt(COSName.HEIGHT));
        d.setInt(COSName.BITS_PER_COMPONENT, 8);
        d.setItem(COSName.COLORSPACE, espacio);
    }

    /** Copia la imagen con su lado mayor en LADO_MAXIMO como mucho; en color, sobre blanco. */
    private static BufferedImage achicada(BufferedImage leida, int tipo) {
        double escala = Math.min(1.0, (double) LADO_MAXIMO / Math.max(leida.getWidth(), leida.getHeight()));
        int ancho = Math.max(1, (int) Math.round(leida.getWidth() * escala));
        int alto = Math.max(1, (int) Math.round(leida.getHeight() * escala));
        BufferedImage lienzo = new BufferedImage(ancho, alto, tipo);
        Graphics2D g = lienzo.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        if (tipo == BufferedImage.TYPE_INT_RGB) {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, ancho, alto);
        }
        g.drawImage(leida, 0, 0, ancho, alto, null);
        g.dispose();
        return lienzo;
    }
}
