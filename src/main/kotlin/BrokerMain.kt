// BrokerMain.kt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Arrancador del Mission Control Hub (único punto de entrada del servidor).
 *
 * 1) Crea el TelemetryHub (SharedFlow central de telemetría).
 * 2) Lanza DroneLauncher: detecta un dron real o levanta TelloSimulator.
 * 3) Conecta DroneLink: su recepción UDP de telemetría alimenta
 *    TelemetryHub y Watchdog.
 * 4) Crea el CommandHistory compartido.
 * 5) Arranca HttpApiServer (REST en :8080) y TcpServer (TLS en :8443)
 *    en paralelo sobre el mismo scope de corrutinas.
 *
 * Va dentro de un object porque Kotlin no permite dos `fun main()`
 * top-level con la misma firma en el mismo paquete (TelloSimulator ya tiene uno).
 * Se ejecuta con: java -cp <classpath> BrokerMain
 */
object BrokerMain {

    @JvmStatic
    fun main(args: Array<String>) {
        runBlocking {
            println("[Broker] Iniciando Mission Control Hub...")

            // 1) Centro de telemetría
            val telemetryHub = TelemetryHub()

            // 2) Detectar dron real o levantar el simulador
            val mode = DroneLauncher().start()
            val droneIp = if (mode == DroneLauncher.Mode.REAL_DRONE) "192.168.10.1" else "127.0.0.1"
            println("[Broker] Modo dron: $mode (enlace UDP hacia $droneIp)")

            // 3) Enlace UDP con el dron + watchdog
            val droneLink = DroneLink(droneIp)
            val watchdog = Watchdog(timeoutMs = 5000) {
                println("[Broker] WATCHDOG: telemetría perdida, ordenando land")
                runCatching { droneLink.sendCommand("land") }
            }
            droneLink.startTelemetryListener { line ->
                telemetryHub.publishLine(line)
                watchdog.feed()
            }
            watchdog.start()

            // 4) Historial de órdenes: uno solo, compartido por TcpServer (escribe) y HttpApiServer (lee)
            val commandHistory = CommandHistory()

            // 5) API REST (necesita TcpServer para el estado de la cola -> referencia tardía)
            var tcpServer: TcpServer? = null
            val httpApiServer = HttpApiServer(
                getQueueStatusJson = {
                    tcpServer?.queueStatusJson() ?: """{"status":"starting"}"""
                },
                commandHistory = commandHistory
            )
            httpApiServer.start()

            // 6) Servidor TCP/TLS con autenticación, telemetría y cola de turnos
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val server = TcpServer(
                scope = scope,
                telemetryHub = telemetryHub,
                droneLink = droneLink,
                commandHistory = commandHistory
            )
            tcpServer = server
            server.start()

            // 7) Alimentar lastTelemetry del API REST con cada telemetría publicada
            scope.launch {
                telemetryHub.telemetry.collect { httpApiServer.updateTelemetry(it) }
            }

            println("[Broker] Listo -> REST http://localhost:8080/api/v1 | TCP/TLS :8443")

            // 8) Demo automática con dron real: despega, espera 5s, aterriza
            if (mode == DroneLauncher.Mode.REAL_DRONE) {
                println("[Broker] MODO DEMO: despegando en 3 segundos...")
                delay(3000)
                println("[Broker] Despegando...")
                val takeoffResp = droneLink.sendCommand("takeoff")
                println("[Broker] takeoff -> $takeoffResp")
                if (takeoffResp == "ok") {
                    delay(5000)
                    println("[Broker] Aterrizando...")
                    val landResp = droneLink.sendCommand("land")
                    println("[Broker] land -> $landResp")
                }
                println("[Broker] Demo completada. Servidor sigue activo.")
            }

            awaitCancellation()
        }
    }
}