package tech.hookin.vancsplora.server

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.slf4j.LoggerFactory
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.model.Kept as Item

/** Events that tests can change. */
internal class SomeEvents(var list: List<CityEvent> = listOf(concert("first"))) : Data {
    override fun events() = list
    override fun places() = null
    override fun weather() = null
    override fun surf() = null
    override fun catalogue() = Catalogue(1)
    override fun health() = Health(true)
}

internal fun concert(name: String, price: String? = "$10") = CityEvent(
    "id-$name", name, "Show", setOf(Topic.Music), LocalDate(2026, 12, 28), venue = "Hall", area = "Vancouver", price = price, url = "https://example.com/$name", source = "Test",
)

class MembersTest {
    private val folder: Path = Files.createTempDirectory("members")
    private val clock = FixedClock()
    private val database = Database.open(folder)
    private val accounts = Accounts(database, clock)
    private val events = SomeEvents()
    private val members = Members(accounts, Keeping(accounts, clock), Searches(database, events, emptyList(), emptyList(), clock), Crew(accounts, clock), HouseholdLists(accounts, clock))

    @AfterTest
    fun tidy() {
        database.close()
        folder.toFile().deleteRecursively()
    }

    private fun api(limits: Limits = Limits(perClient = 10_000, total = 10_000), test: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { api(Config(), events, limits, clock, members = members) { "127.0.0.1" } }
        test()
    }

    private suspend fun ApplicationTestBuilder.ask(
        verb: String, path: String, token: String? = null, body: Any? = null, type: String? = "application/json", address: String = "203.0.113.5", origin: String? = null,
    ): HttpResponse = client.request(path) {
        method = HttpMethod(verb)
        token?.let { header(HttpHeaders.Authorization, "Bearer $it") }
        origin?.let { header(HttpHeaders.Origin, it) }
        header("CF-Connecting-IP", address)
        if (body != null) {
            type?.let { header(HttpHeaders.ContentType, it) }
            setBody(if (body is String) body.encodeToByteArray() else body)
        }
    }

    private suspend inline fun <reified T> HttpResponse.read(): T {
        assertEquals(HttpStatusCode.OK, status, bodyAsText())
        assertEquals("no-store", headers[HttpHeaders.CacheControl])
        return Api.json.decodeFromString(bodyAsText())
    }

    private inline fun <reified T> json(value: T) = Api.json.encodeToString(value)

    // ---- People ----

    private suspend fun ApplicationTestBuilder.join(code: String, name: String, platform: Platform = Platform.Ios, address: String = "203.0.113.5") =
        ask("POST", MemberApi.JOIN, body = json(JoinRequest(code, name, platform, "$name's phone")), address = address)

    private suspend fun owner(): Session = accounts.join(accounts.makeOwner("Ada")!!.first, "x", Platform.Ios, "Phone")!!

    private suspend fun Session.invites(name: String, household: Boolean = false, platform: Platform = Platform.Ios): Session =
        accounts.join(accounts.invite(accounts.caller(token)!!, InviteRequest(MemberKind.Alien, household))!!.code, name, platform, "Phone")!!

    private suspend fun Session.anotherPhone(): Session = accounts.join(accounts.newDevice(account.me).first, "x", Platform.Android, "Tablet")!!

    @Test
    fun invitingJoiningAndWhoKnowsWhom() = api {
        val ada = owner()
        val invite = ask("POST", MemberApi.INVITES, ada.token, json(InviteRequest(MemberKind.Vancouverite, true))).read<Invite>()
        assertEquals(clock.now + 7.days, invite.expires)
        assertNotNull(InviteCode.read(invite.code))
        // Typed the way people do it.
        val ben = join(InviteCode.show(invite.code).lowercase(), " Ben ").read<Session>()
        assertEquals("Ben", ben.account.me.name)
        assertEquals(MemberKind.Vancouverite, ben.account.me.kind)
        assertFalse(ben.account.owner)
        assertEquals(listOf("Ada"), ben.account.household.map { it.name })

        val cleo = ada.invites("Cleo")
        val account = ask("GET", MemberApi.ME, cleo.token).read<Account>()
        assertEquals(emptyList(), account.household)
        assertEquals(listOf("Ada", "Ben"), account.friends.map { it.name })
        val mine = ask("GET", MemberApi.ME, ada.token).read<Account>()
        assertEquals(listOf("Ben") to listOf("Cleo"), mine.household.map { it.name } to mine.friends.map { it.name })
        assertTrue(mine.owner && mine.devices.single().current)
    }

    @Test
    fun aCodeWorksOnceAndNotForever() = api {
        val ada = owner()
        val caller = accounts.caller(ada.token)!!
        val used = accounts.invite(caller, InviteRequest(MemberKind.Alien, false))!!.code
        val old = accounts.invite(caller, InviteRequest(MemberKind.Alien, false))!!.code
        assertEquals(HttpStatusCode.OK, join(used, "Ben").status)
        clock.now += 7.days
        val answers = listOf(used, old, Secrets.code(), "nonsense", "").mapIndexed { i, code -> join(code, "Eve", address = "198.51.100.$i") }
        assertEquals(setOf(HttpStatusCode.NotFound), answers.map { it.status }.toSet())
        assertEquals(1, answers.map { it.bodyAsText() }.toSet().size)
        assertEquals(2, database.count("member"))
    }

    @Test
    fun twoPhonesCannotShareACode() = runBlocking {
        val caller = accounts.caller(owner().token)!!
        // The second one stands for another process, with its own connection.
        Database.open(folder).use { other ->
            val doors = listOf(accounts, Accounts(other, clock))
            repeat(20) { round ->
                val code = accounts.invite(caller, InviteRequest(MemberKind.Alien, false))!!.code
                val joined = (0 until 8).map { i -> async(Dispatchers.IO) { doors[i % 2].join(code, "P$i", Platform.Ios, "Phone") } }.awaitAll().filterNotNull()
                assertEquals(1, joined.size)
                assertEquals(round + 2, database.count("member"))
            }
        }
    }

    @Test
    fun guessingCodesIsSlow() = api {
        val code = accounts.invite(accounts.caller(owner().token)!!, InviteRequest(MemberKind.Alien, false))!!.code
        repeat(5) { assertEquals(HttpStatusCode.NotFound, join(Secrets.code(), "Eve").status) }
        val refused = join(code, "Eve")
        assertEquals(HttpStatusCode.TooManyRequests, refused.status)
        assertNotNull(refused.headers[HttpHeaders.RetryAfter])
        assertEquals(HttpStatusCode.OK, join(code, "Ben", address = "203.0.113.6").status)
        clock.now += 10.minutes
        assertEquals(HttpStatusCode.NotFound, join(Secrets.code(), "Eve").status)
    }

    @Test
    fun guessingFromManyAddressesIsSlowToo() = api(Limits(perClient = 10_000, allJoins = 7)) {
        repeat(7) { assertEquals(HttpStatusCode.NotFound, join(Secrets.code(), "Eve", address = "198.51.100.$it").status) }
        assertEquals(HttpStatusCode.TooManyRequests, join(Secrets.code(), "Eve", address = "198.51.100.99").status)
    }

    // ---- Who may do what ----

    private val everything = listOf(
        "GET" to MemberApi.ME, "PUT" to MemberApi.ME, "DELETE" to MemberApi.ME, "GET" to MemberApi.EXPORT, "POST" to MemberApi.INVITES,
        "DELETE" to "${MemberApi.DEVICES}/aaaaaaaaaaaaaaaa", "PUT" to MemberApi.PUSH, "DELETE" to MemberApi.PUSH, "POST" to MemberApi.SYNC, "GET" to "${MemberApi.CREW}/aaaaaaaaaaaaaaaa", "PUT" to MemberApi.PAGE, "GET" to MemberApi.HUNT, "POST" to MemberApi.HUNT,
        "GET" to MemberApi.REQUESTS, "POST" to MemberApi.REQUESTS, "PUT" to "${MemberApi.REQUESTS}/aaaaaaaaaaaaaaaa",
    )

    @Test
    fun strangersAndRemovedPhonesGetNothing() = api(Limits(perClient = 10_000, wrongTokens = 1_000)) {
        val ada = owner()
        val gone = ada.anotherPhone()
        val id = accounts.caller(gone.token)!!.device
        assertEquals(HttpStatusCode.NoContent, ask("DELETE", "${MemberApi.DEVICES}/$id", ada.token).status)
        for ((verb, path) in everything) {
            for (token in listOf(null, "", Secrets.token(), "x".repeat(43), Secrets.hash(ada.token), gone.token)) {
                val answer = ask(verb, path, token, if (verb == "PUT" || verb == "POST") "{}" else null)
                assertEquals(HttpStatusCode.Unauthorized, answer.status, "$verb $path")
                assertTrue(Api.json.decodeFromString<ApiError>(answer.bodyAsText()).message.isNotBlank())
            }
        }
        assertEquals(HttpStatusCode.OK, ask("GET", MemberApi.ME, ada.token).status)
        assertEquals(1, database.count("device"))
    }

    @Test
    fun webPagesGetNothingHere() = api {
        val ada = owner()
        for ((verb, path) in everything + ("POST" to MemberApi.JOIN) + ("OPTIONS" to MemberApi.ME) + ("OPTIONS" to MemberApi.JOIN) + ("GET" to "http://localhost//v1//me") + ("GET" to "/v1/%6De")) {
            for (origin in listOf("https://vancsplora.fyi", "https://evil.example", "null")) {
                val answer = ask(verb, path, ada.token, if (verb == "PUT" || verb == "POST") "{}" else null, origin = origin)
                assertEquals(HttpStatusCode.Forbidden, answer.status, "$verb $path $origin")
                assertTrue(answer.headers.names().none { it.startsWith("Access-Control", ignoreCase = true) }, "$verb $path $origin")
            }
        }
        assertEquals(1, database.count("member"))
    }

    @Test
    fun othersThingsLookLikeNothing() = api {
        val ada = owner()
        val ben = ada.invites("Ben")
        val adasPhone = accounts.caller(ada.token)!!.device
        val adasIdea = ask("POST", MemberApi.REQUESTS, ada.token, json(NewFeatureRequest("Dark mode"))).read<FeatureRequest>()
        val texts = listOf(adasPhone, "aaaaaaaaaaaaaaaa", "x", "%00").map {
            val answer = ask("DELETE", "${MemberApi.DEVICES}/$it", ben.token)
            assertEquals(HttpStatusCode.NotFound, answer.status)
            answer.bodyAsText()
        }
        assertEquals(1, texts.toSet().size)
        assertEquals(emptyList(), ask("GET", MemberApi.REQUESTS, ben.token).read<List<FeatureRequest>>())
        // Deciding and inviting is for the owner, whether or not the request exists.
        for (id in listOf(adasIdea.id, "aaaaaaaaaaaaaaaa")) {
            assertEquals(HttpStatusCode.Forbidden, ask("PUT", "${MemberApi.REQUESTS}/$id", ben.token, json(FeatureDecision(RequestStatus.Ready))).status)
        }
        assertEquals(HttpStatusCode.Forbidden, ask("POST", MemberApi.INVITES, ben.token, json(InviteRequest(MemberKind.Alien, false))).status)
        assertEquals(HttpStatusCode.NotFound, ask("PUT", "${MemberApi.REQUESTS}/aaaaaaaaaaaaaaaa", ada.token, json(FeatureDecision(RequestStatus.Ready))).status)

        sync(ada, 0, item("tofino"))
        assertEquals(emptyList(), sync(ben, 0).items)
        val export = ask("GET", MemberApi.EXPORT, ben.token).read<Export>()
        assertTrue(export.kept.isEmpty() && export.requests.isEmpty())
    }

    @Test
    fun oneHomeWithABrokenPhoneIsSlowedDownButOthersAreNot() = api(Limits(perClient = 10_000, wrongTokens = 3)) {
        val ada = owner()
        repeat(3) { assertEquals(HttpStatusCode.Unauthorized, ask("GET", MemberApi.ME, Secrets.token()).status) }
        assertEquals(HttpStatusCode.TooManyRequests, ask("GET", MemberApi.ME, Secrets.token()).status)
        assertEquals(HttpStatusCode.OK, ask("GET", MemberApi.ME, ada.token, address = "203.0.113.9").status)
        clock.now += 10.minutes
        assertEquals(HttpStatusCode.OK, ask("GET", MemberApi.ME, ada.token).status)
    }

    @Test
    fun oneMemberHasALimitWhereverTheyAre() = api(Limits(perClient = 10_000, perMember = 4)) {
        val ada = owner()
        repeat(4) { assertEquals(HttpStatusCode.OK, ask("GET", MemberApi.ME, ada.token, address = "203.0.113.$it").status) }
        assertEquals(HttpStatusCode.TooManyRequests, ask("GET", MemberApi.ME, ada.token, address = "203.0.113.77").status)
        clock.now += 1.minutes
        assertEquals(HttpStatusCode.OK, ask("GET", MemberApi.ME, ada.token).status)
    }

    // ---- Bodies ----

    private class Chunked(private val bytes: ByteArray) : OutgoingContent.WriteChannelContent() {
        override val contentType = ContentType.Application.Json
        override suspend fun writeTo(channel: ByteWriteChannel) = channel.writeFully(bytes)
    }

    @Test
    fun bodiesMustBeSmallJson() = api {
        val ada = owner()
        val fine = json(MyDetails("Ada", MemberKind.Alien))
        suspend fun put(body: Any, type: String? = "application/json") = ask("PUT", MemberApi.ME, ada.token, body, type).status
        assertEquals(HttpStatusCode.OK, put(fine))
        assertEquals(HttpStatusCode.OK, put(fine, "application/json; charset=utf-8"))
        for (type in listOf(null, "text/plain", "application/x-www-form-urlencoded", "multipart/form-data")) {
            assertEquals(HttpStatusCode.UnsupportedMediaType, put(fine, type), type)
        }
        val padded = fine + " ".repeat(8 * 1024)
        assertEquals(HttpStatusCode.PayloadTooLarge, put(padded))
        // Without a length in front, so only counting helps.
        assertEquals(HttpStatusCode.PayloadTooLarge, ask("PUT", MemberApi.ME, ada.token, Chunked(padded.encodeToByteArray()), type = null).status)
        assertEquals(HttpStatusCode.OK, ask("PUT", MemberApi.ME, ada.token, Chunked(fine.encodeToByteArray()), type = null).status)
        for (bad in listOf("", "{", "[]", "null", "{}", "\"x\"", """{"name":"Ada","kind":"Robot"}""", """{"name":5}""", "[".repeat(8_000), "\u0000")) {
            assertEquals(HttpStatusCode.BadRequest, put(bad), bad.take(40))
        }
        assertEquals(HttpStatusCode.BadRequest, put(byteArrayOf(0x22, 0xC3.toByte(), 0x28, 0x22)))
        assertEquals(HttpStatusCode.PayloadTooLarge, ask("GET", MemberApi.ME, ada.token, "hello").status)
        assertEquals(HttpStatusCode.PayloadTooLarge, ask("POST", MemberApi.SYNC, ada.token, Chunked(ByteArray(1024 * 1024 + 1) { 32 }), type = null).status)
        assertEquals(HttpStatusCode.BadRequest, ask("POST", MemberApi.SYNC, ada.token, "{\"items\":" + "[".repeat(500_000)).status)
    }

    @Test
    fun everyFieldIsChecked() = api {
        val ada = owner()
        val badNames = listOf("", "  ", "x".repeat(41), "a\u0000b", "a\nb", "a\u202Eb", "a\u009Bb")
        for (name in badNames) {
            assertEquals(HttpStatusCode.BadRequest, ask("PUT", MemberApi.ME, ada.token, json(MyDetails(name, MemberKind.Alien))).status, json(name))
        }
        assertEquals(HttpStatusCode.BadRequest, ask("PUT", MemberApi.ME, ada.token, "{\"name\":\"\\ud800\",\"kind\":\"Alien\"}").status)
        for (start in listOf(GeoPoint(0.0, 0.0), GeoPoint(52.5, 13.4), GeoPoint(49.2, 123.1), GeoPoint(1e300, -123.0))) {
            assertEquals(HttpStatusCode.BadRequest, ask("PUT", MemberApi.ME, ada.token, json(MyDetails("Ada", MemberKind.Alien, start))).status, "$start")
        }
        for (after in listOf("-1", "1.5", "\"x\"", "{}", "99999999999999999999")) {
            assertEquals(HttpStatusCode.BadRequest, ask("POST", MemberApi.SYNC, ada.token, "{\"after\":$after}").status, after)
        }
        assertEquals(HttpStatusCode.BadRequest, ask("POST", MemberApi.SYNC, ada.token, json(SyncRequest(items = (0..200).map { item("$it") }))).status)
        for (text in listOf("", " \n ", "x".repeat(1001), "a\u001B[2Jb")) {
            assertEquals(HttpStatusCode.BadRequest, ask("POST", MemberApi.REQUESTS, ada.token, json(NewFeatureRequest(text))).status, json(text))
        }
        assertEquals("Two\nlines", ask("POST", MemberApi.REQUESTS, ada.token, json(NewFeatureRequest(" Two\r\nlines "))).read<FeatureRequest>().text)
        for (target in listOf(PushTarget(Platform.Ios, "../../x"), PushTarget(Platform.Ios, "ab"), PushTarget(Platform.Android, "a".repeat(64)))) {
            assertEquals(HttpStatusCode.BadRequest, ask("PUT", MemberApi.PUSH, ada.token, json(target)).status, "$target")
        }
        assertEquals(HttpStatusCode.NoContent, ask("PUT", MemberApi.PUSH, ada.token, json(PushTarget(Platform.Ios, "ab".repeat(32)))).status)
        assertEquals(HttpStatusCode.NoContent, ask("DELETE", MemberApi.PUSH, ada.token).status)
    }

    @Test
    fun aHomeIsNeverKept() = api {
        val ada = owner()
        val account = ask("PUT", MemberApi.ME, ada.token, json(MyDetails("Ada", MemberKind.Alien, GeoPoint(49.268123, -123.155456)))).read<Account>()
        assertEquals(Api.snap(GeoPoint(49.268123, -123.155456)), account.start)
        assertEquals(account, ask("GET", MemberApi.ME, ada.token).read())
        assertNull(ask("PUT", MemberApi.ME, ada.token, json(MyDetails("Ada", MemberKind.Alien))).read<Account>().start)
    }

    @Test
    fun thePublicApiStillOnlyReads() = api {
        for (verb in listOf("POST", "PUT", "DELETE", "PATCH")) {
            for (path in listOf(Api.EVENTS, Api.HEALTH, "/", "/v1", "/v1/member", "/v1/me2", "/v1/joined")) assertEquals(HttpStatusCode.MethodNotAllowed, ask(verb, path).status, "$verb $path")
        }
        assertEquals(HttpStatusCode.MethodNotAllowed, ask("PATCH", MemberApi.ME).status)
        assertNull(ask("GET", Api.EVENTS).headers[HttpHeaders.AccessControlAllowOrigin])
        assertEquals("https://vancsplora.fyi", ask("GET", Api.EVENTS, origin = "https://vancsplora.fyi").headers[HttpHeaders.AccessControlAllowOrigin])
    }

    @Test
    fun withoutMembersThereIsNothingToWriteTo() = testApplication {
        application { api(Config(), events, clock = clock) { "127.0.0.1" } }
        assertEquals(HttpStatusCode.MethodNotAllowed, ask("POST", MemberApi.JOIN, body = "{}").status)
        assertEquals(HttpStatusCode.NotFound, ask("GET", MemberApi.ME).status)
    }

    // ---- Keeping phones the same ----

    private fun item(id: String, at: Instant = clock.now, value: JsonElement? = JsonPrimitive(true), kind: KeptKind = KeptKind.Trip) = Item(kind, id, value, at)
    private fun list(name: String) = Api.json.encodeToJsonElement(PlaceList.serializer(), PlaceList("l", name))

    private suspend fun ApplicationTestBuilder.sync(who: Session, after: Long, vararg items: Item): SyncAnswer =
        ask("POST", MemberApi.SYNC, who.token, json(SyncRequest(after, items.toList()))).read()

    @Test
    fun twoPhonesStayTheSame() = api {
        val phone = owner()
        val tablet = phone.anotherPhone()
        val first = sync(phone, 0, item("tofino"), item("l", value = list("Pools"), kind = KeptKind.List))
        assertEquals(listOf("tofino", "l"), first.items.map { it.id })
        val there = sync(tablet, 0)
        assertEquals(first, there)
        // Nothing new means nothing sent, also after asking again.
        assertEquals(SyncAnswer(first.at, emptyList()), sync(phone, first.at))
        assertEquals(first.at, sync(phone, first.at, item("tofino", clock.now - 1.hours)).at)

        // Both change the list. The later change wins although it arrives first.
        val late = item("l", clock.now + 2.minutes, list("Later"), KeptKind.List)
        val early = item("l", clock.now + 1.minutes, list("Earlier"), KeptKind.List)
        clock.now += 5.minutes
        val won = sync(tablet, there.at, late)
        assertEquals(listOf(late), won.items)
        assertEquals(listOf(late), sync(phone, first.at, early).items)

        // Even when the phone that is behind had already seen the winner: it hears about it once more.
        val again = sync(tablet, won.at, early)
        assertEquals(listOf(late), again.items)
        assertTrue(again.at > won.at)

        // A removal travels, and an older change does not bring the thing back.
        val gone = item("tofino", clock.now, null)
        val removed = sync(phone, sync(phone, first.at).at, gone)
        assertEquals(listOf(gone), removed.items)
        assertEquals(listOf(gone), sync(tablet, again.at, item("tofino", clock.now - 1.minutes)).items)
        val back = item("tofino", clock.now + 1.minutes)
        clock.now += 2.minutes
        assertEquals(listOf(back), sync(tablet, removed.at, back).items)
    }

    @Test
    fun twoChangesFromTheSameMomentEndTheSameEverywhere() = api {
        val phone = owner()
        val a = item("l", value = list("A"), kind = KeptKind.List)
        val b = item("l", value = list("B"), kind = KeptKind.List)
        sync(phone, 0, a)
        assertEquals(Sync.later(a, b), sync(phone, 0, b).items.single())
        assertEquals(Sync.later(a, b), sync(phone, 0, a).items.single())
        // To the last digit, or the phones would see another change.
        val exact = item("x", Instant.parse("2026-12-19T01:02:03.123456789Z"))
        assertEquals(exact.changed, sync(phone, 0, exact).items.last().changed)
    }

    @Test
    fun aClockThatIsAheadDoesNotWinForever() = api {
        val phone = owner()
        val ahead = item("l", clock.now + 900.days, list("Ahead"), KeptKind.List)
        val first = sync(phone, 0, ahead)
        assertEquals(clock.now, first.items.single().changed)
        clock.now += 1.minutes
        // Sending it once more changes nothing.
        assertEquals(first.at, sync(phone, first.at, ahead).at)
        assertEquals(list("Now"), sync(phone, 0, item("l", clock.now, list("Now"), KeptKind.List)).items.single().value)
    }

    @Test
    fun longListsComeInPages() = api {
        val phone = owner()
        val all = (1..450).map { item("trip $it") }
        val answers = all.chunked(MemberApi.SYNC_ITEMS).map { sync(phone, 0, *it.toTypedArray()) }
        assertTrue(answers.last().more)
        val seen = mutableListOf<Item>()
        var at = 0L
        do {
            val page = sync(phone, at)
            assertTrue(page.items.size <= MemberApi.SYNC_ITEMS)
            seen += page.items
            at = page.at
        } while (page.more)
        assertEquals(all, seen)
        // Large items make a page end sooner.
        (1..45).map { item("list $it", value = list("x".repeat(31_000)), kind = KeptKind.List) }.chunked(30).forEach { sync(phone, at, *it.toTypedArray()) }
        val first = sync(phone, at)
        assertTrue(first.more && first.items.size in 25..35)
        val second = sync(phone, first.at)
        assertEquals(45, first.items.size + second.items.size)
        assertFalse(second.more)
        assertEquals(495, ask("GET", MemberApi.EXPORT, phone.token).read<Export>().kept.size)
    }

    @Test
    fun whatNoPhoneCouldReadIsLeftOut() = api {
        val phone = owner()
        val good = item("tofino")
        val bad = listOf(
            item("a", value = JsonPrimitive("true")), item("b", value = JsonPrimitive(false)), item("c", value = list("x")),
            item("d", kind = KeptKind.Plan), item("e", kind = KeptKind.Wish, value = list("x")), item("f", kind = KeptKind.Done),
            item("g", kind = KeptKind.List, value = list("x".repeat(MemberApi.MAX_VALUE))), item(""), item("x".repeat(1001)), item("a\u0007"),
            item("i", kind = KeptKind.Film), item("j", kind = KeptKind.Event, value = list("x")),
            item("k", kind = KeptKind.Film, value = Api.json.parseToJsonElement("""{"id":"k","kind":"Movie","name":"K","link":"x","added":"2026-12-24","rating":9}""")),
            item("h", kind = KeptKind.Plan, value = Api.json.parseToJsonElement("""{"id":"h","theme":"Food","stops":[]}""")),
        )
        val answer = sync(phone, 0, *(bad + good).toTypedArray())
        assertEquals(listOf(good), answer.items)
        assertEquals(bad.map { it.key }, answer.refused)
        // From an app that knows more than we do, or from nobody's app.
        val mixed = """{"items":[{"kind":"Friend","id":"x","value":true,"changed":"2026-12-20T10:00:00Z"},5,null,{"kind":"Trip","id":"y","changed":"soon"},
            {"kind":"Trip","id":"whistler","value":true,"changed":"2026-12-20T10:00:00Z"}]}"""
        assertEquals(listOf("tofino", "whistler"), ask("POST", MemberApi.SYNC, phone.token, mixed).read<SyncAnswer>().items.map { it.id })
    }

    @Test
    fun thereIsAnEndToWhatOneMemberCanKeep() = api {
        val phone = owner()
        val caller = accounts.caller(phone.token)!!
        (1..MemberApi.MAX_KEPT).map { item("$it") }.chunked(MemberApi.SYNC_ITEMS).forEach { members.keeping.sync(caller, 0, it) }
        assertEquals(MemberApi.MAX_KEPT, database.count("kept"))
        assertEquals(listOf(KeptKey(KeptKind.Trip, "one more")), sync(phone, 0, item("one more")).refused)
        assertEquals(MemberApi.MAX_KEPT, database.count("kept"))
        // Room is made by removing something.
        var at = 0L
        do { val page = sync(phone, at); at = page.at } while (page.more)
        clock.now += 1.minutes
        val now = sync(phone, at, item("1", value = null), item("one more"))
        assertEquals(listOf("1", "one more"), now.items.map { it.id })
        assertEquals(emptyList(), now.refused)
    }

    @Test
    fun removalsAreForgottenAfterHalfAYear() = api {
        val phone = owner()
        // Removed long ago on a phone that was off: what counts is when we heard of it.
        sync(phone, 0, item("whistler", clock.now - 300.days, null), item("tofino"))
        val backups = Backups(database, folder, clock)
        clock.now += 179.days
        backups.makeOne()
        assertEquals(2, database.count("kept"))
        clock.now += 2.days
        backups.makeOne()
        assertEquals(listOf("tofino"), sync(phone, 0).items.map { it.id })
    }

    @Test
    fun numbersNeverGoBack() = api {
        val ada = owner()
        val ben = ada.invites("Ben")
        val at = sync(ben, 0, item("tofino")).at
        sync(ada, 0, *(1..50).map { item("$it") }.toTypedArray())
        accounts.delete(accounts.caller(ada.token)!!)
        assertTrue(sync(ben, at, item("whistler")).items.map { it.id } == listOf("whistler"))
    }

    @Test
    fun afterAnOlderCopyWasPutBackPhonesStartOver() = api {
        val phone = owner()
        val tablet = phone.anotherPhone()
        val before = sync(phone, 0, item("tofino")).at
        val there = sync(tablet, 0).at
        val copy = database.read { all("SELECT id, synced FROM device") { it.text(0) to it.long(1) } }
        clock.now += 1.hours
        val lost = sync(phone, before, item("whistler")).at
        // What the older copy does not have.
        database.write {
            run("DELETE FROM kept WHERE id = 'whistler'")
            copy.forEach { (id, synced) -> run("UPDATE device SET synced = ? WHERE id = ?", synced, id) }
        }
        // Another phone that comes first does not hide it, and has nothing to start over for.
        clock.now += 1.hours
        assertEquals(listOf("victoria"), sync(tablet, there, item("victoria")).items.map { it.id })
        // Nothing is taken in until the phone has started over, and it hears the same as often as it asks.
        repeat(2) { assertEquals(SyncAnswer(0, emptyList()), sync(phone, lost, item("banff"))) }
        val all = sync(phone, 0)
        assertEquals(listOf("tofino", "victoria"), all.items.map { it.id })
        assertEquals(listOf("whistler"), sync(phone, all.at, item("whistler")).items.map { it.id })
    }

    @Test
    fun forgettingRemovalsDoesNotLookLikeAnOlderCopy() = api {
        val phone = owner()
        val at = sync(phone, 0, item("tofino"), item("whistler", value = null)).at
        clock.now += 181.days
        Backups(database, folder, clock).makeOne()
        assertEquals(SyncAnswer(at, emptyList()), sync(phone, at))
    }

    // ---- Leaving ----

    @Test
    fun signingOutOnlyConcernsThatPhone() = api {
        val phone = owner()
        val tablet = phone.anotherPhone()
        val id = tablet.account.devices.single { it.current }.id
        assertEquals(HttpStatusCode.NoContent, ask("DELETE", "${MemberApi.DEVICES}/$id", tablet.token).status)
        assertEquals(HttpStatusCode.Unauthorized, ask("GET", MemberApi.ME, tablet.token).status)
        assertEquals(1, ask("GET", MemberApi.ME, phone.token).read<Account>().devices.size)
    }

    @Test
    fun deletingAnAccountLeavesNothingBehind() = api {
        val empty = database.tables().associateWith { database.count(it) }
        val ada = owner()
        val ben = ada.invites("Ben")
        val target = accounts.caller(ben.token)!!
        accounts.push(accounts.caller(ada.token)!!, "ab".repeat(32))
        accounts.push(target, "cd".repeat(32))
        val before = database.tables().associateWith { database.count(it) }

        val cleo = ada.invites("Zebulon Quux")
        val caller = accounts.caller(cleo.token)!!
        accounts.push(caller, "ef".repeat(32))
        accounts.update(caller, MyDetails("Zebulon Quux", MemberKind.Alien, GeoPoint(49.27, -123.12)))
        accounts.newDevice(cleo.account.me)
        val wish = Api.json.encodeToJsonElement(Wish.serializer(), Wish("w", SearchQuery("zanzibar")))
        sync(cleo, 0, item("w", kind = KeptKind.Wish, value = wish), item("zebra-trip"))
        events.list += concert("zanzibar")
        members.searches.round()
        val request = accounts.ask(caller, "Quokka mode")!!
        accounts.decide(request.id, RequestStatus.Building)
        members.crew.share(caller, Sharing(Showing.Exact, hiddenFrom = setOf(ben.account.me.id)))
        members.crew.move(caller, GeoPoint(52.52, 13.405))
        members.lists.sync(caller, 0, listOf(Entry("l", kind = ChecklistKind.ToDo, text = "Quagga", made = clock.now), Entry("e", "l", text = "Quark", made = clock.now, done = true)))
        database.write { run("INSERT INTO prepared (member, name, home) VALUES (?, 'Quill', 'Quay')", caller.member) }
        // The test only means something if there is something in every table. The code of the family belongs to nobody.
        val full = database.tables().associateWith { database.count(it) }
        for (table in full.keys - setOf("state", "family")) assertTrue(full.getValue(table) > (before[table] ?: 0) || table == "household" && full.getValue(table) > 2, "$table $full")

        // What others were told about it is not hers, and says nothing about her.
        database.write { run("DELETE FROM push_outbox WHERE device IN (SELECT id FROM device WHERE member <> ?)", caller.member) }
        assertEquals(HttpStatusCode.NoContent, ask("DELETE", MemberApi.ME, cleo.token).status)
        assertEquals(before, database.tables().associateWith { database.count(it) })
        assertEquals(HttpStatusCode.Unauthorized, ask("GET", MemberApi.ME, cleo.token).status)
        assertEquals(listOf("Ben"), ask("GET", MemberApi.ME, ada.token).read<Account>().friends.map { it.name })
        // Not even in unused corners of the files.
        val files = folder.toFile().listFiles()!!.filter { it.isFile }.map { it.readBytes().toString(Charsets.ISO_8859_1) }
        for (word in listOf("Zebulon", "zanzibar", "zebra", "Quokka", "Quagga", "Quark", caller.member)) assertTrue(files.none { word in it }, word)

        // Only the last one to go takes the household along.
        assertEquals(HttpStatusCode.NoContent, ask("DELETE", MemberApi.ME, ada.token).status)
        assertEquals(HttpStatusCode.NoContent, ask("DELETE", MemberApi.ME, ben.token).status)
        assertEquals(empty, database.tables().associateWith { database.count(it) })
    }

    @Test
    fun aHouseholdStaysWhileSomeoneLivesThere() = api {
        val ada = owner()
        val ben = ada.invites("Ben", household = true)
        accounts.delete(accounts.caller(ada.token)!!)
        assertEquals(1, database.count("household"))
        assertEquals(emptyList(), ask("GET", MemberApi.ME, ben.token).read<Account>().household)
        // A new owner knows everyone who is there.
        val eve = accounts.join(accounts.makeOwner("Eve")!!.first, "x", Platform.Ios, "Phone")!!
        assertEquals(listOf("Ben"), eve.account.friends.map { it.name })
    }

    // ---- Feature requests ----

    @Test
    fun requestsReachTheOwnerAndAnswersTheirAuthor() = api {
        val ada = owner()
        val ben = ada.invites("Ben")
        val cleo = ada.invites("Cleo")
        listOf(ada to "aa", ben to "bb").forEach { (who, token) -> ask("PUT", MemberApi.PUSH, who.token, json(PushTarget(Platform.Ios, token.repeat(32)))) }
        val first = ask("POST", MemberApi.REQUESTS, ben.token, json(NewFeatureRequest("Dark mode"))).read<FeatureRequest>()
        clock.now += 1.seconds
        val second = ask("POST", MemberApi.REQUESTS, cleo.token, json(NewFeatureRequest("Skating"))).read<FeatureRequest>()
        assertEquals(listOf(second, first), ask("GET", MemberApi.REQUESTS, ada.token).read())
        assertEquals(listOf(first), ask("GET", MemberApi.REQUESTS, ben.token).read())
        clock.now += 1.hours
        val decided = ask("PUT", "${MemberApi.REQUESTS}/${first.id}", ada.token, json(FeatureDecision(RequestStatus.Approved))).read<FeatureRequest>()
        assertEquals(first.copy(status = RequestStatus.Approved, changed = clock.now), decided)
        // The same again is not news.
        ask("PUT", "${MemberApi.REQUESTS}/${first.id}", ada.token, json(FeatureDecision(RequestStatus.Approved)))
        val waiting = database.read {
            all("SELECT m.name, o.open, o.text FROM push_outbox o JOIN device d ON d.id = o.device JOIN member m ON m.id = d.member ORDER BY o.made, m.name") { it.text(0) to it.text(2) }
        }
        assertEquals(listOf("Ada", "Ada", "Ben"), waiting.map { it.first })
        assertTrue(waiting.none { "Dark" in it.second || "Skating" in it.second })
        repeat(Accounts.MOST_REQUESTS - 1) { accounts.ask(accounts.caller(ben.token)!!, "More") }
        assertEquals(HttpStatusCode.TooManyRequests, ask("POST", MemberApi.REQUESTS, ben.token, json(NewFeatureRequest("One more"))).status)
    }

    @Test
    fun secretsAreNeverStoredOrLogged() = api {
        val log = ListAppender<ILoggingEvent>().apply { start() }
        val root = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
        root.addAppender(log)
        try {
            val ada = owner()
            val invite = accounts.invite(accounts.caller(ada.token)!!, InviteRequest(MemberKind.Alien, false))!!
            ask("PUT", MemberApi.ME, ada.token, """{"name":"Secretname","kind":"nothing"}""")
            ask("POST", MemberApi.SYNC, ada.token, """{"items":[{"kind":"List","id":"Secretlist","value":{"id":5},"changed":"x"}]}""")
            ask("GET", MemberApi.ME, Secrets.token())
            // An error in the middle of everything.
            database.write { run("DROP TABLE kept") }
            assertEquals(HttpStatusCode.InternalServerError, ask("POST", MemberApi.SYNC, ada.token, json(SyncRequest(items = listOf(item("Secrettrip"))))).status)
            database.forget()
            val files = folder.toFile().listFiles()!!.filter { it.isFile }.joinToString { it.readBytes().toString(Charsets.ISO_8859_1) }
            assertFalse(ada.token in files || invite.code in files)
            val logged = log.list.joinToString { "${it.formattedMessage} ${it.throwableProxy?.message}" }
            assertTrue("A request failed" in logged)
            for (secret in listOf(ada.token, invite.code, "Secret", "203.0.113.5", ada.account.me.id)) assertFalse(secret in logged, secret)
        } finally {
            root.detachAppender(log)
        }
    }

    @Test
    fun theLogPatternIsTheSecondGuard() {
        val code = Secrets.code()
        val token = Secrets.token()
        for (secret in listOf(code, InviteCode.show(code), token, "ab".repeat(32), "aGVsbG8gd29ybGQgaGVsbG8gd29ybGQgaGVsbG8gd29ybGQ.eyJhIjoxfQeyJhIjoxfQ.c2ln")) {
            assertFalse(secret in redact("Failed with $secret here"), secret)
            assertTrue(redact("Failed with $secret here").endsWith("here"))
        }
        assertFalse("Secret" in redact("Unexpected token at offset 5\nJSON input: {\"name\":\"Secret\",\n\"b\":\"Secret\"}"))
        assertTrue("at tech.hookin" in redact("JSON input: {\"a\"}\n\tat tech.hookin.vancsplora.server.Web.body(Web.kt:5)"))
        assertFalse("123.155" in redact("""GeoPoint 49.268, -123.155 and {"lat":49.268,"lon":-123.155}"""))
        val usual = "java.sql.SQLException: [SQLITE_BUSY] at tech.hookin.vancsplora.server.DatabaseKt.transaction(Database.kt:190)"
        assertEquals(usual, redact(usual))
        assertNotEquals(token, Secrets.token())
    }
}
