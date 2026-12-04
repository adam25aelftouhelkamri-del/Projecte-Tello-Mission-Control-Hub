import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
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
            if (t == null) {
                respond(exchange, 404, """{"error":"No telemetry available yet"}""")
            } else {
                val json = """{"battery":${t.battery},"height":${t.height},"tempLow":${t.tempLow},"tempHigh":${t.tempHigh},"speedX":${t.speedX},"speedY":${t.speedY},"speedZ":${t.speedZ}}"""
                respond(exchange, 200, json)
            }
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
}