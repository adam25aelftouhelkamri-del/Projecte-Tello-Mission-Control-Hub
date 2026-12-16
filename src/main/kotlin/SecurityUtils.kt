import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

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
