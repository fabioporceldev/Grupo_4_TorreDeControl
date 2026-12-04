package torrecontrol;

/**
 * Hilo que simula el evento meteorológico: a los {@value #INICIO_MS} ms de empezar
 * la simulación cierra la Pista 2 por viento cruzado durante
 * {@value #DURACION_CIERRE_MS} ms y después la reabre.
 *
 * <h2>Garantías thread-safe</h2>
 * El meteo no toca directamente ningún dato compartido: solo llama a
 * {@link GestorPistas#cerrarPista2()} y {@link GestorPistas#abrirPista2()}, que son
 * secciones críticas protegidas por el cerrojo de la torre. Sus esperas
 * ({@code sleep}) se hacen <b>fuera</b> de ese cerrojo, así que nunca bloquea a
 * los aviones ni compite por las pistas: no puede provocar un interbloqueo.
 *
 * <h2>Interrupciones</h2>
 * Si el hilo es interrumpido con la pista cerrada (por ejemplo, porque la
 * simulación termina antes), la Pista 2 se reabre en el {@code finally} para no
 * dejar el aeropuerto en un estado incoherente.
 *
 * @author Grupo 4 - Iván, Alberto y Fabio
 */
public class GestorMeteo extends Thread {

    /** Momento por defecto en que se cierra la Pista 2: 10 segundos. */
    public static final long INICIO_MS = 10_000;

    /** Tiempo por defecto que la Pista 2 permanece cerrada: 8 segundos. */
    public static final long DURACION_CIERRE_MS = 8_000;

    /** Gestor de pistas compartido sobre el que actúa. */
    private final GestorPistas torre;
    /** Milisegundos que espera antes de cerrar la Pista 2. */
    private final long inicioMs;
    /** Milisegundos que mantiene cerrada la Pista 2. */
    private final long duracionCierreMs;

    /**
     * Crea el hilo del meteo con los tiempos por defecto
     * ({@value #INICIO_MS} ms y {@value #DURACION_CIERRE_MS} ms).
     *
     * @param torre gestor de pistas compartido sobre el que actúa.
     */
    public GestorMeteo(GestorPistas torre) {
        this(torre, INICIO_MS, DURACION_CIERRE_MS);
    }

    /**
     * Crea el hilo del meteo indicando sus tiempos. Permite reducirlos (por
     * ejemplo, en las pruebas automáticas) sin cambiar el comportamiento del
     * simulador.
     *
     * @param torre            gestor de pistas compartido sobre el que actúa.
     * @param inicioMs         milisegundos que espera antes de cerrar la Pista 2.
     * @param duracionCierreMs milisegundos que la Pista 2 permanece cerrada.
     */
    public GestorMeteo(GestorPistas torre, long inicioMs, long duracionCierreMs) {
        super("GestorMeteo");
        this.torre = torre;
        this.inicioMs = inicioMs;
        this.duracionCierreMs = duracionCierreMs;
    }

    /**
     * Cuerpo del hilo: esperar {@code inicioMs}, cerrar la Pista 2, esperar
     * {@code duracionCierreMs} y reabrirla (por defecto, 10 s y 8 s).
     */
    @Override
    public void run() {
        boolean pistaCerrada = false;
        try {
            Thread.sleep(inicioMs);
            torre.cerrarPista2();
            pistaCerrada = true;
            Thread.sleep(duracionCierreMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (pistaCerrada) {
                torre.abrirPista2();
            }
        }
    }
}
