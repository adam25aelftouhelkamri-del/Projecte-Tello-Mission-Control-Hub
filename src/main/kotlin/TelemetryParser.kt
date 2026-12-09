// TelemetryParser.kt
import java.time.Instant

/**
 * Datos de telemetría del dron Tello que usa el sistema.
 */
data class Telemetry(
    // obligatorios
    val battery: Int,       // batería (%)                  -> campo "bat"
    val height: Int,        // altura (cm)                  -> campo "h"
    val tempLow: Int,       // temperatura mínima (°C)      -> campo "templ"
    val tempHigh: Int,      // temperatura máxima (°C)      -> campo "temph"
    val speedX: Int,        // velocidad eje x (dm/s)       -> campo "vgx"
    val speedY: Int,        // velocidad eje y (dm/s)       -> campo "vgy"
    val speedZ: Int,        // velocidad eje z (dm/s)       -> campo "vgz"
    // opcionales (0 si el dron no los envía)
    val tof: Int,           // distancia al suelo (cm)      -> campo "tof"
    val baro: Double,       // altitud barométrica (m)      -> campo "baro"
    val pitch: Int,         // inclinación adelante/atrás   -> campo "pitch"
    val roll: Int,          // inclinación lateral          -> campo "roll"
    val yaw: Int,           // giro                         -> campo "yaw"
    val flightTime: Int,    // segundos con motores en marcha -> campo "time"
    // momento en que llegó la telemetría (para calcular su antigüedad)
    val capturedAt: Instant = Instant.now()
)

/**
 * Convierte la línea de texto que envía el dron en un objeto Telemetry.
 * Devuelve null si la línea está mal formada o falta algún campo obligatorio.
 */
fun parseTelemetry(line: String): Telemetry? {

    // 1) Limpiar la línea (quitar \r\n y espacios de los extremos)
    val cleanLine = line.trim()

    // 2) Cortar la línea en trozos "nombre:valor" y quitar los vacíos
    val parts = cleanLine.split(";").filter { it.isNotBlank() }

    // 3) Convertir los trozos en un Map (nombre -> valor)
    val fields = mutableMapOf<String, String>()
    for (part in parts) {
        if (part.contains(":")) {
            val name = part.substringBefore(":")
            val value = part.substringAfter(":")
            fields[name] = value
        }
    }

    // 4) Campos OBLIGATORIOS: si falta alguno o no es un número -> null
    val battery = fields["bat"]?.toIntOrNull() ?: return null
    val height = fields["h"]?.toIntOrNull() ?: return null
    val tempLow = fields["templ"]?.toIntOrNull() ?: return null
    val tempHigh = fields["temph"]?.toIntOrNull() ?: return null
    val speedX = fields["vgx"]?.toIntOrNull() ?: return null
    val speedY = fields["vgy"]?.toIntOrNull() ?: return null
    val speedZ = fields["vgz"]?.toIntOrNull() ?: return null

    // 5) Campos OPCIONALES: si faltan o no son números -> 0
    val tof = fields["tof"]?.toIntOrNull() ?: 0
    val baro = fields["baro"]?.toDoubleOrNull() ?: 0.0
    val pitch = fields["pitch"]?.toIntOrNull() ?: 0
    val roll = fields["roll"]?.toIntOrNull() ?: 0
    val yaw = fields["yaw"]?.toIntOrNull() ?: 0
    val flightTime = fields["time"]?.toIntOrNull() ?: 0

    // 6) Crear y devolver el objeto Telemetry (capturedAt = ahora, por defecto)
    return Telemetry(
        battery = battery,
        height = height,
        tempLow = tempLow,
        tempHigh = tempHigh,
        speedX = speedX,
        speedY = speedY,
        speedZ = speedZ,
        tof = tof,
        baro = baro,
        pitch = pitch,
        roll = roll,
        yaw = yaw,
        flightTime = flightTime
    )
}