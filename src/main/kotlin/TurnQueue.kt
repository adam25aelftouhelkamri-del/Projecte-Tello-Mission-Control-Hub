// TurnQueue.kt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Cola FIFO de turnos de vuelo (RA2).
 * - Un único piloto activo a la vez, con un token UUID.
 * - El resto de usuarios espera en orden de llegada.
 * - Cada turno dura como máximo turnSeconds segundos.
 * - Guarda cuándo empezó el turno y cuándo entró cada usuario en la cola (para GET /queue).
 * - Todo el estado se protege con un Mutex.
 *
 * onEvent(usuario, mensaje) se llama para avisar a un usuario
 * (los mensajes siguen el protocolo: QUEUED, CONTROL_GRANTED, CONTROL_ENDED...).
 */
class TurnQueue(
    private val scope: CoroutineScope,
    private val turnSeconds: Long = 60,
    private val onEvent: (user: String, message: String) -> Unit
) {
    // ===================== ESTADO (protegido por el Mutex) =====================

    // Mutex que protege todo el estado de la cola
    private val mutex = Mutex()

    // Piloto actual (null si nadie vuela)
    private var currentPilot: String? = null

    // Usuarios en espera, en orden de llegada (FIFO)
    private val usersWaiting: ArrayDeque<String> = ArrayDeque()

    // Token del piloto actual (null si nadie vuela)
    private var currentPilotToken: String? = null

    // Momento en que el piloto actual recibió el control (null si nadie vuela)
    private var controlSince: Instant? = null

    // Usuario en espera -> momento en que entró en la cola
    private val enqueuedAt = mutableMapOf<String, Instant>()

    // Temporizador del turno actual (null si no hay turno)
    private var timerJob: Job? = null

    // ===================== FUNCIONES PÚBLICAS (usan el Mutex) =====================

    /**
     * Un usuario pide volar.
     * - Si ya es el piloto o ya está en la cola -> ACCESS_DENIED;REASON:ALREADY_IN_QUEUE
     * - Si nadie vuela -> pasa a ser el piloto.
     * - Si no -> entra al final de la cola y recibe QUEUED;POSITION:n
     */
    suspend fun requestControl(user: String) {
        mutex.withLock {
            if (currentPilot == user || usersWaiting.contains(user)) {
                // 1) Ya es el piloto o ya está esperando: no se añade dos veces
                onEvent(user, "ACCESS_DENIED;REASON:ALREADY_IN_QUEUE")
            } else if (currentPilot == null) {
                // 2) Nadie vuela: pasa a ser el piloto
                grantTo(user)
            } else {
                // 3) Alguien vuela: entra al final de la cola (y se guarda cuándo)
                usersWaiting.add(user)
                enqueuedAt[user] = Instant.now()
                onEvent(user, "QUEUED;POSITION:${usersWaiting.size}")
            }
        }
    }

    /**
     * El piloto deja el control voluntariamente (REQUEST_RELEASE).
     * Devuelve true si el token era el del piloto actual, false si no.
     */
    suspend fun release(token: String): Boolean {
        mutex.withLock {
            if (token != currentPilotToken) {
                // 1) Token incorrecto o caducado: no se hace nada
                return false
            } else {
                // 2) Token correcto: se termina el turno
                endTurn("RELEASED")
                return true
            }
        }
    }

    /**
     * ¿Este token es el del piloto actual? (se usa para validar cada COMMAND)
     */
    suspend fun isValidToken(token: String): Boolean {
        mutex.withLock {
            if (token == currentPilotToken) {
                return true
            }
        }
        return false
    }

    /**
     * Un usuario se desconecta: sale de la cola o, si era el piloto, termina su turno.
     */
    suspend fun removeUser(user: String) {
        mutex.withLock {
            if (currentPilot == user) {
                // 1) Era el piloto: termina su turno y pasa el siguiente
                endTurn("DISCONNECTED")
            } else if (usersWaiting.contains(user)) {
                // 2) Estaba en la cola: se quita y los demás avanzan
                usersWaiting.remove(user)
                enqueuedAt.remove(user)
                notifyPositions()
            }
        }
    }

    /**
     * Estado actual de la cola en JSON, con el esquema QueueState del OpenAPI
     * (para GET /api/v1/queue). Se llama con el Mutex cogido para leer un estado coherente.
     */
    suspend fun statusJson(): String = mutex.withLock {
        val now = Instant.now()

        // Piloto activo (copias locales: una propiedad var no admite smart cast)
        val pilot = currentPilot
        val since = controlSince
        val activePilotJson = if (pilot == null || since == null) {
            "null"
        } else {
            val elapsed = Duration.between(since, now).seconds
            val remaining = (turnSeconds - elapsed).coerceAtLeast(0)
            """{"userId":"$pilot","username":"$pilot","controlSince":"$since","remainingSeconds":$remaining}"""
        }

        // Usuarios en espera, en orden (la posición empieza en 1)
        val waitingJson = usersWaiting.mapIndexed { index, user ->
            """{"userId":"$user","username":"$user","position":${index + 1},"enqueuedAt":"${enqueuedAt[user]}"}"""
        }.joinToString(",")

        """{"activePilot":$activePilotJson,"waiting":[$waitingJson],"queueLength":${usersWaiting.size},"turnDurationSeconds":$turnSeconds,"timestamp":"$now"}"""
    }

    // ===================== FUNCIONES PRIVADAS =====================
    // ⚠️ Se llaman SIEMPRE desde dentro de mutex.withLock.
    //    NO se vuelve a usar withLock aquí: el Mutex no es reentrante
    //    (se bloquearía esperándose a sí mismo).

    /**
     * Da el control a un usuario: piloto + momento de inicio + token + temporizador.
     */
    private fun grantTo(user: String) {
        // 1) Guardar el piloto y el momento en que recibe el control
        currentPilot = user
        controlSince = Instant.now()

        // 2) Generar un token nuevo (val local: String, nunca null)
        val token = UUID.randomUUID().toString()
        currentPilotToken = token

        // 3) Avisar al nuevo piloto con su token y la duración del turno
        onEvent(user, "CONTROL_GRANTED;TOKEN:$currentPilotToken;TIMEOUT:$turnSeconds")

        // 4) Arrancar el temporizador de este turno
        startTimer(token)
    }

    /**
     * Termina el turno actual y pasa el control al siguiente de la cola.
     */
    private fun endTurn(reason: String) {
        // 1) Cancelar el temporizador del turno que termina
        timerJob?.cancel()

        // 2) Avisar al piloto (copia local: una propiedad var no admite smart cast)
        val pilot = currentPilot
        if (pilot != null) {
            onEvent(pilot, "CONTROL_ENDED;REASON:$reason")
        }

        // 3) Borrar piloto, token y momento de inicio
        currentPilot = null
        currentPilotToken = null
        controlSince = null

        // 4) Si hay alguien esperando: sale de la cola y pasa a ser el piloto
        if (usersWaiting.isNotEmpty()) {
            val next = usersWaiting.removeFirst()
            enqueuedAt.remove(next)
            grantTo(next)
        }

        // 5) Avisar a los que siguen esperando de su nueva posición
        notifyPositions()
    }

    /**
     * Arranca una corrutina que termina el turno tras turnSeconds segundos,
     * SOLO si el token sigue siendo el mismo (el piloto no ha cambiado mientras tanto).
     */
    private fun startTimer(token: String) {
        timerJob = scope.launch {
            // delay trabaja en milisegundos
            delay(turnSeconds * 1000)

            // Aquí SÍ se usa withLock: esta corrutina se ejecuta más tarde,
            // fuera del lock con el que se llamó a startTimer
            mutex.withLock {
                if (currentPilotToken == token) {
                    endTurn("TIMEOUT")
                }
            }
        }
    }

    /**
     * Avisa a cada usuario en espera de su posición actual (1 = el siguiente).
     */
    private fun notifyPositions() {
        usersWaiting.forEachIndexed { index, user ->
            // index empieza en 0, las posiciones en 1
            onEvent(user, "QUEUED;POSITION:${index + 1}")
        }
    }
}