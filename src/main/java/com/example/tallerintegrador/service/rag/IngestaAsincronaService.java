package com.example.tallerintegrador.service.rag;
import com.example.tallerintegrador.service.academico.ArchivoService;
import com.example.tallerintegrador.service.academico.IntentoService;
import com.example.tallerintegrador.service.academico.SemanaService;

import com.example.tallerintegrador.entidades.postgres.Material;
import com.example.tallerintegrador.entidades.postgres.Semana;
import com.example.tallerintegrador.repository.MaterialRepository;
import com.example.tallerintegrador.repository.SemanaRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Ingesta en segundo plano, para que el docente no espere con la pantalla congelada.
 *
 * EL DETALLE QUE ROMPE ESTO SI SE HACE MAL. Un MultipartFile esta respaldado por un fichero
 * temporal que Spring BORRA en cuanto termina la peticion HTTP. Si se pasa tal cual a un hilo
 * de fondo, ese hilo intentara leerlo cuando ya no existe y la ingesta fallara con un error
 * de fichero no encontrado, de forma intermitente y dificil de reproducir. Por eso aqui se
 * copian los BYTES en memoria antes de devolver la respuesta, y el trabajo de fondo opera
 * sobre esa copia.
 *
 * Es tambien la razon de que exista `MultipartEnMemoria`: el canal de ingesta espera un
 * MultipartFile, y esta clase se lo da sin depender del fichero temporal.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IngestaAsincronaService {

    private final RagIngestionService ragIngestionService;
    private final ProgresoIngestaService progresoIngestaService;
    private final SemanaRepository semanaRepository;
    private final MaterialRepository materialRepository;
    private final ArchivoService archivoService;
    private final org.springframework.transaction.PlatformTransactionManager transactionManager;
    private final com.example.tallerintegrador.service.repaso.EstimadorTiempos estimador;

    /** Mapa, banco, clase y hojas del material, en segundo plano. Perezoso para no crear un ciclo de beans. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @org.springframework.context.annotation.Lazy
    private com.example.tallerintegrador.service.repaso.PreparacionDeMaterial preparacion;

    /** Subidas en curso por semana, para que la pantalla muestre la fase «Guardar el material». */
    private final java.util.Map<Long, java.util.concurrent.atomic.AtomicInteger> subiendo = new java.util.concurrent.ConcurrentHashMap<>();

    public boolean subiendo(Long semanaId) {
        var n = subiendo.get(semanaId);
        return n != null && n.get() > 0;
    }

    public boolean haySubidas() {
        return subiendo.values().stream().anyMatch(n -> n.get() > 0);
    }

    /** Por semana: [páginas de lo que se está subiendo, momento en que se espera terminar (ms)]. */
    private final java.util.Map<Long, double[]> estimadoPorSemana = new java.util.concurrent.ConcurrentHashMap<>();

    /** Segundos que faltan para terminar de guardar lo que se sube a la semana; 0 si nada. */
    public double segundosRestantes(Long semanaId) {
        double[] e = estimadoPorSemana.get(semanaId);
        return e == null || !subiendo(semanaId) ? 0 : Math.max(30, (e[1] - System.currentTimeMillis()) / 1000.0);
    }

    /** Páginas de lo que se está subiendo a la semana, para estimar su mapa. */
    public int paginasSubiendo(Long semanaId) {
        double[] e = estimadoPorSemana.get(semanaId);
        return e == null || !subiendo(semanaId) ? 0 : (int) e[0];
    }

    /** Páginas de un PDF; para otros formatos, una por cada 3.000 caracteres aprox. (mínimo 1). */
    static int contarPaginas(String nombre, byte[] bytes) {
        if (nombre != null && nombre.toLowerCase().endsWith(".pdf")) {
            try (org.apache.pdfbox.pdmodel.PDDocument d = org.apache.pdfbox.pdmodel.PDDocument.load(
                    new java.io.ByteArrayInputStream(bytes), org.apache.pdfbox.io.MemoryUsageSetting.setupTempFileOnly())) {
                return Math.max(1, d.getNumberOfPages());
            } catch (Exception e) {
                // Si no se puede abrir, se estima por el tamaño.
            }
        }
        return (int) Math.max(1, bytes.length / 3000);
    }

    /**
     * Copia los bytes AHORA, en el hilo de la peticion, y lanza el procesado al fondo.
     *
     * @return el id de progreso, que el frontend consulta para pintar la barra.
     */
    public String lanzar(Long semanaId, List<MultipartFile> archivos) throws IOException {
        String nombres = archivos.stream()
                .map(MultipartFile::getOriginalFilename)
                .reduce((a, b) -> a + ", " + b)
                .orElse("documento");

        String progresoId = progresoIngestaService.iniciar(nombres, semanaId);

        // Copia en memoria ANTES de que Spring borre los temporales.
        List<MultipartFile> copias = new ArrayList<>();
        List<Integer> paginas = new ArrayList<>();
        int totalPaginas = 0;
        for (MultipartFile a : archivos) {
            byte[] bytes = a.getBytes();
            copias.add(new MultipartEnMemoria(
                    a.getName(), a.getOriginalFilename(), a.getContentType(), bytes));
            int n = contarPaginas(a.getOriginalFilename(), bytes);
            paginas.add(n);
            totalPaginas += n;
        }
        double estimado = estimador.estimarGuardado(totalPaginas);
        progresoIngestaService.fijarEstimacion(progresoId, estimado);
        long fin = System.currentTimeMillis() + Math.round(estimado * 1000);
        int paginasTotal = totalPaginas;
        estimadoPorSemana.merge(semanaId, new double[]{paginasTotal, fin},
                (v, n) -> subiendo(semanaId) ? new double[]{v[0] + n[0], Math.max(v[1], n[1])} : n);

        subiendo.computeIfAbsent(semanaId, k -> new java.util.concurrent.atomic.AtomicInteger()).incrementAndGet();
        try {
            com.example.tallerintegrador.seguridad.ContextoAsincrono.runAsync(() -> {
                try {
                    List<MultipartFile> listos = new ArrayList<>();
                    List<Integer> paginasListas = new ArrayList<>();
                    if (!partirLosGrandes(copias, paginas, listos, paginasListas, progresoId)) return;
                    procesar(semanaId, listos, paginasListas, progresoId);
                } finally {
                    subiendo.computeIfPresent(semanaId, (k, n) -> n.decrementAndGet() <= 0 ? null : n);
                }
            });
        } catch (RuntimeException e) {
            subiendo.computeIfPresent(semanaId, (k, n) -> n.decrementAndGet() <= 0 ? null : n);
            throw e;
        }
        return progresoId;
    }

    /** Comprime o parte los PDF de más de 15 MB. Devuelve false si alguno falla. */
    private boolean partirLosGrandes(List<MultipartFile> copias, List<Integer> paginas,
                                     List<MultipartFile> listos, List<Integer> paginasListas, String progresoId) {
        for (int i = 0; i < copias.size(); i++) {
            MultipartFile c = copias.get(i);
            if (c.getSize() <= com.example.tallerintegrador.service.util.MaterialGrande.MAX_BYTES) {
                listos.add(c);
                paginasListas.add(paginas.get(i));
                continue;
            }
            progresoIngestaService.actualizar(progresoId, ProgresoIngestaService.Fase.LEYENDO,
                    "Partiendo «" + c.getOriginalFilename() + "» en partes de hasta 15 MB");
            try {
                var piezas = com.example.tallerintegrador.service.util.MaterialGrande.preparar(c.getOriginalFilename(), c.getBytes());
                for (var p : piezas) {
                    listos.add(new MultipartEnMemoria(c.getName(), p.nombre(), "application/pdf", p.datos()));
                    paginasListas.add(p.paginas() > 0 ? p.paginas() : paginas.get(i));
                }
                if (piezas.size() > 1) {
                    log.info("[SUBIDA] «{}» ({} MB) partido en {} materiales", c.getOriginalFilename(),
                            Math.round(c.getSize() / 1048576.0), piezas.size());
                }
            } catch (IllegalArgumentException | IOException e) {
                progresoIngestaService.terminar(progresoId, false, e instanceof IllegalArgumentException
                        ? e.getMessage() : "No se pudo leer «" + c.getOriginalFilename() + "»: ¿es un PDF válido?");
                return false;
            }
        }
        return true;
    }

    private void procesar(Long semanaId, List<MultipartFile> archivos, List<Integer> paginas, String progresoId) {
        try {
            for (int i = 0; i < archivos.size(); i++) {
                MultipartFile archivo = archivos.get(i);
                int paginasArchivo = paginas.get(i);
                long inicio = System.currentTimeMillis();
                var resultado = ragIngestionService.ingestarArchivo(archivo, progresoId);

                if (!resultado.exitoso()) {
                    progresoIngestaService.terminar(progresoId, false, resultado.errorMensaje());
                    return;
                }

                progresoIngestaService.actualizar(progresoId, ProgresoIngestaService.Fase.GUARDANDO, null);
                estimador.registrarGuardado(paginasArchivo, (System.currentTimeMillis() - inicio) / 1000.0);
                registrarMaterial(semanaId, archivo.getOriginalFilename(), resultado.archivoId(), paginasArchivo);
            }
            progresoIngestaService.terminar(progresoId, true, null);
        } catch (Exception e) {
            log.error("[INGESTA-ASYNC] Falló el procesado: {}", e.getMessage(), e);
            progresoIngestaService.terminar(progresoId, false, e.getMessage());
        }
    }

    /**
     * Se abre una transacción propia AQUÍ y no alrededor de todo el procesado: mantenerla
     * abierta durante los minutos que dura la ingesta bloquearía una conexión del pool sin
     * necesidad, y un fallo al final desharía trabajo ya válido.
     *
     * SE USA TransactionTemplate Y NO @Transactional POR UN MOTIVO CONCRETO. Este método se
     * llama desde `procesar()`, que está en esta misma clase. `@Transactional` de Spring
     * funciona mediante un proxy que envuelve al bean: una llamada interna (`this.metodo()`)
     * no pasa por ese proxy, así que la anotación **no habría hecho nada** y la transacción
     * que el comentario prometía no habría existido. Es un fallo silencioso clásico: el
     * código parece transaccional, compila, funciona en el caso feliz, y solo se nota cuando
     * algo falla a mitad y los datos quedan inconsistentes.
     *
     * `TransactionTemplate` no depende del proxy: abre la transacción de forma explícita.
     * Es además el patrón que ya usa IntentoService.guardarIntentoCompleto.
     */
    private void registrarMaterial(Long semanaId, String nombreArchivo, String archivoId, int paginas) {
        Long materialId = new TransactionTemplate(transactionManager).execute(status -> {
            Semana semana = semanaRepository.findById(semanaId)
                    .orElseThrow(() -> new RuntimeException("Semana no encontrada: " + semanaId));

            Material material = new Material();
            material.setNombreArchivo(nombreArchivo);
            material.setMongoId(archivoId);
            material.setSemana(semana);
            material.setVisible(true);
            materialRepository.save(material);

            // Mismo criterio que SemanaService.subirArchivos: el nombre del tema se deriva de
            // los subtemas solo si el docente no puso uno propio.
            if (semana.getNombreTema() == null || semana.getNombreTema().isBlank()) {
                List<String> subtemas = archivoService.obtenerSubtemas(archivoId);
                if (subtemas != null && !subtemas.isEmpty()) {
                    semana.setNombreTema(
                            String.join(" · ", subtemas.subList(0, Math.min(2, subtemas.size()))));
                    semanaRepository.save(semana);
                }
            }
            return material.getId();
        });
        estimador.recordarPaginas(materialId, paginas);
        try {
            if (preparacion != null) preparacion.programar(materialId);
        } catch (Exception e) {
            log.warn("[HOJAS] No se programaron: {}", e.getMessage());
        }
    }

    /** MultipartFile respaldado por un array de bytes, no por un fichero temporal. */
    private record MultipartEnMemoria(
            String name, String originalFilename, String contentType, byte[] contenido)
            implements MultipartFile {

        @Override public String getName() { return name; }
        @Override public String getOriginalFilename() { return originalFilename; }
        @Override public String getContentType() { return contentType; }
        @Override public boolean isEmpty() { return contenido == null || contenido.length == 0; }
        @Override public long getSize() { return contenido == null ? 0 : contenido.length; }
        @Override public byte[] getBytes() { return contenido; }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(contenido); }
        @Override public org.springframework.core.io.Resource getResource() {
            return new ByteArrayResource(contenido);
        }
        @Override public void transferTo(java.io.File destino) throws IOException {
            try (OutputStream os = Files.newOutputStream(destino.toPath())) {
                os.write(contenido);
            }
        }
        @Override public void transferTo(Path destino) throws IOException {
            Files.write(destino, contenido);
        }
    }
}
