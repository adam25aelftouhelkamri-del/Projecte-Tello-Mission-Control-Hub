// CommandHistory.kt
import java.time.Duration
import java.time.Instant

/**
 * Un registro del historial: una orden enviada (o rechazada) y su resultado.
 * Los campos siguen el esquema CommandRecord de la especificación OpenAPI.
 */
data class CommandRecord(
    val commandId: String,          // ej. "cmd-000101"
    val userId: String,             // quién envió la orden
    val command: String,            // nombre de la orden, ej. "up"
    val arguments: List<String>,    // ej. ["50"], o vacía
    val issuedAt: String,           // cuándo la recibió el servidor (ISO 8601)
    val executedAt: String?,        // cuándo respondió el dron (null si no se envió)
    val status: String,             // "ok", "error", "timeout" o "rejected"
    val droneResponse: String?,     // respuesta del dron (null si no se envió)
    val latencyMs: Long?            // tiempo de respuesta en ms (null si no se envió)
)

/**
 * Historial cronológico de órdenes (para GET /api/v1/history).
 * Varios hilos/corrutinas pueden registrar a la vez: las funciones son @Synchronized.
 */
class CommandHistory {
    // Lista de registros, en orden cronológico
    private val records: MutableList<CommandRecord> = mutableListOf()

    // Contador para generar identificadores únicos
    private var counter: Long = 0

    /**
     * Registra una orden y devuelve el registro creado.
     * - rawCommand: la orden tal como llegó, ej. "up 50"
     * - issuedAt: momento en que el servidor la recibió
     * - executedAt: momento en que el dron respondió (null si no se envió)
     */
    @Synchronized
    fun record(
        userId: String,
        rawCommand: String,
        status: String,
        droneResponse: String?,
        issuedAt: Instant,
        executedAt: Instant?
    ): CommandRecord {
        // 1) Incrementar el contador y crear el id con 6 cifras: "cmd-000001"
        counter++
        val commandId = "cmd-%06d".format(counter)

        // 2) Separar el nombre de la orden y sus argumentos
        val commandParts = rawCommand.split(" ")

        // 3) Calcular la latencia en ms (solo si el dron respondió)
        var latencyMs: Long? = null
        if (executedAt != null) {
            latencyMs = Duration.between(issuedAt, executedAt).toMillis()
        }

        // 4) Crear el registro (las fechas en formato ISO 8601)
        val record = CommandRecord(
            commandId = commandId,
            userId = userId,
            command = commandParts[0],
            arguments = commandParts.drop(1),
            issuedAt = issuedAt.toString(),
            executedAt = executedAt?.toString(),
            status = status,
            droneResponse = droneResponse,
            latencyMs = latencyMs
        )

        // 5) Añadirlo al historial y devolverlo
        records.add(record)
        return record
    }

    /**
     * Devuelve una COPIA del historial, en orden cronológico,
     * opcionalmente filtrada por usuario y paginada.
     */
    @Synchronized
    fun list(limit: Int = 100, offset: Int = 0, userId: String? = null): List<CommandRecord> {
        // 1) Si se pide un usuario concreto, quedarse solo con sus órdenes
        var filters: List<CommandRecord> = records
        if (userId != null) {
            filters = records.filter { it.userId == userId }
        }

        // 2) Saltar 'offset' registros y quedarse con 'limit' (devuelve una lista nueva)
        return filters.drop(offset).take(limit)
    }

    /**
     * Número total de registros (para el campo "total" de la API).
     */
    @Synchronized
    fun size(): Int {
        return records.size
    }
}


