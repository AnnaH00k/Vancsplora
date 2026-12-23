package tech.hookin.vancsplora.server

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import tech.hookin.vancsplora.model.InviteCode
import tech.hookin.vancsplora.model.JoinRequest

/** What only one person may know. The server keeps [hash]es, so a stolen database signs nobody in. */
internal object Secrets {
    private val random = SecureRandom()
    private val base64 = Base64.getUrlEncoder().withoutPadding()

    /** Signs one phone in. 32 random bytes, 43 characters. */
    fun token(): String = base64.encodeToString(ByteArray(32).also(random::nextBytes))
    val TOKEN = Regex("[A-Za-z0-9_-]{43}")

    fun code(): String = letters(InviteCode.LENGTH)

    /** Not secret, but still not to be guessed. Easy to type for the commands. */
    fun id(): String = letters(ID_LENGTH).lowercase()
    val ID = Regex("[a-z2-9]{16}")
    private const val ID_LENGTH = 16

    /** Short enough to say on the phone. It protects nothing by itself, only together with a code and few attempts. */
    fun pin(): String = String(CharArray(JoinRequest.PIN_LENGTH) { '0' + random.nextInt(10) })

    /** Slow on purpose: a stolen database would otherwise give away a million possible PINs in a moment. */
    fun hashPin(member: String, pin: String): String {
        if (pin.length != JoinRequest.PIN_LENGTH) return ""
        val spec = PBEKeySpec(pin.toCharArray(), member.encodeToByteArray(), 200_000, 256)
        return base64.encodeToString(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded)
    }

    /** 32 letters go evenly into every random number, so none is more likely than another. */
    private fun letters(count: Int) = String(CharArray(count) { InviteCode.LETTERS[random.nextInt(InviteCode.LETTERS.length)] })

    /** Fast is fine here: with 100 random bits or more there is nothing to try out. */
    fun hash(secret: String): String = base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(secret.encodeToByteArray()))
}
