import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object PasswordUtils {
    private const val SALT_BYTES = 16
    private val random = SecureRandom()
    private val enc = Base64.getEncoder()
    private val dec = Base64.getDecoder()

    data class HashedPassword(val salt: String, val hash: String)

    // 1) SHA-256 + salt aleatoria por usuario
    fun hashPassword(password: String): HashedPassword {
        val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        return HashedPassword(enc.encodeToString(salt), enc.encodeToString(sha256(salt, password)))
    }

    // 2) Verificación de credenciales (comparación en tiempo constante)
    fun verifyCredentials(password: String, stored: HashedPassword): Boolean {
        val salt = dec.decode(stored.salt)
        val expected = dec.decode(stored.hash)
        return MessageDigest.isEqual(sha256(salt, password), expected)
    }

    private fun sha256(salt: ByteArray, password: String): ByteArray =
        MessageDigest.getInstance("SHA-256").run {
            update(salt)
            digest(password.toByteArray(Charsets.UTF_8))
        }
}

// 3) Gestor de tokens de sesión
class SessionTokenManager(
    private val ttlMillis: Long = 5 * 60_000L,
    private val allowedCommands: Set<String> = setOf("takeoff", "land"),
    private val clock: () -> Long = System::currentTimeMillis
) {
    private data class Session(val userId: String, val expiresAt: Long)
    private val sessions = ConcurrentHashMap<String, Session>()

    sealed class Result {
        data class Valid(val command: String, val userId: String) : Result()
        data class Invalid(val reason: String) : Result()
    }

    fun issueToken(userId: String): String {
        purgeExpired()
        val token = UUID.randomUUID().toString()
        sessions[token] = Session(userId, clock() + ttlMillis)
        return token
    }

    fun revoke(token: String) { sessions.remove(token.lowercase()) }

    fun validateOrder(order: String): Result {
        val match = ORDER_REGEX.matchEntire(order.trim())
            ?: return Result.Invalid("Formato inválido")
        val (command, token) = match.destructured
        if (command !in allowedCommands) return Result.Invalid("Comando no permitido")
        val key = token.lowercase()
        val session = sessions[key] ?: return Result.Invalid("Token desconocido")
        if (clock() > session.expiresAt) {
            sessions.remove(key)
            return Result.Invalid("Token expirado")
        }
        return Result.Valid(command, session.userId)
    }

    private fun purgeExpired() {
        val now = clock()
        sessions.entries.removeIf { it.value.expiresAt < now }
    }

    companion object {
        private val ORDER_REGEX = Regex(
            "^COMMAND:([a-z_]+);TOKEN:([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})$"
        )
    }
}

fun main() {
    val stored = PasswordUtils.hashPassword("secreto")
    println(PasswordUtils.verifyCredentials("secreto", stored))   // true
    println(PasswordUtils.verifyCredentials("otra", stored))      // false

    val mgr = SessionTokenManager()
    val token = mgr.issueToken("piloto1")
    println(mgr.validateOrder("COMMAND:takeoff;TOKEN:$token"))    // Valid(takeoff, piloto1)
    println(mgr.validateOrder("COMMAND:takeoff;TOKEN:${UUID.randomUUID()}")) // Invalid(Token desconocido)
}
