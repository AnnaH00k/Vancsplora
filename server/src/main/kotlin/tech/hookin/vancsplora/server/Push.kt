package tech.hookin.vancsplora.server

import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Duration as JavaDuration
import java.util.Base64
import kotlin.io.path.fileSize
import kotlin.io.path.readText
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.slf4j.LoggerFactory
import tech.hookin.vancsplora.model.Api
import tech.hookin.vancsplora.model.Platform

/** One message to one phone. It says as little as possible, because Apple and Google and anyone near the phone can read it. */
class Message(
    /** The same in every attempt. A phone shows a message that arrives twice only once. */
    val id: String,
    val text: String,
    /** One of [tech.hookin.vancsplora.model.PushOpen]. */
    val open: String,
    val until: Instant,
)

enum class Sent {
    Done,
    /** Not now, but it may work later. */
    Later,
    /** The app is gone from that phone, so its token goes too. */
    Dead,
    /** This message will never be taken. */
    Refused,
}

fun interface Sender { suspend fun send(token: String, message: Message): Sent }

/** Puts a message for every phone of [member] that takes them into the outbox, together with whatever else the transaction does. */
internal fun Tx.tell(member: String, text: String, open: String, now: Long) {
    all("SELECT id FROM device WHERE member = ? AND push IS NOT NULL", member) { it.text(0) }.forEach { device ->
        run("INSERT INTO push_outbox (id, device, text, open, made, next) VALUES (?, ?, ?, ?, ?, ?)", Secrets.id(), device, text, open, now, now)
    }
}

/** Takes messages out of the outbox and sends them, again and again for up to a day. Without [senders] they just run out. */
class Outbox(private val database: Database, private val senders: Map<Platform, Sender>, private val clock: Clock = Clock.System) {
    private val log = LoggerFactory.getLogger("vancsplora.push")

    private class Waiting(val message: Message, val device: String, val token: String, val tries: Int)

    /** Runs until cancelled. The commands put messages into the same outbox, so it has to be looked at. */
    suspend fun run() {
        while (true) {
            try {
                round()
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                log.error("Sending failed ({})", e.javaClass.simpleName)
            }
            delay(LOOK)
        }
    }

    /** Everything that is due now. */
    suspend fun round() {
        val now = clock.now()
        database.write { run("DELETE FROM push_outbox WHERE made <= ?", (now - KEEP).toEpochMilliseconds()) }
        for ((platform, sender) in senders) {
            val due = database.read {
                all(
                    """SELECT o.id, o.text, o.open, o.made, o.device, d.push, o.tries FROM push_outbox o JOIN device d ON d.id = o.device
                        WHERE o.next <= ? AND d.platform = ? AND d.push IS NOT NULL ORDER BY o.next LIMIT $AT_ONCE""",
                    now.toEpochMilliseconds(), platform,
                ) { Waiting(Message(it.text(0), it.text(1), it.text(2), Instant.fromEpochMilliseconds(it.long(3)) + KEEP), it.text(4), it.text(5), it.int(6)) }
            }
            for (one in due) attempt(one, sender)
        }
    }

    private suspend fun attempt(one: Waiting, sender: Sender) {
        // Counted before sending: a server that stops in the middle does not start over at once.
        val next = clock.now() + minOf(1.minutes * (1 shl one.tries.coerceAtMost(6)), 60.minutes)
        val ready = database.write { run("UPDATE push_outbox SET tries = tries + 1, next = ? WHERE id = ?", next.toEpochMilliseconds(), one.message.id) > 0 }
        if (!ready) return
        val sent = try {
            sender.send(one.token, one.message)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // Only the kind of error: the message could hold the address, and with it the phone's token.
            log.warn("A message could not be sent ({})", e.javaClass.simpleName)
            Sent.Later
        }
        if (sent == Sent.Later) return
        database.write {
            run("DELETE FROM push_outbox WHERE id = ?", one.message.id)
            // Unless the phone has sent a new token meanwhile.
            if (sent == Sent.Dead && run("UPDATE device SET push = NULL WHERE id = ? AND push = ?", one.device, one.token) > 0) {
                run("DELETE FROM push_outbox WHERE device = ?", one.device)
            }
        }
    }

    companion object {
        private val KEEP = 1.days
        private val LOOK = 15.seconds
        private const val AT_ONCE = 50
    }
}

// ---- The way out ----

class PushAnswer(val status: Int, val text: String)

fun interface Wire { suspend fun post(host: String, path: String, headers: Map<String, String>, body: String): PushAnswer }

/** Java's own HTTP client, because Apple only takes HTTP/2. Https to [HOSTS], no redirects, no proxy, short answers and a time limit. */
class PushWire : Wire {
    private val http by lazy {
        HttpClient.newBuilder().version(HttpClient.Version.HTTP_2).followRedirects(HttpClient.Redirect.NEVER)
            .proxy(HttpClient.Builder.NO_PROXY).connectTimeout(JavaDuration.ofSeconds(10)).build()
    }

    override suspend fun post(host: String, path: String, headers: Map<String, String>, body: String): PushAnswer {
        if (host !in HOSTS) throw FetchProblem("Host not allowed")
        val request = HttpRequest.newBuilder(URI("https", host, path, null)).timeout(JavaDuration.ofSeconds(20))
            .POST(HttpRequest.BodyPublishers.ofString(body)).apply { headers.forEach { (name, value) -> header(name, value) } }.build()
        return withTimeoutOrNull(30.seconds) {
            runInterruptible(Dispatchers.IO) {
                val answer = http.send(request, HttpResponse.BodyHandlers.ofInputStream())
                PushAnswer(answer.statusCode(), answer.body().use { it.readNBytes(MOST) }.decodeToString())
            }
        } ?: throw IOException("Timeout")
    }

    companion object {
        const val APPLE = "api.push.apple.com"
        const val APPLE_SANDBOX = "api.sandbox.push.apple.com"
        const val GOOGLE_LOGIN = "oauth2.googleapis.com"
        const val GOOGLE = "fcm.googleapis.com"
        private val HOSTS = setOf(APPLE, APPLE_SANDBOX, GOOGLE_LOGIN, GOOGLE)
        private const val MOST = 16_384
    }
}

// ---- Apple ----

/** https://developer.apple.com/documentation/usernotifications/sending-notification-requests-to-apns */
class Apns(private val settings: ApnsSettings, private val key: PrivateKey, private val wire: Wire, private val clock: Clock = Clock.System) : Sender {
    private val log = LoggerFactory.getLogger("vancsplora.push")
    private var token: Pair<String, Instant>? = null

    /** Apple wants a token used for at least 20 minutes and at most an hour. */
    internal fun token(): String {
        token?.takeIf { clock.now() - it.second < 50.minutes }?.let { return it.first }
        val now = clock.now()
        val signed = signed(
            "ES256", key, """{"alg":"ES256","kid":"${settings.keyId}"}""", """{"iss":"${settings.teamId}","iat":${now.epochSeconds}}""",
        )
        return signed.also { token = it to now }
    }

    override suspend fun send(token: String, message: Message): Sent {
        val body = buildJsonObject {
            putJsonObject("aps") {
                putJsonObject("alert") { put("title", TITLE); put("body", message.text) }
                put("sound", "default")
            }
            put("open", message.open)
        }
        val answer = wire.post(
            if (settings.sandbox) PushWire.APPLE_SANDBOX else PushWire.APPLE, "/3/device/$token",
            mapOf(
                "authorization" to "bearer ${token()}", "apns-topic" to settings.topic, "apns-push-type" to "alert", "apns-priority" to "10",
                "apns-expiration" to "${message.until.epochSeconds}", "apns-collapse-id" to message.id,
            ),
            "$body",
        )
        if (answer.status == 200) return Sent.Done
        val reason = Regex("\"reason\"\\s*:\\s*\"([A-Za-z]{1,40})\"").find(answer.text)?.groupValues?.get(1).orEmpty()
        log.warn("Apple answered {} {}", answer.status, reason)
        return when {
            answer.status == 410 || reason == "BadDeviceToken" -> Sent.Dead
            answer.status == 403 -> {
                // A new token too soon only makes Apple angrier.
                this.token = this.token?.takeIf { clock.now() - it.second < 20.minutes }
                Sent.Later
            }
            // The wrong bundle id in the settings, not the phone's fault. Or trouble at Apple.
            reason == "DeviceTokenNotForTopic" || answer.status == 429 || answer.status >= 500 -> Sent.Later
            else -> Sent.Refused
        }
    }
}

// ---- Google ----

/** The parts we need of the file that Firebase makes under "Service accounts". */
@Serializable
internal class ServiceAccount(
    @SerialName("project_id") val project: String, @SerialName("client_email") val email: String, @SerialName("private_key") val key: String,
)

@Serializable private class Access(@SerialName("access_token") val token: String, @SerialName("expires_in") val seconds: Long)

/** https://firebase.google.com/docs/cloud-messaging/send/v1-api */
class Fcm internal constructor(private val account: ServiceAccount, private val key: PrivateKey, private val wire: Wire, private val clock: Clock = Clock.System) : Sender {
    private val log = LoggerFactory.getLogger("vancsplora.push")
    private var access: Pair<String, Instant>? = null

    internal fun assertion(): String {
        val now = clock.now().epochSeconds
        val claims = buildJsonObject {
            put("iss", account.email)
            put("scope", "https://www.googleapis.com/auth/firebase.messaging")
            put("aud", "https://${PushWire.GOOGLE_LOGIN}/token")
            put("iat", now)
            put("exp", now + 3600)
        }
        return signed("RS256", key, """{"alg":"RS256","typ":"JWT"}""", "$claims")
    }

    private suspend fun access(): String? {
        access?.takeIf { it.second > clock.now() }?.let { return it.first }
        val answer = wire.post(
            PushWire.GOOGLE_LOGIN, "/token", mapOf("content-type" to "application/x-www-form-urlencoded"),
            "grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion=${assertion()}",
        )
        if (answer.status != 200) {
            log.warn("Google's login answered {}", answer.status)
            return null
        }
        val found = Api.json.decodeFromString(Access.serializer(), answer.text)
        // A header with anything else in it would be refused, with the token in the error.
        if (!found.token.all { it in '!'..'~' }) return null
        return found.token.also { access = it to clock.now() + (found.seconds.coerceIn(0, 3600)).seconds - 5.minutes }
    }

    override suspend fun send(token: String, message: Message): Sent {
        val access = access() ?: return Sent.Later
        val body = buildJsonObject {
            putJsonObject("message") {
                put("token", token)
                putJsonObject("notification") { put("title", TITLE); put("body", message.text) }
                putJsonObject("data") { put("open", message.open) }
                putJsonObject("android") {
                    put("ttl", "${(message.until - clock.now()).inWholeSeconds.coerceAtLeast(0)}s")
                    putJsonObject("notification") { put("tag", message.id) }
                }
            }
        }
        val answer = wire.post(
            PushWire.GOOGLE, "/v1/projects/${account.project}/messages:send",
            mapOf("authorization" to "Bearer $access", "content-type" to "application/json"), "$body",
        )
        if (answer.status == 200) return Sent.Done
        log.warn("Google answered {}", answer.status)
        return when {
            "UNREGISTERED" in answer.text || "SENDER_ID_MISMATCH" in answer.text || (answer.status == 400 && "message.token" in answer.text) -> Sent.Dead
            answer.status == 401 -> Sent.Later.also { this.access = null }
            // 403 and 404 without those words mean that something is wrong with the project or its settings.
            answer.status in setOf(403, 404, 429) || answer.status >= 500 -> Sent.Later
            else -> Sent.Refused
        }
    }
}

private const val TITLE = "Vancsplora"

// ---- Keys and signatures ----

/** What [config] allows. Reads the key files, once. Throws [IllegalArgumentException] in our own words, never with a part of a key. */
internal fun senders(config: Config, wire: Wire = PushWire(), clock: Clock = Clock.System): Map<Platform, Sender> = buildMap {
    config.apns?.let { put(Platform.Ios, Apns(it, privateKey(secretFile(it.file, "APNS_KEY_FILE"), "EC", "APNS_KEY_FILE"), wire, clock)) }
    config.fcmFile?.let { file ->
        val name = "FCM_SERVICE_ACCOUNT_FILE"
        val account = runCatching { Api.json.decodeFromString(ServiceAccount.serializer(), secretFile(file, name)) }.getOrNull()
        require(account != null && Regex("[a-z0-9][a-z0-9-]{3,40}").matches(account.project)) { "$name is not a readable service account file" }
        put(Platform.Android, Fcm(account, privateKey(account.key, "RSA", name), wire, clock))
    }
}

private fun secretFile(file: Path, name: String): String =
    requireNotNull(runCatching { file.takeIf { it.fileSize() < 20_000 }?.readText() }.getOrNull()) { "$name cannot be read" }

internal fun privateKey(pem: String, algorithm: String, name: String): PrivateKey = requireNotNull(
    runCatching {
        val base64 = pem.substringAfter("-----BEGIN PRIVATE KEY-----").substringBefore("-----END PRIVATE KEY-----").filterNot { it.isWhitespace() }
        KeyFactory.getInstance(algorithm).generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64)))
    }.getOrNull(),
) { "$name holds no private key" }

/** A JSON Web Token. */
private fun signed(algorithm: String, key: PrivateKey, header: String, claims: String): String {
    val base64 = Base64.getUrlEncoder().withoutPadding()
    val text = listOf(header, claims).joinToString(".") { base64.encodeToString(it.encodeToByteArray()) }
    val signature = Signature.getInstance(if (algorithm == "ES256") "SHA256withECDSAinP1363Format" else "SHA256withRSA").run {
        initSign(key)
        update(text.encodeToByteArray())
        sign()
    }
    return "$text.${base64.encodeToString(signature)}"
}
