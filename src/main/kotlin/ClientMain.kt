// ClientMain.kt
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

/**
 * Programa cliente del Mission Control Hub.
 *
 * - Se conecta por SSLSocket al TcpServer del broker.
 * - Pide usuario y contraseña por consola y se autentica (LOGIN:usuario:contraseña).
 * - Entra en modo Observador: muestra la telemetría (TELEMETRY:{...}) y los
 *   eventos de la cola de turnos en tiempo real.
 * - Permite escribir comandos por teclado:
 *     REQUEST_CONTROL                     -> pedir el turno de vuelo
 *     REQUEST_RELEASE;TOKEN:<uuid>        -> liberar el turno
 *     COMMAND:<orden>; TOKEN:<uuid>       -> orden de vuelo (requiere turno)
 *     QUIT                                -> desconectar
 *
 * Va dentro de un object porque Kotlin no permite dos `fun main()`
 * top-level con la misma firma en el mismo paquete.
 * Se ejecuta con: java -cp <classpath> ClientMain [host] [puerto]
 */
object ClientMain {

    @JvmStatic
    fun main(args: Array<String>) {
        val host = args.getOrNull(0) ?: "127.0.0.1"
        val port = args.getOrNull(1)?.toIntOrNull() ?: 8443

        println("[Client] Conectando a $host:$port ...")

        // 1) Socket TLS. El certificado del servidor es autofirmado,
        //    así que el cliente usa un TrustManager que acepta cualquier certificado
        //    (solo válido para desarrollo; en producción se usaría el certificado real).
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, trustAll, SecureRandom())
        }
        val socket = sslContext.socketFactory.createSocket(host, port) as SSLSocket
        socket.startHandshake()

        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
        val writer = PrintWriter(socket.getOutputStream().bufferedWriter(Charsets.UTF_8), true)

        // 2) Autenticación: el servidor pide credenciales con AUTH_REQUIRED
        val prompt = reader.readLine()
        if (prompt != "AUTH_REQUIRED") {
            println("[Client] Respuesta inesperada del servidor: $prompt")
            socket.close()
            return
        }

        print("Usuario: ")
        val user = readlnOrNull()?.trim().orEmpty()
        print("Contraseña: ")
        val password = readlnOrNull().orEmpty()
        writer.println("LOGIN:$user:$password")

        when (val auth = reader.readLine()) {
            "AUTH_OK" -> println("[Client] Autenticado como $user. Modo observador activo.\n")
            else -> {
                println("[Client] Autenticación fallida ($auth).")
                socket.close()
                return
            }
        }

        // 3) Hilo que imprime todo lo que llega del servidor
        //    (telemetría, eventos de turno, respuestas a comandos)
        thread(isDaemon = true, name = "server-reader") {
            while (true) {
                val line = reader.readLine() ?: break
                when {
                    line.startsWith("TELEMETRY:") -> println("[TEL] ${line.removePrefix("TELEMETRY:")}")
                    line == "BYE" -> {
                        println("[Client] El servidor ha cerrado la sesión.")
                        break
                    }
                    else -> println("[SRV] $line")
                }
            }
        }

        // 4) Bucle principal: leer comandos del teclado y enviarlos
        println("""Comandos:
            |  REQUEST_CONTROL                    pedir turno de vuelo
            |  REQUEST_RELEASE;TOKEN:<uuid>       liberar el turno
            |  COMMAND:<orden>; TOKEN:<uuid>      orden de vuelo (con tu token)
            |  QUIT                               salir
            |""".trimMargin())

        while (true) {
            print("> ")
            val input = readlnOrNull()?.trim() ?: break
            if (input.isEmpty()) continue

            writer.println(input)
            if (input == "QUIT") break
        }

        socket.close()
        println("[Client] Desconectado.")
    }
}
