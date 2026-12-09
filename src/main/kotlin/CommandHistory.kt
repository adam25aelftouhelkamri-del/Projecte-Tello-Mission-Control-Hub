// CommandHistory.kt
import java.time.Duration
import java.time.Instant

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
     * - status: "ok", "error", "timeout" o "rejected"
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
     * filtrada (usuario y fecha) y paginada.
     */
    @Synchronized
    fun list(limit: Int = 100, offset: Int = 0, userId: String? = null, since: Instant? = null): List<CommandRecord> {
        return filter(userId, since).drop(offset).take(limit)
    }

    /**
     * Número de registros que cumplen los filtros (campo "total" de la API).
     */
    @Synchronized
    fun count(userId: String? = null, since: Instant? = null): Int {
        return filter(userId, since).size
    }

    // Aplica los filtros opcionales: usuario y "posteriores a since"
    private fun filter(userId: String?, since: Instant?): List<CommandRecord> {
        var result: List<CommandRecord> = records
        if (userId != null) {
            result = result.filter { it.userId == userId }
        }
        if (since != null) {
            result = result.filter { Instant.parse(it.issuedAt).isAfter(since) }
        }
        return result
    }
}