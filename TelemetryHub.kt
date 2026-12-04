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
