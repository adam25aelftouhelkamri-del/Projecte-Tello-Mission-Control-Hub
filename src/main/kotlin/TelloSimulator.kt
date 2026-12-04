// TelloSimulator.kt
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import kotlin.concurrent.thread

/**
 * Simulador UDP del dron Tello.
 * v4: valida las órdenes según el SDK 2.0, mantiene el estado del dron
 *     (vuelo, altura, batería) y envía telemetría al puerto 8890 cada 100 ms.
 */

/**
 * Estado simulado del dron.
 * Las propiedades son @Volatile porque las escribe el hilo principal
 * y las lee el hilo de telemetría.
 */
class DroneState {
    @Volatile var flying: Boolean = false   // ¿está volando?
    @Volatile var height: Int = 0           // altura en cm
    @Volatile var battery: Int = 100        // batería en %
}

// Un único dron para todo el simulador
val drone = DroneState()

fun main() {
    // 1) Abrir el socket UDP en el puerto 8889
    val socket = DatagramSocket(8889)
    println("[SIM] Simulador Tello escuchando en el puerto 8889...")

    // 2) Arrancar el hilo de telemetría antes del bucle de órdenes
    startTelemetrySender()

    while (true) {
        // 3) Preparar un paquete vacío y esperar un mensaje
        val buffer = ByteArray(1024)
        val packet = DatagramPacket(buffer, buffer.size)
        socket.receive(packet)

        // 4) Convertir los bytes recibidos en texto
        val command = String(packet.data, 0, packet.length).trim()
        println("[SIM] Recibido: $command")

        // 5) Calcular la respuesta según la orden
        val answer = handleCommand(command)
        println("[SIM] Respuesta: $answer")

        // 6) Responder al remitente (misma IP y mismo puerto)
        val reply = answer.toByteArray()
        val response = DatagramPacket(reply, reply.size, packet.address, packet.port)
        socket.send(response)
    }
}

/**
 * Decide la respuesta del dron para una orden, según las reglas del SDK 2.0,
 * y actualiza el estado del dron.
 * Devuelve "ok" si la orden es válida, "error" si no, o un valor para las órdenes de lectura.
 */
fun handleCommand(command: String): String {
    // 1) Separar el nombre de la orden y su valor (ej. "up 50" -> "up" y "50")
    val parts = command.split(" ")
    val name = parts[0]
    val valueText = parts.getOrNull(1)

    // 2) Convertir el valor a número (puede ser null)
    val value = valueText?.toIntOrNull()

    // 3) Decidir la respuesta según el nombre de la orden
    return when (name) {
        "command", "stop" -> "ok"

        "takeoff" -> if (!drone.flying) {
            drone.flying = true
            drone.height = 80
            "ok"
        } else "error"

        "land" -> if (drone.flying) {
            drone.flying = false
            drone.height = 0
            "ok"
        } else "error"

        // La parada de emergencia funciona siempre
        "emergency" -> {
            drone.flying = false
            drone.height = 0
            "ok"
        }

        "up" -> if (drone.flying && value != null && value in 20..500) {
            drone.height += value
            drone.battery -= 1
            "ok"
        } else "error"

        // No puede quedar por debajo del suelo
        "down" -> if (drone.flying && value != null && value in 20..500
            && drone.height - value >= 0
        ) {
            drone.height -= value
            drone.battery -= 1
            "ok"
        } else "error"

        "left", "right", "forward", "back" -> if (drone.flying && value != null && value in 20..500) {
            drone.battery -= 1
            "ok"
        } else "error"

        "cw", "ccw" -> if (drone.flying && value != null && value in 1..360) {
            drone.battery -= 1
            "ok"
        } else "error"

        // flip recibe una letra, no un número
        "flip" -> if (drone.flying && valueText in listOf("l", "r", "f", "b")) {
            drone.battery -= 1
            "ok"
        } else "error"

        // Orden de lectura: devuelve el valor, como el Tello real
        "battery?" -> "${drone.battery}"

        // Denegar por defecto: cualquier otra orden es un error
        else -> "error"
    }
}

/**
 * Construye una línea de telemetría con el formato del SDK 2.0,
 * usando el estado actual del dron.
 */
fun buildTelemetryLine(): String {
    return "pitch:0;roll:0;yaw:0;" +
            "vgx:0;vgy:0;vgz:0;" +
            "templ:60;temph:63;" +
            "tof:${drone.height};h:${drone.height};bat:${drone.battery};" +
            "baro:0.00;time:0;agx:0.00;agy:0.00;agz:0.00;\r\n"
}

/**
 * Arranca un hilo daemon que envía la telemetría a 127.0.0.1:8890 cada 100 ms.
 */
fun startTelemetrySender() {
    thread(isDaemon = true, name = "telemetria") {
        val telemetrySocket = DatagramSocket()
        val serverAddress = InetAddress.getByName("127.0.0.1")

        while (true) {
            val line = buildTelemetryLine()
            val lineBytes = line.toByteArray()
            val packet = DatagramPacket(lineBytes, lineBytes.size, serverAddress, 8890)
            telemetrySocket.send(packet)
            Thread.sleep(100)
        }
    }
}