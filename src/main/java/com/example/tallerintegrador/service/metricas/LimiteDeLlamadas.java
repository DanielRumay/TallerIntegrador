package com.example.tallerintegrador.service.metricas;

/**
 * Espacia las llamadas a los modelos de texto para no pasar un límite por minuto.
 *
 * PARA QUÉ. Con la capa gratuita de Gemini (15 llamadas por minuto por modelo) la generación del
 * banco se cae con errores 429 si no espera. El banco se genera en segundo plano, así que ir más
 * lento no le importa a nadie. Se respeta el límite con una sola clave: repartir la carga entre
 * varias claves para saltarlo va contra las condiciones de la API.
 *
 * CÓMO SE ACTIVA. Variable de entorno IA_LIMITE_RPM (o propiedad del sistema ia.limite-rpm) con
 * las llamadas por minuto, por ejemplo 14. Sin ella, o con 0, no espera nada: es lo normal con la
 * clave de pago. No cuenta los embeddings, que tienen su propio límite.
 */
public final class LimiteDeLlamadas {

    private LimiteDeLlamadas() {}

    private static final long INTERVALO_MS = intervalo(leerRpm());
    private static long siguienteTurno = 0;

    static int leerRpm() {
        String valor = System.getProperty("ia.limite-rpm", System.getenv("IA_LIMITE_RPM"));
        try {
            return valor == null || valor.isBlank() ? 0 : Math.max(0, Integer.parseInt(valor.trim()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static long intervalo(int rpm) {
        return rpm <= 0 ? 0 : (long) Math.ceil(60_000.0 / rpm);
    }

    public static boolean activo() {
        return INTERVALO_MS > 0;
    }

    /** Bloquea el hilo hasta su turno. Varios hilos a la vez se ordenan: cada uno toma el siguiente. */
    public static void esperarTurno() {
        if (INTERVALO_MS <= 0) return;
        long espera = reservar(System.currentTimeMillis(), INTERVALO_MS);
        if (espera <= 0) return;
        try {
            Thread.sleep(espera);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Reserva el siguiente turno y devuelve cuánto hay que esperar para llegar a él. */
    static synchronized long reservar(long ahora, long intervaloMs) {
        long turno = Math.max(ahora, siguienteTurno);
        siguienteTurno = turno + intervaloMs;
        return turno - ahora;
    }

    /** Solo para pruebas. */
    static synchronized void reiniciar() {
        siguienteTurno = 0;
    }
}
