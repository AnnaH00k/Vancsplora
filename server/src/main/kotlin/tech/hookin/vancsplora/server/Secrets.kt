package tech.hookin.vancsplora.server

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import tech.hookin.vancsplora.model.InviteCode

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

    /** 32 letters go evenly into every random number, so none is more likely than another. */
    private fun letters(count: Int) = String(CharArray(count) { InviteCode.LETTERS[random.nextInt(InviteCode.LETTERS.length)] })

    /** Fast is fine here: with 100 random bits or more there is nothing to try out. */
    fun hash(secret: String): String = base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(secret.encodeToByteArray()))
}
