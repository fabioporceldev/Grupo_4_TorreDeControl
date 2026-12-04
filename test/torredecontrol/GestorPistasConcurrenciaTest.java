package torrecontrol;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Pruebas de concurrencia de la Torre de Control.
 *
 * <h2>Cómo funcionan</h2>
 * <ul>
 *   <li><b>Tiempos reducidos</b>: los aviones y el meteo aceptan sus tiempos por
 *       constructor, así que una simulación que en real dura ~25 s aquí dura una
 *       fracción de segundo y se puede repetir cientos de veces.</li>
 *   <li><b>Se comprueba el log</b>: {@link GestorPistas#log} escribe todos los
 *       eventos de pista <i>dentro</i> de la sección crítica, por lo que el orden de
 *       las líneas es el orden real de los eventos. Cada test captura
 *       {@code System.out} y analiza esas líneas.</li>
 *   <li><b>Sin {@code sleep} a ciegas</b>: para saber que un avión ya está esperando
 *       o ya está en pista, el test espera a que aparezca su línea en el log.</li>
 * </ul>
 *
 * <b>No ejecutar estos tests en paralelo</b>: capturan {@code System.out}, que es global.
 */
class GestorPistasConcurrenciaTest {

    /** Los tiempos reales (3 s de maniobra, meteo a los 10 s...) se multiplican por esto. */
    private static final double ESCALA = 0.01;
    /** Si una simulación tarda más que esto, se considera bloqueada (deadlock). */
    private static final Duration LIMITE_SIMULACION = Duration.ofSeconds(60);
    /** Tiempo máximo que un test espera a que ocurra algo concreto (p. ej. que un avión entre en pista). */
    private static final long ESPERA_MAX_MS = 5_000;
    /** Maniobra "eterna" para mantener una pista ocupada; el test la corta con {@code interrupt()}. */
    private static final long MANIOBRA_LARGA_MS = 10_000;

    /** Línea de un avión que entra en pista: {@code [PISTA 1] Avión #6 (Despegue) DESPEGANDO en Pista 1.} */
    private static final Pattern ENTRA = Pattern.compile(
            "\\[PISTA (\\d)\\] Avión #(\\d+) \\(.*\\) (?:ATERRIZANDO|DESPEGANDO) en Pista \\1\\.");
    /** Línea de un avión que libera la pista: {@code [PISTA 1] Avión #6 ha despegado. Pista 1 libre.} */
    private static final Pattern SALE = Pattern.compile(
            "\\[PISTA (\\d)\\] Avión #(\\d+) ha (?:aterrizado|despegado)\\. Pista \\1 libre\\.");

    private PrintStream salidaOriginal;
    private ByteArrayOutputStream consola;
    /** Todos los hilos que lanza el test (aviones y meteo), para limpiarlos al terminar. */
    private final List<Thread> hilos = new CopyOnWriteArrayList<>();

    // ------------------------------------------------------------------
    // Preparación y limpieza
    // ------------------------------------------------------------------

    @BeforeEach
    void capturarConsola() {
        salidaOriginal = System.out;
        consola = new ByteArrayOutputStream();
        System.setOut(new PrintStream(consola, true, StandardCharsets.UTF_8));
    }

    /**
     * Interrumpe cualquier hilo que siga vivo (así un test que falla no deja hilos
     * escribiendo en la consola del siguiente) y restaura {@code System.out}.
     */
    @AfterEach
    void limpiar() throws InterruptedException {
        for (Thread hilo : hilos) {
            hilo.interrupt();
        }
        for (Thread hilo : hilos) {
            hilo.join(2_000);
        }
        System.setOut(salidaOriginal);
    }

    // ------------------------------------------------------------------
    // 1) Exclusión mutua + 3) Repetición masiva
    // ------------------------------------------------------------------

    /**
     * Ejecuta 100 veces seguidas la simulación completa (12 aviones + meteo). En cada
     * ejecución comprueba en el log que nunca hay dos aviones en la misma pista, que
     * la Pista 2 no se asigna mientras está cerrada y que los 12 aviones operan.
     * Los fallos de concurrencia son intermitentes: una sola ejecución buena no prueba nada.
     */
    @RepeatedTest(100)
    void exclusionMutua_enSimulacionesCompletasRepetidas() {
        GestorPistas torre = new GestorPistas();

        assertTimeoutPreemptively(LIMITE_SIMULACION, () -> {
            simularComoElMain(torre, ESCALA, 2, 5, 5, new Random());
        });

        List<Integer> entradas = verificarExclusionMutua(salida());
        assertEquals(12, entradas.size(), () -> "Deben operar los 12 aviones:\n" + salida());
        assertEquals(12, new HashSet<>(entradas).size(), () -> "Ningún avión debe operar dos veces:\n" + salida());
    }

    // ------------------------------------------------------------------
    // 2) Ausencia de deadlock
    // ------------------------------------------------------------------

    /**
     * Mucha más carga que la simulación normal (60 aviones llegando casi a la vez).
     * Si hay un interbloqueo, la simulación no termina y el test falla por tiempo.
     */
    @Test
    void sinDeadlock_conMuchosAvionesLaSimulacionTerminaAntesDelLimite() {
        GestorPistas torre = new GestorPistas();

        assertTimeoutPreemptively(LIMITE_SIMULACION, () -> {
            simularComoElMain(torre, 0.002, 6, 27, 27, new Random());
        });

        List<Integer> entradas = verificarExclusionMutua(salida());
        assertEquals(60, entradas.size(),
                () -> "Si falta algún avión es que se quedó bloqueado esperando:\n" + salida());
    }

    // ------------------------------------------------------------------
    // 4) Orden FIFO dentro de cada prioridad
    // ------------------------------------------------------------------

    /**
     * Con las dos pistas ocupadas, llegan 5 aviones del mismo tipo (uno a uno, esperando
     * a que cada uno quede en cola). Al liberarse las pistas deben entrar en el mismo
     * orden en que llegaron. Se prueba con los tres tipos: emergencia, aterrizaje y despegue.
     */
    @ParameterizedTest
    @EnumSource(Avion.Tipo.class)
    void fifo_dentroDeCadaPrioridadEntraPrimeroElQueLlegoAntes(Avion.Tipo tipo) throws InterruptedException {
        GestorPistas torre = new GestorPistas();

        Avion bloqueo1 = lanzarAvion(torre, 1, Avion.Tipo.DESPEGUE, MANIOBRA_LARGA_MS);
        esperarEntrada(1);
        Avion bloqueo2 = lanzarAvion(torre, 2, Avion.Tipo.DESPEGUE, MANIOBRA_LARGA_MS);
        esperarEntrada(2);

        for (int numero = 3; numero <= 7; numero++) {
            lanzarAvion(torre, numero, tipo, 5);
            esperarSolicitud(numero); // ya está en su cola: el siguiente llegará después
        }

        bloqueo1.interrupt(); // liberan las dos pistas
        bloqueo2.interrupt();
        esperarFinDeTodos();

        List<Integer> entradas = verificarExclusionMutua(salida());
        assertEquals(List.of(1, 2, 3, 4, 5, 6, 7), entradas,
                () -> "Los aviones de tipo " + tipo + " no entraron en orden de llegada:\n" + salida());
    }

    // ------------------------------------------------------------------
    // 5) Interrupciones
    // ------------------------------------------------------------------

    /**
     * Interrumpe a un avión que espera en {@code await()}. Debe salir de su cola; si no
     * lo hiciera, seguiría siendo el primero en turno y el avión #4, que está detrás,
     * no entraría nunca.
     */
    @Test
    void interrupcionEnEspera_elAvionSaleDeLaColaYLosDemasContinuan() throws InterruptedException {
        GestorPistas torre = new GestorPistas();

        Avion bloqueo1 = lanzarAvion(torre, 1, Avion.Tipo.DESPEGUE, MANIOBRA_LARGA_MS);
        esperarEntrada(1);
        Avion bloqueo2 = lanzarAvion(torre, 2, Avion.Tipo.DESPEGUE, MANIOBRA_LARGA_MS);
        esperarEntrada(2);
        Avion interrumpido = lanzarAvion(torre, 3, Avion.Tipo.ATERRIZAJE, 5);
        esperarSolicitud(3);
        lanzarAvion(torre, 4, Avion.Tipo.ATERRIZAJE, 5);
        esperarSolicitud(4);

        interrumpido.interrupt();
        esperarHasta("el avión #3 abandona la operación", () -> salida().contains("Avión #3 interrumpido"));

        bloqueo1.interrupt();
        bloqueo2.interrupt();
        esperarFinDeTodos(); // si #3 siguiera en la cola, #4 se quedaría esperando para siempre

        List<Integer> entradas = verificarExclusionMutua(salida());
        assertFalse(entradas.contains(3), () -> "El avión #3 fue interrumpido: no debe entrar en pista:\n" + salida());
        assertTrue(entradas.contains(4), () -> "El avión #4 debía poder operar tras salir #3 de la cola:\n" + salida());
    }

    /**
     * Interrumpe a un avión durante su maniobra. El {@code finally} debe liberar la
     * pista: el avión #3, que espera, entra en la Pista 1 mientras la Pista 2 sigue ocupada.
     */
    @Test
    void interrupcionEnManiobra_laPistaQuedaLibreYLosDemasContinuan() throws InterruptedException {
        GestorPistas torre = new GestorPistas();

        Avion enManiobra = lanzarAvion(torre, 1, Avion.Tipo.ATERRIZAJE, MANIOBRA_LARGA_MS); // Pista 1
        esperarEntrada(1);
        Avion otro = lanzarAvion(torre, 2, Avion.Tipo.DESPEGUE, MANIOBRA_LARGA_MS);         // Pista 2
        esperarEntrada(2);
        lanzarAvion(torre, 3, Avion.Tipo.ATERRIZAJE, 5);
        esperarSolicitud(3);

        enManiobra.interrupt();

        // #3 solo puede entrar si el finally de #1 liberó la Pista 1 (la Pista 2 sigue ocupada por #2).
        esperarEntrada(3);
        assertTrue(salida().contains("Avión #1 ha aterrizado. Pista 1 libre."),
                () -> "La pista debe liberarse aunque el avión sea interrumpido:\n" + salida());
        assertTrue(salida().contains("Avión #3 (Aterrizaje Normal) ATERRIZANDO en Pista 1."),
                () -> "#3 debía entrar en la Pista 1 recién liberada:\n" + salida());

        otro.interrupt();
        esperarFinDeTodos();
        verificarExclusionMutua(salida());
        assertTrue(salida().contains("Avión #1 interrumpido"), () -> "Falta el aviso de interrupción:\n" + salida());
    }

    // ------------------------------------------------------------------
    // 6) Meteo interrumpido
    // ------------------------------------------------------------------

    /**
     * Interrumpe al meteo con la Pista 2 cerrada. Su {@code finally} debe reabrirla:
     * el avión #2, que esperaba porque la Pista 1 estaba ocupada y la 2 cerrada, entra
     * en la Pista 2.
     */
    @Test
    void meteoInterrumpidoConLaPistaCerrada_laReabreEnElFinally() throws InterruptedException {
        GestorPistas torre = new GestorPistas();
        GestorMeteo meteo = new GestorMeteo(torre, 0, 60_000); // cierra ya y la mantendría cerrada 60 s
        arrancar(meteo);
        esperarHasta("la Pista 2 se cierra", () -> salida().contains("Pista 2 CERRADA"));

        Avion bloqueo = lanzarAvion(torre, 1, Avion.Tipo.DESPEGUE, MANIOBRA_LARGA_MS); // Pista 1
        esperarEntrada(1);
        lanzarAvion(torre, 2, Avion.Tipo.ATERRIZAJE, 5);
        esperarSolicitud(2);
        Thread.sleep(100);
        assertFalse(entroEnPista(2), () -> "Con la Pista 1 ocupada y la Pista 2 cerrada, #2 no puede entrar:\n" + salida());

        meteo.interrupt();
        esperarHasta("la Pista 2 se reabre", () -> salida().contains("Pista 2 REABIERTA"));
        esperarEntrada(2);
        assertTrue(salida().contains("Avión #2 (Aterrizaje Normal) ATERRIZANDO en Pista 2."),
                () -> "#2 debía entrar en la Pista 2 recién reabierta:\n" + salida());

        bloqueo.interrupt();
        esperarFinDeTodos();
        verificarExclusionMutua(salida());
    }

    /**
     * Interrumpe al meteo antes de que cierre nada: no debe cerrar ni "reabrir" la pista.
     */
    @Test
    void meteoInterrumpidoAntesDeCerrar_noTocaLaPista() throws InterruptedException {
        GestorPistas torre = new GestorPistas();
        GestorMeteo meteo = new GestorMeteo(torre, 60_000, 8_000);
        arrancar(meteo);
        esperarHasta("el meteo está esperando su turno", () -> meteo.getState() == Thread.State.TIMED_WAITING);

        meteo.interrupt();
        esperarFinDeTodos();

        assertFalse(salida().contains("CERRADA"), () -> "No debía cerrar la pista:\n" + salida());
        assertFalse(salida().contains("REABIERTA"), () -> "No debía reabrir una pista que no cerró:\n" + salida());
    }

    // ------------------------------------------------------------------
    // Escenarios
    // ------------------------------------------------------------------

    /**
     * Misma simulación que {@link TorreDeControl#main}, con los tiempos multiplicados
     * por {@code escala}: aviones barajados, emergencias que llegan más tarde, meteo
     * que cierra la Pista 2 y {@code join()} final.
     *
     * @return número de aviones simulados.
     */
    private int simularComoElMain(GestorPistas torre, double escala,
                                  int emergencias, int aterrizajes, int despegues,
                                  Random random) throws InterruptedException {
        List<Avion.Tipo> tipos = new ArrayList<>();
        for (int i = 0; i < emergencias; i++) tipos.add(Avion.Tipo.EMERGENCIA);
        for (int i = 0; i < aterrizajes; i++) tipos.add(Avion.Tipo.ATERRIZAJE);
        for (int i = 0; i < despegues; i++) tipos.add(Avion.Tipo.DESPEGUE);
        Collections.shuffle(tipos, random);

        GestorMeteo meteo = new GestorMeteo(torre,
                escalar(GestorMeteo.INICIO_MS, escala),
                escalar(GestorMeteo.DURACION_CIERRE_MS, escala));

        List<Avion> aviones = new ArrayList<>();
        for (int i = 0; i < tipos.size(); i++) {
            Avion.Tipo tipo = tipos.get(i);
            long retraso = (tipo == Avion.Tipo.EMERGENCIA)
                    ? 4_000 + random.nextInt(10_000)
                    : random.nextInt(6_000);
            aviones.add(new Avion(i + 1, tipo, escalar(retraso, escala),
                    escalar(Avion.DURACION_MANIOBRA_MS, escala), torre));
        }

        arrancar(meteo);
        for (Avion avion : aviones) {
            arrancar(avion);
        }
        for (Avion avion : aviones) {
            avion.join();
        }
        meteo.interrupt();
        meteo.join();
        return aviones.size();
    }

    private static long escalar(long milisegundos, double escala) {
        return Math.round(milisegundos * escala);
    }

    /** Lanza un avión que llega al instante y maniobra {@code maniobraMs}. */
    private Avion lanzarAvion(GestorPistas torre, int numero, Avion.Tipo tipo, long maniobraMs) {
        Avion avion = new Avion(numero, tipo, 0, maniobraMs, torre);
        arrancar(avion);
        return avion;
    }

    private void arrancar(Thread hilo) {
        hilo.setDaemon(true); // si un test se atasca, no impide que la JVM termine
        hilos.add(hilo);
        hilo.start();
    }

    // ------------------------------------------------------------------
    // Análisis del log
    // ------------------------------------------------------------------

    private String salida() {
        return consola.toString(StandardCharsets.UTF_8);
    }

    /**
     * Recorre el log en orden y falla si alguna pista tiene dos aviones a la vez, si un
     * avión libera una pista que no ocupaba, si se asigna la Pista 2 mientras está
     * cerrada o si alguna pista queda ocupada al terminar.
     *
     * @return los números de avión en el orden en que entraron en pista.
     */
    private static List<Integer> verificarExclusionMutua(String salida) {
        int[] ocupante = new int[3]; // índice 1 y 2 = pistas; 0 = libre
        boolean pista2Cerrada = false;
        List<Integer> ordenDeEntrada = new ArrayList<>();

        for (String linea : salida.split("\\R")) {
            if (linea.contains("Pista 2 CERRADA")) {
                pista2Cerrada = true;
            } else if (linea.contains("Pista 2 REABIERTA")) {
                pista2Cerrada = false;
            }

            Matcher entra = ENTRA.matcher(linea);
            if (entra.find()) {
                int pista = Integer.parseInt(entra.group(1));
                int avion = Integer.parseInt(entra.group(2));
                if (ocupante[pista] != 0) {
                    fail("Exclusión mutua rota: el avión #" + avion + " entra en la Pista " + pista
                            + " que ocupa el avión #" + ocupante[pista] + ".\n--- salida ---\n" + salida);
                }
                if (pista == 2 && pista2Cerrada) {
                    fail("El avión #" + avion + " entra en la Pista 2 mientras está cerrada.\n--- salida ---\n" + salida);
                }
                ocupante[pista] = avion;
                ordenDeEntrada.add(avion);
            }

            Matcher sale = SALE.matcher(linea);
            if (sale.find()) {
                int pista = Integer.parseInt(sale.group(1));
                int avion = Integer.parseInt(sale.group(2));
                if (ocupante[pista] != avion) {
                    fail("El avión #" + avion + " libera la Pista " + pista + " pero la ocupaba #" + ocupante[pista]
                            + ".\n--- salida ---\n" + salida);
                }
                ocupante[pista] = 0;
            }
        }

        for (int pista = 1; pista <= 2; pista++) {
            if (ocupante[pista] != 0) {
                fail("Al terminar, la Pista " + pista + " sigue ocupada por el avión #" + ocupante[pista]
                        + " (¿no se liberó?).\n--- salida ---\n" + salida);
            }
        }
        return ordenDeEntrada;
    }

    // ------------------------------------------------------------------
    // Esperas
    // ------------------------------------------------------------------

    private boolean entroEnPista(int avion) {
        return Pattern.compile("\\[PISTA \\d\\] Avión #" + avion + " \\(").matcher(salida()).find();
    }

    private void esperarEntrada(int avion) throws InterruptedException {
        esperarHasta("el avión #" + avion + " entra en pista", () -> entroEnPista(avion));
    }

    /** Un avión que no puede entrar escribe {@code [SOLICITUD] ... espera} justo antes de dormirse en la cola. */
    private void esperarSolicitud(int avion) throws InterruptedException {
        esperarHasta("el avión #" + avion + " queda esperando en la cola",
                () -> salida().contains("[SOLICITUD] Avión #" + avion + " ("));
    }

    private void esperarHasta(String descripcion, BooleanSupplier condicion) throws InterruptedException {
        long limite = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ESPERA_MAX_MS);
        while (!condicion.getAsBoolean()) {
            if (System.nanoTime() > limite) {
                fail("Se agotó la espera de " + ESPERA_MAX_MS + " ms: " + descripcion
                        + "\n--- salida ---\n" + salida());
            }
            Thread.sleep(2);
        }
    }

    /** Espera a que terminen todos los hilos del test; si alguno sigue vivo, está bloqueado. */
    private void esperarFinDeTodos() throws InterruptedException {
        for (Thread hilo : hilos) {
            hilo.join(ESPERA_MAX_MS);
            if (hilo.isAlive()) {
                fail("El hilo " + hilo.getName() + " no terminó en " + ESPERA_MAX_MS
                        + " ms (¿bloqueado?).\n--- salida ---\n" + salida());
            }
        }
    }
}
