package com.example.tallerintegrador.service.analitica;

import com.example.tallerintegrador.entidades.postgres.DominioConceptoAlumno;

import java.text.Normalizer;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Un solo criterio para decir cuánto logró un alumno en un concepto, en toda la aplicación.
 *
 * POR QUÉ. Antes había cuatro definiciones de "dominado": el mapa aceptaba 75 % en cualquier
 * nivel de Bloom, de modo que tres aciertos en Comprender bastaban para pintar el tema de verde.
 * Aquí el logro exige evidencia en niveles que piden usar la idea, en más de un día, y caduca si
 * no se vuelve a confirmar. En los dominios de TIMSS (ver DominioCognitivo): el logro esperado
 * exige Aplicar y el destacado, Razonar; Conocer solo no alcanza. Los niveles siguen la lógica de logro del currículo peruano (en
 * inicio, en proceso, logro esperado, logro destacado), pero son una estimación del sistema, no
 * una calificación oficial.
 */
public final class NivelDeLogro {

    private NivelDeLogro() {}

    public enum Logro { SIN_DATOS, INICIO, PROCESO, PARA_REPASAR, ESPERADO, DESTACADO }

    /** Con menos respuestas que estas, un acierto suelto podría ser suerte. */
    public static final int OBSERVACIONES_MINIMAS = 3;
    static final double UMBRAL_ESPERADO = 0.80;
    static final double UMBRAL_DESTACADO = 0.85;
    static final double UMBRAL_PROCESO = 0.50;
    /** Respuestas mínimas en el nivel de Bloom que sostiene el logro. */
    static final int OBSERVACIONES_EN_NIVEL = 2;
    /** Días distintos con evidencia: un logro de una sola sesión puede ser memoria de corto plazo. */
    static final int DIAS_MINIMOS = 2;
    /** Sin evidencia nueva durante este plazo, un logro pasa a "para repasar". */
    static final int DIAS_DE_VIGENCIA = 21;

    static final int APLICAR = 3, ANALIZAR = 4;

    public record Evaluacion(Logro logro, int observaciones, String nivelBloomMaximo, int diasConEvidencia,
                             LocalDateTime ultimaEvidencia, double probabilidad) {

        /** El nivel más alto con evidencia, en los dominios de TIMSS: Conocer, Aplicar o Razonar. */
        public String dominioMaximo() {
            var d = com.example.tallerintegrador.service.ia.DominioCognitivo.de(nivelBloomMaximo);
            return d == null ? null : d.nombre();
        }

        public boolean alcanzado() {
            return logro == Logro.ESPERADO || logro == Logro.DESTACADO;
        }

        /** Los valores que ya usaban las pantallas, para no romperlas. */
        public String nivelLegado() {
            return switch (logro) {
                case SIN_DATOS -> "DATOS_INSUFICIENTES";
                case ESPERADO, DESTACADO -> "DOMINADO";
                case PROCESO, PARA_REPASAR -> "EN_PROGRESO";
                case INICIO -> "DEBIL";
            };
        }
    }

    public static Evaluacion evaluar(List<DominioConceptoAlumno> filas, LocalDateTime ahora) {
        int observaciones = filas.stream().mapToInt(DominioConceptoAlumno::getObservaciones).sum();
        double probabilidad = observaciones == 0 ? 0
                : filas.stream().mapToDouble(f -> f.getProbabilidadDominio() * f.getObservaciones()).sum() / observaciones;
        int dias = filas.stream().mapToInt(NivelDeLogro::dias).max().orElse(0);
        LocalDateTime ultima = filas.stream().map(DominioConceptoAlumno::getFechaActualizacion)
                .filter(Objects::nonNull).max(Comparator.naturalOrder()).orElse(null);
        String maximo = filas.stream().filter(f -> f.getObservaciones() > 0)
                .max(Comparator.comparingInt(f -> orden(f.getNivelBloom())))
                .map(DominioConceptoAlumno::getNivelBloom).orElse(null);

        Logro logro;
        if (observaciones < OBSERVACIONES_MINIMAS) {
            logro = Logro.SIN_DATOS;
        } else {
            boolean esperado = dias >= DIAS_MINIMOS && filas.stream().anyMatch(f -> orden(f.getNivelBloom()) >= APLICAR
                    && f.getObservaciones() >= OBSERVACIONES_EN_NIVEL && f.getProbabilidadDominio() >= UMBRAL_ESPERADO);
            boolean destacado = esperado && filas.stream().anyMatch(f -> orden(f.getNivelBloom()) >= ANALIZAR
                    && f.getObservaciones() >= OBSERVACIONES_EN_NIVEL && f.getProbabilidadDominio() >= UMBRAL_DESTACADO);
            boolean proceso = filas.stream().anyMatch(f -> f.getProbabilidadDominio() >= UMBRAL_PROCESO);
            boolean vencido = ultima != null && ultima.isBefore(ahora.minusDays(DIAS_DE_VIGENCIA));
            logro = destacado ? Logro.DESTACADO : esperado ? Logro.ESPERADO : proceso ? Logro.PROCESO : Logro.INICIO;
            if (vencido && (logro == Logro.ESPERADO || logro == Logro.DESTACADO)) logro = Logro.PARA_REPASAR;
        }
        return new Evaluacion(logro, observaciones, maximo, dias, ultima, Math.round(probabilidad * 1000.0) / 1000.0);
    }

    /** Las filas anteriores a este cambio no traen días: cuentan como uno si tienen respuestas. */
    private static int dias(DominioConceptoAlumno f) {
        if (f.getDiasConEvidencia() != null) return f.getDiasConEvidencia();
        return f.getObservaciones() > 0 ? 1 : 0;
    }

    /** Recordar 1 … Crear 6; 0 si no se reconoce. Acepta mayúsculas, tildes y los nombres en inglés. */
    public static int orden(String nivelBloom) {
        if (nivelBloom == null) return 0;
        String n = Normalizer.normalize(nivelBloom, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
        if (n.startsWith("record") || n.startsWith("remember")) return 1;
        if (n.startsWith("compren") || n.startsWith("understand")) return 2;
        if (n.startsWith("aplic") || n.startsWith("apply")) return 3;
        if (n.startsWith("anali") || n.startsWith("analy")) return 4;
        if (n.startsWith("evalu")) return 5;
        if (n.startsWith("cre")) return 6;
        return 0;
    }
}
