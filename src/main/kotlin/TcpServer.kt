// TcpServer.kt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import java.security.SecureRandom
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket

/**
 * Servidor TCP seguro (TLS) del Mission Control Hub.
 *
 * - Usa SSLServerSocket con el certificado autofirmado de keystore.jks.
 * - Cada cliente se autentica con usuario/contraseña (PasswordUtils).
 * - Un mismo usuario no puede tener dos sesiones abiertas a la vez.
 * - Por cada cliente autenticado se lanza una corrutina que le reenvía
 *   en tiempo real la telemetría del SharedFlow de TelemetryHub.
 * - Los mensajes de texto del cliente siguen el protocolo:
 *     LOGIN:<usuario>:<contraseña>            (solo nada más conectarse)
 *     REQUEST_CONTROL                        (pedir turno de vuelo)
 *     REQUEST_RELEASE;TOKEN:<uuid>           (liberar el turno)
 *     COMMAND:<orden>; TOKEN:<uuid>          (orden de vuelo con token)
 *
 * Las respuestas del servidor:
 *     AUTH_REQUIRED / AUTH_OK / AUTH_FAILED / AUTH_FAILED;REASON:ALREADY_CONNECTED
 *     TELEMETRY:{...}          (telemetría en tiempo real)
 *     <evento de TurnQueue>    (QUEUED, CONTROL_GRANTED, CONTROL_ENDED...)
 *     COMMAND_OK;<resp> / COMMAND_ERROR;<motivo> / RELEASE_OK / RELEASE_ERROR
 */
class TcpServer(
    private val scope: CoroutineScope,
    private val telemetryHub: TelemetryHub,
    private val droneLink: DroneLink,
    private val commandHistory: CommandHistory,    // historial compartido con HttpApiServer
    private val host: String = "0.0.0.0",
    private val port: Int = 8443,
    private val keyStorePath: String = "keystore.jks",
    private val keyStorePassword: String = "changeit",
    private val turnSeconds: Long = 60,
    // Usuarios de prueba con su contraseña ya hasheada (PasswordUtils.hashPassword).
    // Solo para desarrollo: en producción vendrían de una base de datos o un fichero.
    private val users: Map<String, PasswordUtils.HashedPassword> = mapOf(
        "admin" to PasswordUtils.hashPassword("admin123"),
        "marta" to PasswordUtils.hashPassword("marta123"),
        "jordi" to PasswordUtils.hashPassword("jordi123"),
        "laia" to PasswordUtils.hashPassword("laia123")
    )
) {
    // Sesiones activas: usuario -> cliente
    private val sessions = ConcurrentHashMap<String, ClientSession>()

    // Cola de turnos: los eventos se reenvían al usuario correspondiente
    private val turnQueue = TurnQueue(scope, turnSeconds) { user, message ->
        sessions[user]?.send(message)
    }

    private var serverSocket: SSLServerSocket? = null

    /**
     * Carga el keystore, abre el SSLServerSocket y arranca el bucle de aceptación.
     */
    fun start() {
        // 1) Cargar el certificado del keystore (formato PKCS12)
        val keyStore = KeyStore.getInstance("PKCS12")
        File(keyStorePath).inputStream().use {
            keyStore.load(it, keyStorePassword.toCharArray())
        }

        // 2) Crear el contexto SSL con la clave del alias "tello"
        val keyManagerFactory = KeyManagerFactory.getInstance(
            KeyManagerFactory.getDefaultAlgorithm()
        )
        keyManagerFactory.init(keyStore, keyStorePassword.toCharArray())

        val sslContext = SSLContext.getInstance("TLS").apply {
            init(keyManagerFactory.keyManagers, null, SecureRandom())
        }

        // 3) Abrir el socket seguro
        val socket = sslContext.serverSocketFactory
            .createServerSocket(port, 50, InetAddress.getByName(host)) as SSLServerSocket
        serverSocket = socket

        // 4) Bucle de aceptación en una corrutina IO:
        //    cada cliente conectado se atiende en su propia corrutina
        scope.launch(Dispatchers.IO) {
            while (true) {
                val client = socket.accept()
                scope.launch(Dispatchers.IO) {
                    runCatching { handleClient(client) }
                }
            }
        }
        println("[TcpServer] TLS escuchando en $host:$port (keystore: $keyStorePath)")
    }

    /**
     * Cierra el socket del servidor.
     */
    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        println("[TcpServer] Servidor detenido.")
    }

    /**
     * Estado de la cola en JSON (para GET /api/v1/queue).
     * HttpApiServer lo llama desde sus hilos normales: runBlocking espera a la función suspend.
     */
    fun queueStatusJson(): String = runBlocking { turnQueue.statusJson() }

    // ===================== GESTIÓN DE CLIENTES =====================

    /**
     * Autentica un cliente, registra su sesión y atiende sus mensajes
     * hasta que se desconecte.
     */
    private suspend fun handleClient(socket: Socket) {
        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))

        // 1) Pedir credenciales
        sendRaw(socket, "AUTH_REQUIRED")
        val login = reader.readLine() ?: return socket.close()

        // 2) Formato: LOGIN:<usuario>:<contraseña>
        //    (split con límite 2 por si la contraseña contiene ':')
        val credentials = login.removePrefix("LOGIN:").split(":", limit = 2)
        val user = credentials.getOrNull(0)?.trim().orEmpty()
        val password = credentials.getOrNull(1).orEmpty()
        val stored = users[user]

        // Usuario o contraseña incorrectos
        if (stored == null || !PasswordUtils.verifyCredentials(password, stored)) {
            sendRaw(socket, "AUTH_FAILED")
            socket.close()
            println("[TcpServer] Autenticación fallida: $user")
            return
        }

        // Un usuario no puede tener dos sesiones a la vez
        if (sessions.containsKey(user)) {
            sendRaw(socket, "AUTH_FAILED;REASON:ALREADY_CONNECTED")
            socket.close()
            println("[TcpServer] Login rechazado: $user ya está conectado")
            return
        }

        // 3) Cliente autenticado
        sendRaw(socket, "AUTH_OK")
        val session = ClientSession(user, socket)
        sessions[user] = session
        println("[TcpServer] Cliente conectado: $user")

        // 4) Corrutina que reenvía la telemetría en tiempo real a este cliente
        val telemetryJob = scope.launch {
            telemetryHub.telemetry.collect { telemetry ->
                session.send("TELEMETRY:${telemetry.toJson()}")
            }
        }

        try {
            // 5) Bucle de lectura de mensajes del cliente
            while (true) {
                val line = reader.readLine() ?: break
                handleMessage(session, line)
            }
        } finally {
            // 6) Desconexión: cancelar telemetría, salir de la cola de turnos y limpiar
            telemetryJob.cancel()
            turnQueue.removeUser(user)
            sessions.remove(user, session)
            session.close()
            socket.close()
            println("[TcpServer] Cliente desconectado: $user")
        }
    }

    /**
     * Despacha un mensaje de texto del cliente según el protocolo.
     */
    private suspend fun handleMessage(session: ClientSession, line: String) {
        when {
            // Pedir turno de vuelo
            line.trim() == "REQUEST_CONTROL" -> {
                turnQueue.requestControl(session.user)
            }

            // Liberar el turno voluntariamente
            line.startsWith("REQUEST_RELEASE") -> {
                val token = line.substringAfter("TOKEN:", "").trim()
                if (turnQueue.release(token)) {
                    session.send("RELEASE_OK")
                } else {
                    session.send("RELEASE_ERROR;REASON:INVALID_TOKEN")
                }
            }

            // Orden de vuelo: COMMAND:<orden>; TOKEN:<uuid>
            line.startsWith("COMMAND:") -> handleCommand(session, line)

            // Salir del programa cliente
            line.trim() == "QUIT" -> {
                session.send("BYE")
                throw ClientDisconnected()
            }

            else -> session.send("ERROR;REASON:UNKNOWN_COMMAND")
        }
    }

    /**
     * Valida el token del mensaje COMMAND contra la cola de turnos,
     * envía la orden al dron y la guarda en el historial (también si se rechaza).
     */
    private suspend fun handleCommand(session: ClientSession, line: String) {
        // momento en que el servidor recibe la orden
        val issuedAt = Instant.now()

        // 1) Extraer orden y token con el formato COMMAND:<orden>; TOKEN:<uuid>
        val match = COMMAND_REGEX.matchEntire(line.trim())
        if (match == null) {
            session.send("COMMAND_ERROR;REASON:INVALID_FORMAT")
            return
        }
        val command = match.groupValues[1].trim()
        val token = match.groupValues[2].trim()

        // 2) Token incorrecto: no se envía al dron, se guarda como "rejected"
        if (!turnQueue.isValidToken(token)) {
            commandHistory.record(session.user, command, "rejected", null, issuedAt, null)
            session.send("COMMAND_ERROR;REASON:INVALID_TOKEN")
            return
        }

        // 3) Enviar la orden al dron (bloquea hasta ~7 s si no responde)
        val response = droneLink.sendCommand(command)

        // 4) Convertir la respuesta del dron al "status" del OpenAPI
        val status = when {
            response == "timeout" -> "timeout"
            response.startsWith("error") -> "error"
            else -> "ok"
        }

        // 5) Guardar en el historial (en timeout el dron no respondió: sin respuesta ni hora)
        if (status == "timeout") {
            commandHistory.record(session.user, command, status, null, issuedAt, null)
        } else {
            commandHistory.record(session.user, command, status, response, issuedAt, Instant.now())
        }

        // 6) Responder al cliente
        session.send("COMMAND_OK;$response")
    }

    /**
     * Envía una línea sin sesión (usado durante la autenticación).
     */
    private fun sendRaw(socket: Socket, message: String) {
        runCatching {
            socket.getOutputStream().write((message + "\n").toByteArray(Charsets.UTF_8))
            socket.getOutputStream().flush()
        }
    }

    // ===================== SESIÓN DE CLIENTE =====================

    /**
     * Una sesión de cliente autenticado.
     * Las líneas se encolan en un Channel y un único hilo de escritura
     * las vuelca al socket: así la telemetría y las respuestas pueden
     * escribirse desde corrutinas distintas sin entremezclarse.
     */
    private inner class ClientSession(
        val user: String,
        private val socket: Socket
    ) {
        private val outgoing = Channel<String>(Channel.UNLIMITED)

        private val writerJob = scope.launch(Dispatchers.IO) {
            runCatching {
                socket.getOutputStream().bufferedWriter(Charsets.UTF_8).use { writer ->
                    for (line in outgoing) {
                        writer.write(line)
                        writer.write("\n")
                        writer.flush()
                    }
                }
            }
        }

        fun send(line: String) {
            outgoing.trySend(line)
        }

        suspend fun close() {
            outgoing.close()
            writerJob.join()
        }
    }

    /** Excepción interna para cerrar la sesión desde el bucle de mensajes. */
    private class ClientDisconnected : Exception()

    private fun Telemetry.toJson(): String =
        """{"battery":$battery,"height":$height,"tempLow":$tempLow,""" +
                """"tempHigh":$tempHigh,"speedX":$speedX,"speedY":$speedY,"speedZ":$speedZ}"""

    companion object {
        // Mismo formato que SessionTokenManager.ORDER_REGEX en SecurityUtils.kt
        private val COMMAND_REGEX = Regex(
            "^COMMAND:([^;]+);\\s*TOKEN:([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})$"
        )
    }
}