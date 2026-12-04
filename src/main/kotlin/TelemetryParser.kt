// TelemetryParser.kt

/**
 * Datos de telemetría del dron Tello que usa el sistema.
 */
data class Telemetry(
    val battery: Int,      // batería (%)          -> campo "bat"
    val height: Int,       // altura (cm)          -> campo "h"
    val tempLow: Int,      // temperatura mínima   -> campo "templ"
    val tempHigh: Int,     // temperatura máxima   -> campo "temph"
    val speedX: Int,       // velocidad eje x      -> campo "vgx"
    val speedY: Int,       // velocidad eje y      -> campo "vgy"
    val speedZ: Int        // velocidad eje z      -> campo "vgz"
)

/**
 * Convierte la línea de texto que envía el dron en un objeto Telemetry.
 * Devuelve null si la línea está mal formada o falta algún campo.
 */
fun parseTelemetry(line: String): Telemetry? {

    // 1) Limpiar la línea (quitar \r\n y espacios de los extremos)
    val cleanLine = line.trim()

    // 2) Cortar la línea en trozos "nombre:valor" y quitar los vacíos
    val rawParts= cleanLine.split(";")
    val parts = rawParts.filter { it.isNotBlank() }
    // 3) Convertir los trozos en un Map (nombre -> valor)
    val fields = mutableMapOf<String, String>()
    for (part in parts) {
        if (part.contains(":")) {
            val name = part.substringBefore(":")
            val value = part.substringAfter(":")
            fields[name] = value
        }

    }

    // 4) Leer cada campo necesario del Map y convertirlo a número
    //    Si alguno falta o no es un número -> devolver null
    val battery = fields["bat"]?.toIntOrNull() ?: return null
    val height = fields["h"]?.toIntOrNull() ?: return null
    val tempLow = fields["templ"]?.toIntOrNull() ?: return null
    val tempHigh = fields["temph"]?.toIntOrNull() ?: return null
    val speedX = fields["vgx"]?.toIntOrNull() ?: return null
    val speedY = fields["vgy"]?.toIntOrNull() ?: return null
    val speedZ = fields["vgz"]?.toIntOrNull() ?: return null

    // 5) Crear y devolver el objeto Telemetry
    return  Telemetry(battery, height, tempLow, tempHigh, speedX, speedY, speedZ)
}
