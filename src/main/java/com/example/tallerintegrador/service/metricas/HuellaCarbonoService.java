package com.example.tallerintegrador.service.metricas;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Estimación de la energía y el carbono del sistema, por charla, siguiendo la idea de la
 * especificación Software Carbon Intensity (SCI) de la Green Software Foundation: (energía ×
 * intensidad de la red) por unidad funcional, que aquí es una charla.
 *
 * ES UNA ESTIMACIÓN CON SUPUESTOS, NO UNA MEDICIÓN. Lo que sí se mide: las llamadas a la IA, sus
 * tokens, las imágenes generadas y el tiempo de CPU del proceso. Lo que se supone, y por eso es
 * configurable y se devuelve junto al resultado:
 *  - Energía y carbono por llamada de texto a la IA: 0,24 Wh y 0,03 gCO2e, la mediana que publicó
 *    Google para una consulta de texto a Gemini (agosto de 2025). Es otro modelo y otro tamaño de
 *    consulta, así que es solo un orden de magnitud.
 *  - Energía por imagen generada: 2,9 Wh, el promedio de generación de imágenes medido por Luccioni,
 *    Jernite y Strubell (2024) en modelos abiertos.
 *  - Potencia del servidor por núcleo ocupado e intensidad de la red eléctrica, que dependen del
 *    proveedor y de la región del servidor y no se conocen: valores por defecto conservadores.
 */
@Service
public class HuellaCarbonoService {

    @Value("${app.huella.wh-por-llamada:0.24}")
    private double whPorLlamada = 0.24;

    @Value("${app.huella.gco2-por-llamada:0.03}")
    private double gco2PorLlamada = 0.03;

    @Value("${app.huella.wh-por-imagen:2.9}")
    private double whPorImagen = 2.9;

    /** Potencia atribuida a un núcleo de CPU ocupado al 100 %. */
    @Value("${app.huella.watts-por-nucleo:10}")
    private double wattsPorNucleo = 10;

    /** gCO2e por kWh de la red del servidor; por defecto, el promedio mundial aproximado. */
    @Value("${app.huella.gco2-por-kwh:460}")
    private double gco2PorKwh = 460;

    private final Instant inicio = Instant.now();
    private final AtomicLong charlas = new AtomicLong();

    public void charlaEntregada() {
        charlas.incrementAndGet();
    }

    /** Segundos de CPU usados por el proceso desde que arrancó; -1 si la plataforma no lo informa. */
    static double segundosDeCpu() {
        var os = ManagementFactory.getOperatingSystemMXBean();
        if (os instanceof com.sun.management.OperatingSystemMXBean sun) {
            long ns = sun.getProcessCpuTime();
            return ns < 0 ? -1 : ns / 1e9;
        }
        return -1;
    }

    public Map<String, Object> estimar() {
        return estimar(ContadorIA.totales(), segundosDeCpu(), charlas.get());
    }

    Map<String, Object> estimar(ContadorIA.Totales t, double cpu, long numCharlas) {
        long llamadasTexto = Math.max(0, t.llamadas() - t.imagenes());
        double whIA = llamadasTexto * whPorLlamada + t.imagenes() * whPorImagen;
        double whServidor = cpu < 0 ? 0 : cpu * wattsPorNucleo / 3600.0;
        double gIA = llamadasTexto * gco2PorLlamada + t.imagenes() * whPorImagen / 1000.0 * gco2PorKwh;
        double gServidor = whServidor / 1000.0 * gco2PorKwh;

        Map<String, Object> medido = new LinkedHashMap<>();
        medido.put("desde", inicio.toString());
        medido.put("horas", Math.round(Duration.between(inicio, Instant.now()).toMinutes() / 6.0) / 10.0);
        medido.put("charlasEntregadas", numCharlas);
        medido.put("llamadasIA", t.llamadas());
        medido.put("imagenesGeneradas", t.imagenes());
        medido.put("tokensEntrada", t.tokensEntrada());
        medido.put("tokensSalida", t.tokensSalida());
        medido.put("porModelo", ContadorIA.porModelo());
        medido.put("segundosCpuServidor", cpu < 0 ? null : Math.round(cpu * 10) / 10.0);

        Map<String, Object> estimado = new LinkedHashMap<>();
        estimado.put("energiaWh", redondear(whIA + whServidor));
        estimado.put("energiaIAWh", redondear(whIA));
        estimado.put("energiaServidorWh", redondear(whServidor));
        estimado.put("carbonoGramosCO2e", redondear(gIA + gServidor));
        if (numCharlas > 0) {
            estimado.put("energiaPorCharlaWh", redondear((whIA + whServidor) / numCharlas));
            estimado.put("carbonoPorCharlaGramos", redondear((gIA + gServidor) / numCharlas));
            estimado.put("llamadasIAPorCharla", redondear((double) t.llamadas() / numCharlas));
        }

        Map<String, Object> supuestos = new LinkedHashMap<>();
        supuestos.put("whPorLlamadaTexto", whPorLlamada);
        supuestos.put("gco2PorLlamadaTexto", gco2PorLlamada);
        supuestos.put("fuenteLlamadaTexto", "Mediana publicada por Google para una consulta de texto a Gemini (agosto de 2025)");
        supuestos.put("whPorImagen", whPorImagen);
        supuestos.put("fuenteImagen", "Luccioni, Jernite y Strubell (2024), promedio de generación de imágenes");
        supuestos.put("wattsPorNucleo", wattsPorNucleo);
        supuestos.put("gco2PorKwhRed", gco2PorKwh);
        supuestos.put("advertencia", "Estimación de orden de magnitud: el consumo real de la IA depende del modelo y del centro de datos, que no se conocen.");

        Map<String, Object> salida = new LinkedHashMap<>();
        salida.put("medido", medido);
        salida.put("estimado", estimado);
        salida.put("supuestos", supuestos);
        return salida;
    }

    private static double redondear(double v) {
        return Math.round(v * 1000) / 1000.0;
    }
}
