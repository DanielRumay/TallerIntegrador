package com.example.tallerintegrador.service.academico;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class LibroServiceTest {

    /** Un libro de prueba: cada elemento es la primera línea de una página. */
    private static byte[] libro(List<String> cabeceras) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            for (String cabecera : cabeceras) {
                PDPage pagina = new PDPage();
                doc.addPage(pagina);
                try (PDPageContentStream s = new PDPageContentStream(doc, pagina)) {
                    s.beginText();
                    s.setFont(PDType1Font.HELVETICA, 12);
                    s.newLineAtOffset(72, 700);
                    s.showText(cabecera);
                    s.newLineAtOffset(0, -18);
                    s.showText("Texto de la pagina sobre el tema de esta seccion.");
                    s.endText();
                }
            }
            ByteArrayOutputStream salida = new ByteArrayOutputStream();
            doc.save(salida);
            return salida.toByteArray();
        }
    }

    private static LibroService servicio() {
        return new LibroService(null, null, null, null, null);
    }

    @Test
    @DisplayName("Detecta las unidades por el título de la página y deja la presentación aparte")
    void detectaUnidades() throws Exception {
        byte[] pdf = libro(List.of("Presentacion", "Indice", "Unidad 1: Nos comunicamos", "Seguimos", "Unidad 2: Leemos cuentos", "Mas lectura", "Mas aun"));
        try (PDDocument doc = PDDocument.load(pdf)) {
            var a = servicio().analizarPdf(doc, "x", "cuaderno.pdf");
            assertThat(a.metodo()).isEqualTo("títulos de las páginas");
            assertThat(a.capitulos()).extracting(LibroService.Capitulo::titulo)
                    .containsExactly("Presentación (páginas 1 a 2)", "Unidad 1: Nos comunicamos", "Unidad 2: Leemos cuentos");
            assertThat(a.capitulos().get(1).desde()).isEqualTo(3);
            assertThat(a.capitulos().get(1).hasta()).isEqualTo(4);
            assertThat(a.capitulos().get(2).hasta()).isEqualTo(7);
        }
    }

    @Test
    @DisplayName("Una página que dice 'Unidad 1 (continuación)' sigue siendo la unidad 1")
    void continuacion() throws Exception {
        byte[] pdf = libro(List.of("Portada", "Unidad 1: Los seres vivos", "Unidad 1 (continuacion)", "Unidad 2: El agua", "Unidad 2 (continuacion)"));
        try (PDDocument doc = PDDocument.load(pdf)) {
            var caps = servicio().analizarPdf(doc, "x", "c.pdf").capitulos();
            assertThat(caps).extracting(LibroService.Capitulo::titulo).containsExactly("Presentación (páginas 1 a 1)", "Unidad 1: Los seres vivos", "Unidad 2: El agua");
            assertThat(caps.get(1).hasta()).isEqualTo(3);
        }
    }

    @Test
    @DisplayName("Si no hay unidades, usa las fichas o sesiones")
    void usaFichas() throws Exception {
        byte[] pdf = libro(List.of("Ficha 1: El sujeto", "Sigue", "Ficha 2: El predicado", "Ficha 3: La oracion"));
        try (PDDocument doc = PDDocument.load(pdf)) {
            assertThat(servicio().analizarPdf(doc, "x", "fichas.pdf").capitulos()).hasSize(3);
        }
    }

    @Test
    @DisplayName("Sin estructura reconocible, propone partes de diez páginas")
    void sinEstructura() throws Exception {
        String[] paginas = new String[25];
        java.util.Arrays.fill(paginas, "Texto corrido");
        try (PDDocument doc = PDDocument.load(libro(List.of(paginas)))) {
            var a = servicio().analizarPdf(doc, "x", "libro.pdf");
            assertThat(a.capitulos()).extracting(LibroService.Capitulo::titulo)
                    .containsExactly("Páginas 1 a 10", "Páginas 11 a 20", "Páginas 21 a 25");
        }
    }

    @Test
    @DisplayName("El corte copia solo las páginas elegidas, en orden")
    void corta() throws Exception {
        byte[] pdf = libro(List.of("A", "B", "C", "D", "E"));
        byte[] parte = LibroService.cortarPdf(pdf, new java.util.TreeSet<>(Set.of(2, 4, 5)));
        try (PDDocument doc = PDDocument.load(parte)) {
            assertThat(doc.getNumberOfPages()).isEqualTo(3);
            String texto = new org.apache.pdfbox.text.PDFTextStripper().getText(doc);
            assertThat(texto.indexOf("B")).isLessThan(texto.indexOf("D"));
            assertThat(texto).doesNotContain("C\n");
        }
    }

    @Test
    @DisplayName("Lee el índice con títulos y números separados, en dos páginas (Cuadernillo de Comunicación 2, 2025)")
    void indiceSeparado() {
        // Así entrega PDFBox las páginas 6 y 7 del cuadernillo; la carátula y las primeras páginas
        // no se numeran: la página impresa 7 es la 9 del PDF.
        List<String> paginas = new java.util.ArrayList<>(java.util.Collections.nCopies(40, "texto"));
        paginas.set(5, "4\nÍndice\nLeemos y escribimos \nnuestra ficha personal\nElaboramos el cartel de \nresponsabilidades \n7\n17\nUNIDAD\n1\nUNIDAD\n2\nindice OK.indd   4 5/24/25   8:57 AM");
        paginas.set(6, "5\nLeemos y escribimos \ncanciones\n¿Cómo soy?\n27\n29\nUNIDAD\n3\nUNIDAD\n4\nindice OK.indd   5 5/24/25");
        for (int p = 8; p < 40; p++) paginas.set(p, (p - 1) + "\nEn esta unidad, aprenderás algo.");
        var e = LibroService.indiceDelLibro(paginas);
        assertThat(e).extracting(LibroService.Entrada::titulo)
                .containsExactly("Leemos y escribimos nuestra ficha personal", "Elaboramos el cartel de responsabilidades", "Leemos y escribimos canciones", "¿Cómo soy?");
        assertThat(e).extracting(LibroService.Entrada::pagina).containsExactly(9, 19, 29, 31);
    }

    @Test
    @DisplayName("Lee el índice con puntos y deja fuera las secciones que se repiten en cada unidad (Texto de Comunicación 4, 2025)")
    void indiceConPuntos() {
        List<String> paginas = new java.util.ArrayList<>(java.util.Collections.nCopies(40, "texto corrido"));
        paginas.set(5, String.join("\n",
                "¿Qué contiene tu Texto de Comunicación 4?",
                "Compartimos juegos divertidos ..................  6",
                "Leemos ..................................  8",
                "Escribimos ..............................  16",
                "Difundimos el cuidado de la salud visual ......  26",
                "Leemos ..................................  30",
                "Escribimos ..............................  33 "));
        paginas.set(7, "Compartimos juegos divertidos\nChicos, ¿qué jugaremos hoy?");
        paginas.set(27, "Difundimos el cuidado de la salud visual\nTexto");
        var e = LibroService.indiceDelLibro(paginas);
        assertThat(e).extracting(LibroService.Entrada::titulo).containsExactly("Compartimos juegos divertidos", "Difundimos el cuidado de la salud visual");
        assertThat(e).extracting(LibroService.Entrada::pagina).containsExactly(8, 28);
    }

    @Test
    @DisplayName("Un marcador con nombre de archivo se reemplaza por el título de la página, aunque venga letra por letra")
    void marcadorConNombreDeArchivo() {
        assertThat(LibroService.esNombreDeArchivo("Pag 5-24 comunicacion 6to OK_WEB")).isTrue();
        assertThat(LibroService.esNombreDeArchivo("Unidad 1: La convivencia")).isFalse();
        // Así lo entrega PDFBox para el cuaderno de trabajo de 6.° del Minedu.
        assertThat(LibroService.tituloDeRespaldo("1\nUN\nIDADFortalecemos nuestra convivencia\n5\nLeemos"))
                .isEqualTo("Unidad 1: Fortalecemos nuestra convivencia");
        assertThat(LibroService.tituloDeRespaldo("81\n5\nUN\nIDADReconocemos los aportes de la ciencia\nLeemos"))
                .isEqualTo("Unidad 5: Reconocemos los aportes de la ciencia");
        assertThat(LibroService.tituloDeRespaldo("6\nUN\nIDAD\n101\nLeemos y descubrimos la necesidad\nde cuidar"))
                .isEqualTo("Unidad 6: Leemos y descubrimos la necesidad");
        assertThat(LibroService.tituloDeRespaldo("Promovemos nuestros derechos y deberes\nLeemos la crónica"))
                .isEqualTo("Promovemos nuestros derechos y deberes");
    }

    @Test
    @DisplayName("Reconoce títulos de capítulo escritos de varias formas, y no confunde una oración con un título")
    void titulos() {
        var unidad = LibroService.NIVELES.get(0);
        assertThat(LibroService.tituloDePagina("UNIDAD 3\nCuidamos el agua\n...", unidad)).isEqualTo("UNIDAD 3: Cuidamos el agua");
        assertThat(LibroService.tituloDePagina("Capítulo IV. El átomo\n", unidad)).isEqualTo("Capítulo IV. El átomo");
        assertThat(LibroService.tituloDePagina("En la unidad 3 vimos que el agua se evapora con el calor del sol.", unidad)).isNull();
    }

    @Test
    @DisplayName("Fichas del Minedu: la cabecera viene pegada al número de página y al grado; el índice no abre ninguna ficha")
    void cabecerasDeFichasDelMinedu() {
        var ficha = LibroService.NIVELES.get(1);
        // Texto real de PDFBox en Fichas de aprendizaje de Comunicación 2 y 4 (Minedu, 2025).
        assertThat(LibroService.tituloDePagina("\n5Ficha 1 2.° grado de secundaria\nExpresar mensajes escritos", ficha)).startsWith("Ficha 1");
        assertThat(LibroService.tituloDePagina("\n6 2.° grado de secundaria Ficha 1\nLeemos para reflexionar", ficha)).startsWith("Ficha 1");
        assertThat(LibroService.tituloDePagina("\n5\n4.° grado de secundariaFicha 1\nRelacionar las ideas", ficha)).startsWith("Ficha 1");
        assertThat(LibroService.tituloDePagina("\n28\nFicha 24.° grado de secundaria\nLeemos diversos tipos", ficha)).startsWith("Ficha 2");
        assertThat(LibroService.tituloDePagina("\nÍndice\nFicha   1\n¿Cómo podemos expresar...? 5", ficha)).isNull();
        // El número de página no se confunde con el de la ficha.
        assertThat(LibroService.claveDe(LibroService.tituloDePagina("\n26 2.° grado de secundaria Ficha 2\nPropósito", ficha), ficha))
                .isEqualTo(LibroService.claveDe("Ficha 2", ficha));
    }

    @Test
    @DisplayName("Las páginas que pone el docente se validan contra el largo del libro")
    void paginasDelDocente() {
        assertThat(LibroService.paginasDe(new LibroService.Rango(7, 9), 80)).containsExactly(7, 8, 9);
        assertThat(LibroService.paginasDe(new LibroService.Rango(80, 80), 80)).containsExactly(80);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> LibroService.paginasDe(new LibroService.Rango(0, 5), 80))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("de la 1 a la 80");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> LibroService.paginasDe(new LibroService.Rango(10, 9), 80))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> LibroService.paginasDe(new LibroService.Rango(70, 81), 80))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Una parte sin título se nombra por sus páginas")
    void nombrePorPaginas() {
        assertThat(LibroService.describir(new java.util.TreeSet<>(Set.of(7, 8, 9)))).isEqualTo("Páginas 7 a 9");
        assertThat(LibroService.describir(new java.util.TreeSet<>(Set.of(7, 8, 20, 21, 30)))).isEqualTo("Páginas 7 a 8, 20 a 21, 30");
        assertThat(LibroService.describir(new java.util.TreeSet<>(Set.of(4)))).isEqualTo("Página 4");
    }
}
