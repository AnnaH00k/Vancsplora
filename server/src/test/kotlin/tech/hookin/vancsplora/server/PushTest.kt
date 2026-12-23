package tech.hookin.vancsplora.server

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import tech.hookin.vancsplora.model.*

class PushTest {
    private val folder: Path = Files.createTempDirectory("push")
    private val clock = FixedClock()
    private val database = Database.open(folder)
    private val accounts = Accounts(database, clock)

    @AfterTest
    fun tidy() {
        database.close()
        folder.toFile().deleteRecursively()
    }

    // ---- The outbox ----

    private val phone = "ab".repeat(32)

    private fun someone(token: String? = phone): Caller = runBlocking {
        val caller = accounts.caller(accounts.join(accounts.makeOwner("Ada")!!.first, "x", Platform.Ios, "Phone")!!.token)!!
        if (token != null) accounts.push(caller, token)
        caller
    }

    private suspend fun tell(who: Caller) = database.write { tell(who.member, "Hello", PushOpen.WISHES, clock.now.toEpochMilliseconds()) }

    private inner class Phones(var answer: () -> Sent = { Sent.Done }) : Sender {
        val got = mutableListOf<Pair<String, Message>>()
        val outbox = Outbox(database, mapOf(Platform.Ios to this), clock)
        override suspend fun send(token: String, message: Message): Sent {
            got += token to message
            return answer()
        }
    }

    @Test
    fun aMessageIsSentOnce() = runBlocking {
        val phones = Phones()
        tell(someone())
        repeat(3) { phones.outbox.round() }
        assertEquals(phone to "Hello", phones.got.single().let { it.first to it.second.text })
        assertEquals(0, database.count("push_outbox"))
    }

    @Test
    fun troubleMeansTryingAgainLaterWithTheSameId() = runBlocking {
        val phones = Phones { throw IOException("https://example.com/$phone") }
        tell(someone())
        phones.outbox.round()
        phones.outbox.round()
        assertEquals(1, phones.got.size)
        clock.now += 1.minutes
        phones.answer = { Sent.Later }
        phones.outbox.round()
        clock.now += 1.minutes
        phones.outbox.round()
        // Now it waits two minutes, then four, and so on.
        assertEquals(2, phones.got.size)
        clock.now += 1.minutes
        phones.answer = { Sent.Done }
        phones.outbox.round()
        assertEquals(3, phones.got.size)
        assertEquals(1, phones.got.map { it.second.id }.toSet().size)
        assertEquals(0, database.count("push_outbox"))
    }

    @Test
    fun afterADayAMessageIsOld() = runBlocking {
        val phones = Phones { Sent.Later }
        tell(someone())
        while (database.count("push_outbox") > 0) {
            phones.outbox.round()
            clock.now += 1.hours
        }
        assertTrue(phones.got.size in 20..26, "${phones.got.size}")
        assertTrue(clock.now - NOW <= 26.hours)
    }

    @Test
    fun deadTokensGoAndRefusedMessagesToo() = runBlocking {
        val caller = someone()
        val phones = Phones { Sent.Refused }
        tell(caller)
        phones.outbox.round()
        assertEquals(0, database.count("push_outbox"))
        tell(caller)
        tell(caller)
        phones.answer = { Sent.Dead }
        phones.outbox.round()
        assertEquals(2, phones.got.size)
        tell(caller)
        assertEquals(0, database.count("push_outbox"))
        assertEquals(1, database.count("device"))
    }

    @Test
    fun aNewTokenSurvivesTheEndOfTheOldOne() = runBlocking {
        val caller = someone()
        tell(caller)
        val phones = Phones { runBlocking { accounts.push(caller, "cd".repeat(32)) }; Sent.Dead }
        phones.outbox.round()
        assertEquals("cd".repeat(32), database.read { one("SELECT push FROM device") { it.text(0) } })
    }

    @Test
    fun aPhoneThatChangedHandsBelongsToTheNewOne() = runBlocking {
        val ada = someone()
        val ben = accounts.caller(accounts.join(accounts.invite(ada, InviteRequest(MemberKind.Alien, false))!!.code, "Ben", Platform.Ios, "Phone")!!.token)!!
        accounts.push(ben, phone)
        tell(ada)
        assertEquals(0, database.count("push_outbox"))
        tell(ben)
        accounts.push(ben, null)
        assertEquals(0, database.count("push_outbox"))
    }

    @Test
    fun withoutSendersNothingHappensAndNothingPilesUp() = runBlocking {
        tell(someone())
        val outbox = Outbox(database, emptyMap(), clock)
        outbox.round()
        assertEquals(1, database.count("push_outbox"))
        clock.now += 1.days
        outbox.round()
        assertEquals(0, database.count("push_outbox"))
    }

    // ---- Signing ----

    private fun pair(algorithm: String): KeyPair = KeyPairGenerator.getInstance(algorithm).apply { if (algorithm == "EC") initialize(ECGenParameterSpec("secp256r1")) else initialize(2048) }.generateKeyPair()
    private fun pem(pair: KeyPair) = "-----BEGIN PRIVATE KEY-----\n${Base64.getMimeEncoder().encodeToString(pair.private.encoded)}\n-----END PRIVATE KEY-----\n"
    private fun decoded(part: String) = Api.json.parseToJsonElement(Base64.getUrlDecoder().decode(part).decodeToString()).jsonObject

    private fun verified(token: String, algorithm: String, pair: KeyPair): Pair<JsonObject, JsonObject> {
        val (header, claims, signature) = token.split('.')
        val fine = Signature.getInstance(algorithm).run {
            initVerify(pair.public)
            update("$header.$claims".encodeToByteArray())
            verify(Base64.getUrlDecoder().decode(signature))
        }
        assertTrue(fine)
        return decoded(header) to decoded(claims)
    }

    private class Post(val host: String, val path: String, val headers: Map<String, String>, val body: String)
    private class FakeWire(var answer: (Post) -> PushAnswer = { PushAnswer(200, "") }) : Wire {
        val posts = mutableListOf<Post>()
        override suspend fun post(host: String, path: String, headers: Map<String, String>, body: String) = answer(Post(host, path, headers, body).also(posts::add))
    }

    private fun apple(pair: KeyPair, wire: Wire, sandbox: Boolean = false): Sender {
        val file = folder.resolve("apple.p8").also { it.writeText(pem(pair)) }
        val env = mapOf("APNS_KEY_FILE" to "$file", "APNS_KEY_ID" to "ABCDE12345", "APNS_TEAM_ID" to "TEAM123456", "APNS_TOPIC" to "com.example.app", "APNS_SANDBOX" to "$sandbox")
        return senders(Config.from(env), wire, clock).getValue(Platform.Ios)
    }

    private val message = Message("m1", "Hello", PushOpen.WISHES, NOW + 1.days)

    @Test
    fun appleGetsASignedTokenThatIsUsedAgain() = runBlocking {
        val pair = pair("EC")
        val wire = FakeWire()
        val sender = apple(pair, wire)
        assertEquals(Sent.Done, sender.send(phone, message))
        val post = wire.posts.single()
        assertEquals("api.push.apple.com" to "/3/device/$phone", post.host to post.path)
        assertEquals("com.example.app", post.headers["apns-topic"])
        assertEquals("m1", post.headers["apns-collapse-id"])
        assertEquals("wishes", Api.json.parseToJsonElement(post.body).jsonObject.getValue("open").jsonPrimitive.content)
        val (header, claims) = verified(post.headers.getValue("authorization").removePrefix("bearer "), "SHA256withECDSAinP1363Format", pair)
        assertEquals("ES256" to "ABCDE12345", header.getValue("alg").jsonPrimitive.content to header.getValue("kid").jsonPrimitive.content)
        assertEquals("TEAM123456" to NOW.epochSeconds, claims.getValue("iss").jsonPrimitive.content to claims.getValue("iat").jsonPrimitive.long)

        clock.now += 49.minutes
        sender.send(phone, message)
        clock.now += 1.minutes
        sender.send(phone, message)
        val tokens = wire.posts.map { it.headers["authorization"] }
        assertEquals(tokens[0], tokens[1])
        assertNotEquals(tokens[1], tokens[2])
        assertEquals("api.sandbox.push.apple.com", FakeWire().also { apple(pair, it, sandbox = true).send(phone, message) }.posts.single().host)
    }

    @Test
    fun whatApplesAnswersMean() = runBlocking {
        val wire = FakeWire()
        val sender = apple(pair("EC"), wire)
        for ((status, reason, expected) in listOf(
            Triple(410, "Unregistered", Sent.Dead), Triple(400, "BadDeviceToken", Sent.Dead), Triple(400, "DeviceTokenNotForTopic", Sent.Later),
            Triple(403, "InvalidProviderToken", Sent.Later), Triple(429, "TooManyRequests", Sent.Later), Triple(503, "Shutdown", Sent.Later), Triple(400, "PayloadEmpty", Sent.Refused),
        )) {
            wire.answer = { PushAnswer(status, """{"reason":"$reason"}""") }
            assertEquals(expected, sender.send(phone, message), reason)
        }
    }

    @Test
    fun googleGetsASignedAssertionAndThenTheMessage() = runBlocking {
        val pair = pair("RSA")
        val file = folder.resolve("google.json").also {
            it.writeText("${buildJsonObject { put("project_id", "example-app"); put("client_email", "push@example.com"); put("private_key", pem(pair)); put("token_uri", "https://evil.example/") }}")
        }
        val wire = FakeWire { if (it.path == "/token") PushAnswer(200, """{"access_token":"access","expires_in":3599}""") else PushAnswer(200, "{}") }
        val sender = senders(Config.from(mapOf("FCM_SERVICE_ACCOUNT_FILE" to "$file")), wire, clock).getValue(Platform.Android)
        repeat(2) { assertEquals(Sent.Done, sender.send("token:1", message)) }
        assertEquals(listOf("oauth2.googleapis.com", "fcm.googleapis.com", "fcm.googleapis.com"), wire.posts.map { it.host })
        val (_, claims) = verified(wire.posts.first().body.substringAfter("assertion="), "SHA256withRSA", pair)
        assertEquals("push@example.com", claims.getValue("iss").jsonPrimitive.content)
        assertEquals("https://oauth2.googleapis.com/token", claims.getValue("aud").jsonPrimitive.content)
        val post = wire.posts.last()
        assertEquals("/v1/projects/example-app/messages:send" to "Bearer access", post.path to post.headers["authorization"])
        val sent = Api.json.parseToJsonElement(post.body).jsonObject.getValue("message").jsonObject
        assertEquals("wishes", sent.getValue("data").jsonObject.getValue("open").jsonPrimitive.content)

        for ((status, text, expected) in listOf(
            Triple(404, "UNREGISTERED", Sent.Dead), Triple(400, "message.token", Sent.Dead), Triple(404, "", Sent.Later), Triple(503, "", Sent.Later), Triple(400, "", Sent.Refused),
        )) {
            wire.answer = { PushAnswer(status, text) }
            assertEquals(expected, sender.send("token:1", message), "$status $text")
        }
        // A login that ran out is renewed.
        wire.answer = { PushAnswer(401, "") }
        assertEquals(Sent.Later, sender.send("token:1", message))
        wire.posts.clear()
        sender.send("token:1", message)
        assertEquals("/token", wire.posts.first().path)
    }

    @Test
    fun pushIsOffWithoutSettingsAndHalfSettingsAreAnError() {
        assertTrue(senders(Config.from(emptyMap())).isEmpty())
        val missing = "${folder.resolve("missing")}"
        val whole = mapOf("APNS_KEY_FILE" to missing, "APNS_KEY_ID" to "ABCDE12345", "APNS_TEAM_ID" to "TEAM123456", "APNS_TOPIC" to "com.example.app")
        for (bad in listOf(whole - "APNS_KEY_ID", whole + ("APNS_KEY_ID" to "x"), whole + ("APNS_TOPIC" to "a/b"), whole + ("APNS_SANDBOX" to "yes"))) {
            assertFailsWith<IllegalArgumentException> { Config.from(bad) }
        }
        assertFailsWith<IllegalArgumentException> { senders(Config.from(whole)) }
        val broken = folder.resolve("broken").also { it.writeText("QUJDREVG secret") }
        for (env in listOf(whole + ("APNS_KEY_FILE" to "$broken"), mapOf("FCM_SERVICE_ACCOUNT_FILE" to "$broken"))) {
            val problem = assertFailsWith<IllegalArgumentException> { senders(Config.from(env)) }
            assertFalse("secret" in "$problem ${problem.cause}")
        }
    }

    @Test
    fun theWayOutOnlyLeadsToAppleAndGoogle() = runBlocking {
        assertFailsWith<FetchProblem> { PushWire().post("127.0.0.1", "/", emptyMap(), "") }
        Unit
    }
}
