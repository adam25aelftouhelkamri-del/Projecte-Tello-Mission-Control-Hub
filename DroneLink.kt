// DroneLink.kt
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import kotlin.concurrent.thread

/**
 * Enlace UDP entre el servidor y el dron (real o simulado).
 * - Envía órdenes al puerto 8889 y espera la respuesta.
 * - Escucha la telemetría en el puerto 8890.
 */
class DroneLink(private val droneIp: String) {
    // Socket para órdenes (sin puerto fijo)
    private val socket = DatagramSocket()

    // Dirección del dron (a partir de la IP)
    private val droneAddress = InetAddress.getByName(droneIp)

    init {
        // Esperar como máximo 7 s la respuesta del dron
        socket.soTimeout = 7000
    }

    /**
     * Envía una orden al dron y espera su respuesta.
     * Solo una orden a la vez (@Synchronized).
     * Devuelve la respuesta del dron, o "timeout" si no responde.
     */
    @Synchronized
    fun sendCommand(command: String): String {
        // 1) Convertir la orden en bytes y enviarla a la IP del dron, puerto 8889
        val byteCommand = command.toByteArray()
        val packet = DatagramPacket(byteCommand, byteCommand.size, droneAddress, 8889)
        socket.send(packet)

        // 2) Preparar un paquete vacío y esperar la respuesta (try/catch para el timeout)
        val buffer = ByteArray(1024)
        val packetReceive = DatagramPacket(buffer, buffer.size)
        return try {
            socket.receive(packetReceive)
            String(packetReceive.data, 0, packetReceive.length).trim()
        } catch (e: SocketTimeoutException) {
            "timeout"
        }
    }

    /**
     * Arranca un hilo daemon que escucha la telemetría en el puerto 8890
     * y llama a onLine con cada línea recibida.
     */
    fun startTelemetryListener(onLine: (String) -> Unit) {
        thread(isDaemon = true, name = "telemetria") {
            val telemetrySocket = DatagramSocket(8890)
            while (true) {
                val buffer = ByteArray(1024)
                val packetReceive = DatagramPacket(buffer, buffer.size)
                telemetrySocket.receive(packetReceive)
                val line = String(packetReceive.data, 0, packetReceive.length).trim()
                onLine(line)
            }
        }
    }
}

fun main() {
    // Prueba con el simulador (ejecutar TelloSimulator.kt antes)
    val link = DroneLink("127.0.0.1")

    // Escuchar la telemetría e imprimir cada línea
    link.startTelemetryListener { line -> println("TELEMETRÍA: $line") }

    // Enviar órdenes e imprimir cada respuesta
    println(link.sendCommand("command"))
    println(link.sendCommand("takeoff"))
    println(link.sendCommand("up 50"))
    println(link.sendCommand("battery?"))
    println(link.sendCommand("land"))

    // Esperar 1 s para recibir algunas líneas de telemetría
    Thread.sleep(1000)
}
