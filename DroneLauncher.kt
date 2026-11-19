import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Comprueba si el dron real responde; si no, arranca el simulador UDP
 * y garantiza su cierre limpio al apagar la JVM.
 */
class DroneLauncher(
    private val droneIp: String = "192.168.10.1",
    private val dronePort: Int = 8889,
    private val probeTimeoutMs: Int = 1500,
    private val simulatorCommand: List<String>,
    private val simulatorWorkDir: File? = null,
    private val shutdownGraceMs: Long = 3000
) : AutoCloseable {

    enum class Mode { REAL_DRONE, SIMULATOR }

    @Volatile private var simulator: Process? = null
    private val closed = AtomicBoolean(false)
    private val shutdownHook = Thread({ close() }, "drone-sim-shutdown")

    // 1) Conexión de prueba con timeout corto
    fun probeRealDrone(): Boolean = try {
        DatagramSocket().use { socket ->
            socket.soTimeout = probeTimeoutMs
            val address = InetAddress.getByName(droneIp)
            val payload = "command".toByteArray()
            socket.send(DatagramPacket(payload, payload.size, address, dronePort))
            val buffer = ByteArray(1024)
            val response = DatagramPacket(buffer, buffer.size)
            socket.receive(response)
            val text = String(response.data, 0, response.length).trim()
            log("Respuesta del dron: '$text'")
            text.equals("ok", ignoreCase = true)
        }
    } catch (e: SocketTimeoutException) {
        log("Sin respuesta de $droneIp:$dronePort en ${probeTimeoutMs} ms")
        false
    } catch (e: Exception) {
        log("Error conectando con el dron: ${e.message}")
        false
    }

    fun start(): Mode {
        if (probeRealDrone()) {
            log("Dron real detectado en $droneIp")
            return Mode.REAL_DRONE
        }
        startSimulator()
        return Mode.SIMULATOR
    }

    // 2) Arranque del simulador con captura de stdout/stderr
    private fun startSimulator() {
        log("Arrancando simulador: ${simulatorCommand.joinToString(" ")}")
        val process = ProcessBuilder(simulatorCommand)
            .apply { simulatorWorkDir?.let { directory(it) } }
            .redirectErrorStream(true) // stderr -> stdout: un único flujo que drenar
            .start()
        simulator = process

        // 3) Shutdown hook para cerrar el hijo al apagar la JVM
        Runtime.getRuntime().addShutdownHook(shutdownHook)

        // Drenar stdout en un hilo daemon para que el buffer del pipe nunca se llene
        thread(name = "drone-sim-stdout", isDaemon = true) {
            try {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { log("[SIM] $it") }
                }
            } catch (_: Exception) {
                // El flujo se cierra cuando el proceso termina
            }
        }

        // Recoger el código de salida en cuanto termine (evita procesos zombi)
        process.onExit().thenAccept { log("Simulador terminado (exit=${it.exitValue()})") }
    }

    /** Stdin del simulador, por si hay que enviarle órdenes. */
    fun simulatorStdin() = simulator?.outputStream

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            Runtime.getRuntime().removeShutdownHook(shutdownHook)
        } catch (_: IllegalStateException) {
            // Ya estamos dentro del apagado de la JVM
        } catch (_: IllegalArgumentException) {
            // El hook no llegó a registrarse
        }

        val process = simulator ?: return
        if (!process.isAlive) return
        log("Cerrando simulador (pid=${process.pid()})...")

        runCatching { process.outputStream.close() }
        val children = process.descendants().toList()
        process.destroy() // SIGTERM
        if (!process.waitFor(shutdownGraceMs, TimeUnit.MILLISECONDS)) {
            log("No ha terminado en ${shutdownGraceMs} ms, forzando cierre")
            process.destroyForcibly() // SIGKILL
            process.waitFor(1, TimeUnit.SECONDS)
        }
        children.filter { it.isAlive }.forEach { it.destroyForcibly() }
        runCatching { process.inputStream.close() }
        log("Simulador cerrado")
    }

    private fun log(msg: String) = println("[DroneLauncher] $msg")
}

fun main(args: Array<String>) {
    val simCommand = if (args.isNotEmpty()) args.toList() else listOf("./drone-simulator")

    val launcher = DroneLauncher(simulatorCommand = simCommand)
    when (launcher.start()) {
        DroneLauncher.Mode.REAL_DRONE -> println("Usando dron real")
        DroneLauncher.Mode.SIMULATOR -> println("Usando simulador UDP")
    }

    // Aquí arrancaría el servidor. Ctrl+C (SIGINT) o SIGTERM disparan el shutdown hook.
    Thread.currentThread().join()
}
