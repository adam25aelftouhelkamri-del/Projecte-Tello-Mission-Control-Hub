// TelloSimulator.kt
import java.net.DatagramPacket
import java.net.DatagramSocket


/**
 * Simulador UDP del dron Tello.
 * v3: valida las órdenes según el SDK 2.0 y mantiene el estado del dron
 *     (vuelo, altura, batería).
 */
class DroneState {
    var flying: Boolean = false
    var height: Int = 0;
    var battery: Int = 100;
}

val drone = DroneState()

fun main() {
    // 1) Abrir el socket UDP en el puerto 8889
    val socket = DatagramSocket(8889)
    println("[SIM] Simulador Tello escuchando en el puerto 8889...")

    while (true) {
        // 2) Preparar un paquete vacío y esperar un mensaje
        val buffer = ByteArray(1024)
        val packet = DatagramPacket(buffer, buffer.size)
        socket.receive(packet)   // ⏸ WAITS here until a message arrives
        // 3) Convertir los bytes recibidos en texto (y limpiar con trim)
        val command = String(packet.data, 0, packet.length).trim();
        // 4) Mostrar la orden recibida
        println("[SIM] Recibido: $command")

        // NUEVO: calcular la respuesta según la orden
        val answer = handleCommand(command);

        // NUEVO: mostrar la respuesta en el log
        println("[SIM] Respond: $answer")

        // 5) Responder "ok" al remitente (misma IP y mismo puerto)
        val reply = answer.toByteArray()
        val response = DatagramPacket(reply, reply.size, packet.address, packet.port)
        socket.send(response);


    }
}

/**
 * Decide la respuesta del dron para una orden, según las reglas del SDK 2.0.
 * Devuelve "ok" si la orden es válida y "error" si no.
 */
fun handleCommand(command: String): String {

    // 1) Separar el nombre de la orden y su valor (ej. "up 50" -> "up" y "50")
    val commandParts = command.trim().split(" ");

    // 2) Convertir el valor a número (puede ser null)
    val valueText = commandParts.getOrNull(1)
    val value = valueText?.toIntOrNull()
    val name = commandParts[0];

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

        "down" -> if (drone.flying && value != null && value in 20..500
            && drone.height - value >= 0) {                 // ← no puede quedar bajo tierra
            drone.height -= value
            drone.battery -= 1
            "ok"
        } else "error"

        "left", "right", "forward", "back" -> if (drone.flying && value != null && value in 20..500) {
            drone.battery -= 1
            "ok"
        } else "error"

        "cw", "ccw" -> if (drone.flying && value != null && value in 1..360) {   // ← 1..360
            drone.battery -= 1
            "ok"
        } else "error"

        "flip" -> if (drone.flying && valueText in listOf("l", "r", "f", "b")) {  // ← letra, no número
            drone.battery -= 1
            "ok"
        } else "error"

        "battery?" -> "${drone.battery}"                    // ← ${ } y sin /$value

        else -> "error"                                     // ← denegar por defecto
    }
}

