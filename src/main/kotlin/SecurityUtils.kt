import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

object PasswordUtils {
    private const val SALT_BYTES = 16
    private val random = SecureRandom()
    private val encoder = Base64.getEncoder()
    private val decoder = Base64.getDecoder()

    data class HashedPassword(val salt: String, val hash: String)

    fun hashPassword(password: String): HashedPassword {
        val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        return HashedPassword(
            salt = encoder.encodeToString(salt),
            hash = encoder.encodeToString(sha256(salt, password))
        )
    }

    fun verifyCredentials(password: String, stored: HashedPassword): Boolean {
        val salt = decoder.decode(stored.salt)
        val expected = decoder.decode(stored.hash)
        return MessageDigest.isEqual(sha256(salt, password), expected)
    }

    private fun sha256(salt: ByteArray, password: String): ByteArray =
        MessageDigest.getInstance("SHA-256").run {
            update(salt)
            digest(password.toByteArray(Charsets.UTF_8))
        }
}

class SessionTokenManager(
    private val turnDurationMs: Long = 60_000L
) {
    private data class ActiveSession(val userId: String, val token: String, val expiresAt: Long)

    @Volatile
    private var activeSession: ActiveSession? = null

    sealed class ValidationResult {
        data class Valid(val command: String, val userId: String) : ValidationResult()
        data class Invalid(val reason: String) : ValidationResult()
    }

    @Synchronized
    fun issueToken(userId: String): String {
        val token = UUID.randomUUID().toString()
        activeSession = ActiveSession(
            userId = userId,
            token = token,
            expiresAt = System.currentTimeMillis() + turnDurationMs
        )
        return token
    }

    @Synchronized
    fun revokeToken() {
        activeSession = null
    }

    @Synchronized
    fun validateOrder(rawMessage: String): ValidationResult {
        val match = ORDER_REGEX.matchEntire(rawMessage.trim())
            ?: return ValidationResult.Invalid("Formato inválido. Esperado: COMMAND:<orden>; TOKEN:<uuid>")

        val command = match.groupValues[1].trim()
        val receivedToken = match.groupValues[2].trim()

        if (command.isEmpty()) {
            return ValidationResult.Invalid("Comando vacío")
        }

        val session = activeSession
            ?: return ValidationResult.Invalid("No hay ningún piloto con turno activo")

        if (System.currentTimeMillis() > session.expiresAt) {
            activeSession = null
            return ValidationResult.Invalid("El turno de 60 segundos ha expirado")
        }

        if (!session.token.equals(receivedToken, ignoreCase = true)) {
            return ValidationResult.Invalid("Token inválido o no corresponde al piloto activo")
        }

        return ValidationResult.Valid(command, session.userId)
    }

    companion object {
        private val ORDER_REGEX = Regex(
            "^COMMAND:([^;]+);\\s*TOKEN:([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})$"
        )
    }
}
