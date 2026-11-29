// Watchdog.kt
import kotlin.concurrent.thread

/**
 * Watchdog de la conexión con el dron.
 * Si no llega telemetría durante más de timeoutMs, llama a onLost (una sola vez por pérdida).
 */
class Watchdog(private val timeoutMs: Long = 5000, private val onLost: () -> Unit) {
    @Volatile
    private var lastSignal: Long = System.currentTimeMillis()

    @Volatile
    private var alreadyWarned: Boolean = false

    /**
     * Se llama cada vez que llega telemetría: el dron sigue vivo.
     */
    fun feed() {
        // 1) Guardar el momento actual como última señal
        lastSignal = System.currentTimeMillis()
        // 2) Si se había perdido la conexión, indicar que ha vuelto
        if (alreadyWarned == true) {
            println("[WATCHDOG] Conexión recuperada")
            alreadyWarned = false
        }

    }

    /**
     * Arranca el hilo vigilante: comprueba cada segundo el tiempo sin señales.
     */
    fun start() {
        thread(isDaemon = true, name = "watchdog") {
            while (true) {
                // a) esperar 1 segundo
                Thread.sleep(1000)
                // b) calcular el tiempo desde la última señal
                val elapsed = System.currentTimeMillis() - lastSignal
                // c) si supera el timeout y todavía no se ha avisado:
                if (elapsed > timeoutMs && alreadyWarned == false) {
                    alreadyWarned = true
                    println("[WATCHDOG] ¡Conexión perdida!")
                    onLost();
                }
            }
        }
    }
}

fun main() {
    val watchdog = Watchdog(onLost = { println("→ Enviando 'land' al dron") })
    watchdog.start()

    println("Dron vivo (3 s)...")
    repeat(30) {
        watchdog.feed()
        Thread.sleep(100)
    }

    println("Silencio (7 s)...")
    Thread.sleep(7000)

    watchdog.feed()
}