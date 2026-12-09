import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.time.Duration
import java.time.Instant
import java.util.Collections
import java.util.concurrent.Executors

data class CommandRecord(
    val timestamp: String,
    val pilot: String,
    val command: String,
    val response: String
)

class HttpApiServer(
    private val host: String = "0.0.0.0",
    private val port: Int = 8080,
    private val context: String = "/api/v1",
    private val getQueueStatusJson: () -> String // Callback para pedir el estado a TurnQueue
) {
    private var server: HttpServer? = null

    @Volatile
    var lastTelemetry: Telemetry? = null
        private set

    private val commandHistory = Collections.synchronizedList(mutableListOf<CommandRecord>())

    fun updateTelemetry(telemetry: Telemetry) {
        lastTelemetry = telemetry
    }

    fun addCommandRecord(pilot: String, command: String, response: String) {
        commandHistory.add(
            CommandRecord(
                timestamp = Instant.now().toString(),
                pilot = pilot,
                command = command,
                response = response
            )
        )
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
                |"capturedAt":"${t.capturedAt}",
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
            val jsonItems = synchronized(commandHistory) {
                commandHistory.joinToString(",") {
                    """{"timestamp":"${it.timestamp}","pilot":"${it.pilot}","command":"${it.command}","response":"${it.response}"}"""
                }
            }
            respond(exchange, 200, "[$jsonItems]")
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