// TelemetryHub.kt
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Centro de difusión de la telemetría (RA2).
 * Recibe las líneas del dron, las convierte en Telemetry
 * y las envía a TODOS los suscriptores a la vez mediante un SharedFlow,
 * sin que un cliente lento bloquee a los demás.
 */
class TelemetryHub {

    // ===================== EL FLUJO =====================

    // TODO (1): flujo privado y modificable (MutableSharedFlow<Telemetry>)
    //   - replay = 1                     -> un suscriptor nuevo recibe enseguida la última telemetría
    //   - extraBufferCapacity = 64       -> espacio para no bloquear al publicar
    //   - onBufferOverflow = BufferOverflow.DROP_OLDEST -> si se llena, se pierde la más antigua
    //                                                     (la telemetría vieja ya no sirve)
    private val _telemetry  = MutableSharedFlow<Telemetry>(
        replay = 1,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    // TODO (2): versión pública de solo lectura (SharedFlow<Telemetry>)
    val telemetry: SharedFlow<Telemetry> = _telemetry.asSharedFlow()

    //   -> los clientes pueden escuchar, pero no publicar

    // ===================== FUNCIONES =====================

    /**
     * Recibe una línea de texto del dron, la convierte y la publica.
     * Devuelve true si la línea era válida, false si se ha descartado.
     */
    fun publishLine(line: String): Boolean {
        // TODO (3): convertir la línea con parseTelemetry
        val parsed=parseTelemetry(line)
        // TODO (4): si es null -> devolver false (línea rota, se descarta)
        if(parsed==null){
            return false
        }else{
            _telemetry.tryEmit(parsed)
            return true
        }
        // TODO (5): si no -> publicarla con tryEmit y devolver true
    }

    /**
     * Última telemetría recibida (para GET /api/v1/telemetry), o null si aún no hay.
     */
    fun latest(): Telemetry? {
        return telemetry.replayCache.lastOrNull()
    }
}

// ===================== PRUEBA =====================

fun main() = runBlocking {
    val hub = TelemetryHub()

    // 7) Suscriptor "Ana": escucha y muestra cada batería
    val jobAna = launch {
        hub.telemetry.collect { t ->
            println("Ana recibe bat=${t.battery}")
        }
    }

    // 8) Suscriptor "Jack", LENTO: tarda 300 ms en procesar cada telemetría
    val jobJack = launch {
        hub.telemetry.collect { t ->
            delay(300)
            println("Jack recibe bat=${t.battery}")
        }
    }

    delay(100)   // dar tiempo a que los suscriptores empiecen a escuchar

    // 9) Publicar 5 líneas con batería 90, 89, 88, 87, 86 (cada 100 ms)
    for (b in 90 downTo 86) {
        hub.publishLine("h:30;bat:$b;templ:60;temph:63;vgx:0;vgy:0;vgz:0;")
        delay(100)
    }

    // 10) Publicar una línea rota: debe descartarse
    println("Línea rota publicada: " + hub.publishLine("esto no es telemetría"))

    delay(2000)  // esperar a que Jack (lento) termine de leer

    // 11) Última telemetría guardada (para la API)
    println("Última telemetría: ${hub.latest()}")

    // 12) Cancelar los suscriptores para que el programa termine
    jobAna.cancel()
    jobJack.cancel()
}