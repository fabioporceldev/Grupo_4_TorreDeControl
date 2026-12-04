# GRUPO_4_TorreDeControl — Guion de la exposición oral

Tarjeta de Trello: **T9 – Preparar la exposición oral**

Duración orientativa: 10–12 minutos + preguntas. Los tres deben poder responder a **cualquier** pregunta, no solo a las de su parte.

---

## 1. Reparto

| Parte | Quién | Qué explica | Tiempo |
|---|---|---|---|
| 1 | Alberto | El problema, por qué una cola de prioridad provoca inanición y el diseño de `GestorPistas` (cerrojo, `Condition`, colas) | 4 min |
| 2 | Iván | Algoritmo de turno y anti-inanición, evento meteorológico, por qué no hay interbloqueo e interrupciones | 4 min |
| 3 | Fabio | Ejecución en directo, lectura de la salida y de las métricas, y trabajo con Trello, Git, ramas y pull requests | 3 min |

---

## 2. Guion

### Parte 1 — El problema y el diseño (Alberto)

1. **El enunciado:** 2 pistas, 12 aviones (hilos), maniobras de 3 s y 3 prioridades: emergencia, aterrizaje y despegue.
2. **El problema central es la inanición.** Con una `PriorityBlockingQueue`, un despegue solo sale si no queda ningún aterrizaje. Si siguen llegando aterrizajes, no sale nunca, aunque las pistas se liberen.
3. **Las 4 clases**, una por elemento del enunciado: `TorreDeControl` (main), `GestorPistas` (torre y recurso compartido), `Avion` (hilo) y `GestorMeteo` (hilo). Enseñar el diagrama de clases.
4. **El recurso compartido es `GestorPistas`.** Todo su estado (pistas, colas, contador) se protege con **un único `ReentrantLock(true)`**. El `true` lo hace justo: los hilos entran por orden de llegada.
5. **La sala de espera es `Condition cambioEstado`.** Quien no puede entrar hace `await()`: suelta el cerrojo y duerme sin gastar CPU. Cada cambio hace `signalAll()` y todos vuelven a comprobar si les toca.

### Parte 2 — Las reglas (Iván)

1. **`siguienteEnTurno()`:** primero las emergencias; si van 3 aterrizajes seguidos y hay un despegue esperando, el despegue; si no, aterrizaje normal; si no, despegue.
2. **El contador:** cada aterrizaje suma 1 y cada despegue lo pone a 0.
3. **Decisión de diseño:** una emergencia nunca espera por la regla. Por eso a veces la salida dice "tras 4 aterrizajes consecutivos".
4. **Meteo:** a los 10 s solo pone `pista2Cerrada = true`. El avión que ya está en la Pista 2 termina; no se asigna a nadie más. A los 8 s la reabre y hace `signalAll()`.
5. **No hay interbloqueo** porque solo hay un cerrojo, nadie duerme con el cerrojo cogido, la Pista 1 nunca se cierra y el meteo no compite por pistas.
6. **Interrupciones:** el avión interrumpido sale de su cola; `liberarPista()` va en un `finally`; el meteo reabre la pista en su `finally`.

### Parte 3 — Demostración y metodología (Fabio)

1. **Ejecutar** `TorreDeControl` en IntelliJ y señalar en la salida:
   - `[ALERTA]`: una emergencia que pasa por delante.
   - `[ANTI-INANICIÓN]`: un despegue adelantado tras 3 aterrizajes.
   - `[METEO]`: entre el cierre y la reapertura solo se usa la Pista 1.
   - `[MÉTRICAS]`: esperas por tipo y uso de pistas.
2. **Métricas** (apartado 8 de la memoria): con la regla, los despegues esperan un 19 % menos de media (de 10,1 s a 8,2 s).
3. **Metodología:** tablero de Trello con una captura al final de cada día, commits con formato `tipo: descripción`, una rama por tarjeta y pull requests revisados por otro compañero.

---

## 3. Preguntas probables y respuesta corta

| Pregunta | Respuesta |
|---|---|
| ¿Por qué `while` y no `if` antes de `await()`? | Al despertar, otro hilo puede haber entrado antes o puede no ser tu turno. Hay que volver a comprobar la condición. |
| ¿Por qué `signalAll()` y no `signal()`? | Todos esperan en la misma `Condition` pero con condiciones distintas (turno y pista). Con `signal()` podría despertar a uno al que no le toca y quedarse todo parado. |
| ¿Por qué no `PriorityBlockingQueue`? | Ordena por prioridad fija y provoca justo la inanición que hay que evitar. |
| ¿Por qué no `Semaphore(2)`? | Controla el aforo, pero no dice **qué** pista está libre ni permite cerrar una en concreto. |
| ¿Qué hace el `true` de `ReentrantLock(true)`? | Lo hace justo (*fair*): el cerrojo se concede por orden de llegada. |
| ¿Hay espera activa? | No. `await()` duerme el hilo y no consume CPU. |
| ¿Por qué el `sleep(3000)` va fuera del cerrojo? | Si se hiciera dentro, nadie más podría entrar en la torre durante 3 s y la segunda pista nunca se usaría a la vez. |
| ¿Puede haber deadlock? | No: un solo cerrojo, nadie duerme con él cogido y la Pista 1 nunca se cierra. |
| ¿Por qué "tras 4 aterrizajes"? | La regla ya tocaba, pero llegó una emergencia, que siempre pasa primero. |
| ¿Qué pasa si se interrumpe un avión? | Sale de su cola, se hace `signalAll()` y, si estaba en pista, el `finally` la libera. |
| ¿Por qué `log()` es `synchronized`? | Para que las líneas de dos hilos no se mezclen en la consola. |
| ¿Qué estados de hilo aparecen? | `RUNNABLE`, `TIMED_WAITING` (en los `sleep`) y `WAITING` (en `await()`). |

---

## 4. Modificaciones de código que pueden pedir en directo

| Petición | Dónde | Qué cambiar |
|---|---|---|
| Que la regla salte tras 2 aterrizajes | `GestorPistas` | `MAX_ATERRIZAJES_SEGUIDOS = 2` |
| Más o menos aviones | `TorreDeControl` | `NUM_EMERGENCIAS`, `NUM_ATERRIZAJES`, `NUM_DESPEGUES` |
| Maniobras más cortas | `Avion` | `DURACION_MANIOBRA_MS = 1000` |
| Cambiar cuándo y cuánto cierra el meteo | `GestorMeteo` | `INICIO_MS` y `DURACION_CIERRE_MS` |
| Añadir una tercera pista | `GestorPistas` | `NUM_PISTAS = 3` y, en `pistaLibre()`, comprobar también `!pistaOcupada[2]` antes del `return -1` |
| Quitar la equidad del cerrojo | `GestorPistas` | `new ReentrantLock()` (sin `true`). Funciona, pero pierde la equidad explícita |
| Demostrar la inanición | `GestorPistas` | `MAX_ATERRIZAJES_SEGUIDOS = 1000`: los despegues salen todos al final |
| Que el meteo cierre la Pista 1 | `GestorPistas` | Cambiar `pista2Cerrada` para que bloquee el índice 0 en `pistaLibre()`. La Pista 2 pasa a ser la que nunca cierra, así que tampoco hay interbloqueo |

**Consejo:** antes de la exposición, que cada uno haga al menos dos de estas modificaciones en su ordenador, la ejecute y la deshaga.
