// TelloSimulator.kt
import java.net.DatagramPacket
import java.net.DatagramSocket

/**
 * Simulador UDP del dron Tello.
 * v1: escucha órdenes en el puerto 8889 y responde "ok".
 */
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
        val command=String(packet.data, 0, packet.length).trim();
        // 4) Mostrar la orden recibida
        println("[SIM] Recibido: $command")

        // 5) Responder "ok" al remitente (misma IP y mismo puerto)
        val reply = "ok".toByteArray()
        val response = DatagramPacket(reply, reply.size, packet.address, packet.port)
        socket.send(response);

    }
}