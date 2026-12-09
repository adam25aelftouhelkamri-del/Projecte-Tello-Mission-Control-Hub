import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.util.concurrent.Executors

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

class HttpApiServer(
    private val host: String = "0.0.0.0",
    private val port: Int = 8080,
    private val context: String = "/api/v1",
    private val getQueueStatusJson: () -> String, // Callback para pedir el estado a TurnQueue
    private val commandHistory: CommandHistory    // historial compartido con TcpServer (lo crea BrokerMain)
) {
    private var server: HttpServer? = null

    @Volatile
    var lastTelemetry: Telemetry? = null
        private set

    fun updateTelemetry(telemetry: Telemetry) {
        lastTelemetry = telemetry
    }

    fun start() {
        val httpServer = HttpServer.create(InetSocketAddress(host, port), 0)
        httpServer.executor = Executors.newFixedThreadPool(4)

        httpServer.createContext("$context/telemetry") { exchange ->
            if (!checkGet(exchange)) return@createContext
            val t = lastTelemetry

            // sin telemetría todavía -> 503
            if (t == null) {
                respond(exchange, 503, errorJson("TELEMETRY_UNAVAILABLE", TELEMETRY_UNAVAILABLE_MESSAGE))
                return@createContext
            }

            // telemetría caducada (más de 5 s) -> 503
            val ageMs = Duration.between(t.capturedAt, Instant.now()).toMillis()
            if (ageMs > TELEMETRY_MAX_AGE_MS) {
                respond(exchange, 503, errorJson("TELEMETRY_UNAVAILABLE", TELEMETRY_UNAVAILABLE_MESSAGE))
                return@createContext
            }

            // JSON con el esquema Telemetry del OpenAPI
            // (connected = true: si estuviera desconectado ya se habría respondido 503)
            val json = """{
                |"capturedAt":"${t.capturedAt.truncatedTo(ChronoUnit.MILLIS)}",
                |"ageMs":$ageMs,
                |"connected":true,
                |"battery":{"percent":${t.battery}},
                |"height":{"cm":${t.height},"tofCm":${t.tof},"barometerM":${t.baro}},
                |"temperature":{"lowC":${t.tempLow},"highC":${t.tempHigh}},
                |"speed":{"vgx":${t.speedX},"vgy":${t.speedY},"vgz":${t.speedZ}},
                |"attitude":{"pitch":${t.pitch},"roll":${t.roll},"yaw":${t.yaw}},
                |"flightTimeSeconds":${t.flightTime}
                |}""".trimMargin()
            respond(exchange, 200, json)
        }

        httpServer.createContext("$context/queue") { exchange ->
            if (!checkGet(exchange)) return@createContext
            respond(exchange, 200, getQueueStatusJson())
        }

        httpServer.createContext("$context/history") { exchange ->
            if (!checkGet(exchange)) return@createContext
            val params = queryParams(exchange)

            // limit: 1..1000 (por defecto 100)
            val limit = params["limit"]?.toIntOrNull() ?: if (params["limit"] == null) 100 else -1
            if (limit !in 1..1000) {
                respond(exchange, 400, errorJson("INVALID_PARAMETER", "El parámetro 'limit' debe estar entre 1 y 1000"))
                return@createContext
            }

            // offset: >= 0 (por defecto 0)
            val offset = params["offset"]?.toIntOrNull() ?: if (params["offset"] == null) 0 else -1
            if (offset < 0) {
                respond(exchange, 400, errorJson("INVALID_PARAMETER", "El parámetro 'offset' debe ser 0 o mayor"))
                return@createContext
            }

            // userId: opcional
            val userId = params["userId"]

            // since: opcional, fecha ISO 8601 (ej. 2026-12-09T15:00:00Z)
            var since: Instant? = null
            val sinceText = params["since"]
            if (sinceText != null) {
                since = try { Instant.parse(sinceText) } catch (e: DateTimeParseException) { null }
                if (since == null) {
                    respond(exchange, 400, errorJson("INVALID_PARAMETER", "El parámetro 'since' debe ser una fecha ISO 8601"))
                    return@createContext
                }
            }

            // respuesta con el esquema CommandHistory del OpenAPI
            val items = commandHistory.list(limit, offset, userId, since)
            val total = commandHistory.count(userId, since)
            val itemsJson = items.joinToString(",") { recordJson(it) }
            respond(exchange, 200, """{"total":$total,"limit":$limit,"offset":$offset,"items":[$itemsJson]}""")
        }

        httpServer.start()
        server = httpServer
        println("[HttpApiServer] REST API activa en http://$host:$port$context")
    }

    fun stop() {
        server?.stop(0)
        server = null
        println("[HttpApiServer] Servidor detenido.")
    }

    private fun checkGet(exchange: HttpExchange): Boolean {
        if (exchange.requestMethod != "GET") {
            respond(exchange, 405, """{"error":"Method not allowed"}""")
            return false
        }
        return true
    }

    private fun respond(exchange: HttpExchange, code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
        exchange.sendResponseHeaders(code, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    // Lee los parámetros de la URL: /history?limit=10&userId=marta -> {limit=10, userId=marta}
    private fun queryParams(exchange: HttpExchange): Map<String, String> {
        val query = exchange.requestURI.rawQuery ?: return emptyMap()
        return query.split("&")
            .filter { it.contains("=") }
            .associate {
                val name = it.substringBefore("=")
                val value = URLDecoder.decode(it.substringAfter("="), Charsets.UTF_8)
                name to value
            }
    }

    // Un registro en JSON, con los campos del esquema CommandRecord
    private fun recordJson(r: CommandRecord): String =
        """{"commandId":${jsonText(r.commandId)},"userId":${jsonText(r.userId)},""" +
                """"command":${jsonText(r.command)},"arguments":[${r.arguments.joinToString(",") { jsonText(it) }}],""" +
                """"issuedAt":${jsonText(r.issuedAt)},"executedAt":${jsonText(r.executedAt)},""" +
                """"status":${jsonText(r.status)},"droneResponse":${jsonText(r.droneResponse)},""" +
                """"latencyMs":${r.latencyMs ?: "null"}}"""

    // Texto en JSON: entre comillas y con \ y " escapados; null -> null
    private fun jsonText(text: String?): String {
        if (text == null) return "null"
        val escaped = text.replace("\\", "\\\\").replace("\"", "\\\"")
        return "\"$escaped\""
    }

    // Error con el esquema Error del OpenAPI
    private fun errorJson(code: String, message: String): String =
        """{"code":${jsonText(code)},"message":${jsonText(message)},"timestamp":"${Instant.now()}"}"""

    companion object {
        // Antigüedad máxima de la telemetría antes de considerarla caducada
        private const val TELEMETRY_MAX_AGE_MS = 5000
        private const val TELEMETRY_UNAVAILABLE_MESSAGE =
            "No se ha recibido estado del dron en los últimos 5 segundos"
    }
}