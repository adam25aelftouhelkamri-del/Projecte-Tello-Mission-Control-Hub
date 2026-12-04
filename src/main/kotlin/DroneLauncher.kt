import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class DroneLauncher(
    private val droneIp: String = "192.168.10.1",
    private val dronePort: Int = 8889,
    private val probeTimeoutMs: Int = 1500,
    private val simulatorCommand: List<String> = listOf(
        "java", "-cp", System.getProperty("java.class.path"), "TelloSimulatorKt"
    )
) {
    enum class Mode { REAL_DRONE, SIMULATOR }

    private var simulatorProcess: Process? = null

    fun start(): Mode {
        return if (isRealDroneAvailable()) {
            println("[DroneLauncher] Dron real detectado en $droneIp (${Mode.REAL_DRONE})")
            Mode.REAL_DRONE
        } else {
            println("[DroneLauncher] Sin respuesta del dron real. Iniciando ${Mode.SIMULATOR}...")
            startSimulator()
            Mode.SIMULATOR
        }
    }

    private fun isRealDroneAvailable(): Boolean = try {
        DatagramSocket().use { socket ->
            socket.soTimeout = probeTimeoutMs
            val payload = "command".toByteArray()
            val address = InetAddress.getByName(droneIp)
            socket.send(DatagramPacket(payload, payload.size, address, dronePort))

            val buffer = ByteArray(256)
            val response = DatagramPacket(buffer, buffer.size)
            socket.receive(response)
            String(response.data, 0, response.length).trim().equals("ok", ignoreCase = true)
        }
    } catch (_: SocketTimeoutException) {
        false
    } catch (_: Exception) {
        false
    }

    private fun startSimulator() {
        val process = ProcessBuilder(simulatorCommand)
            .redirectErrorStream(true)
            .start()
        simulatorProcess = process
        println("[DroneLauncher] Simulador iniciado (PID: ${process.pid()})")

        thread(name = "sim-stdout-reader", isDaemon = true) {
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { println("[SIM] $it") }
            }
        }

        Runtime.getRuntime().addShutdownHook(Thread {
            stopSimulator()
        })
    }

    fun stopSimulator() {
        val process = simulatorProcess ?: return
        if (process.isAlive) {
            println("[DroneLauncher] Deteniendo simulador (PID: ${process.pid()})...")
            process.destroy()
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                process.destroyForcibly()
            }
            println("[DroneLauncher] Simulador detenido.")
        }
    }
}
