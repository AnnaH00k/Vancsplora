package tech.hookin.vancsplora.server

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.utils.io.readLine
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.listDirectoryEntries
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import tech.hookin.vancsplora.model.*

/** A server with members, and what phones say to it. */
abstract class MemberApiTest {
    protected val folder: Path = Files.createTempDirectory("crew")
    internal val clock = FixedClock()
    protected val database = Database.open(folder)
    protected open val live = Live(pulse = 200.milliseconds, pause = 400.milliseconds)
    protected val accounts by lazy { Accounts(database, clock, live) }
    protected open val members by lazy {
        Members(accounts, Keeping(accounts, clock), Searches(database, SomeEvents(), emptyList(), emptyList(), clock), Crew(accounts, clock), HouseholdLists(accounts, clock))
    }

    @AfterTest
    fun tidy() {
        database.close()
        folder.toFile().deleteRecursively()
    }

    internal fun api(test: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { api(Config(), SomeEvents(), Limits(perClient = 10_000, total = 10_000, wrongTokens = 1_000, perMember = 10_000), clock, members = members) { "127.0.0.1" } }
        test()
    }

    protected suspend fun ApplicationTestBuilder.ask(verb: String, path: String, token: String? = null, body: String? = null, origin: String? = null, from: String? = null): HttpResponse = client.request(path) {
        from?.let { header("CF-Connecting-IP", it) }
        method = HttpMethod(verb)
        token?.let { header(HttpHeaders.Authorization, "Bearer $it") }
        origin?.let { header(HttpHeaders.Origin, it) }
        if (body != null) {
            header(HttpHeaders.ContentType, "application/json")
            setBody(body.encodeToByteArray())
        }
    }

    protected suspend inline fun <reified T> HttpResponse.read(): T {
        assertEquals(HttpStatusCode.OK, status, bodyAsText())
        assertEquals("no-store", headers[HttpHeaders.CacheControl])
        return Api.json.decodeFromString(bodyAsText())
    }

    protected inline fun <reified T> json(value: T) = Api.json.encodeToString(value)

    protected suspend fun owner(): Session = accounts.join(accounts.makeOwner("Ada")!!.first, "x", Platform.Ios, "Phone")!!

    protected suspend fun Session.invites(name: String, household: Boolean = false, kind: MemberKind = MemberKind.Alien): Session =
        accounts.join(accounts.invite(accounts.caller(token)!!, InviteRequest(kind, household))!!.code, name, Platform.Ios, "Phone")!!

    protected suspend fun Session.anotherPhone(): Session = accounts.join(accounts.newDevice(account.me).first, "x", Platform.Android, "Tablet")!!
    protected suspend fun Session.caller(): Caller = accounts.caller(token)!!
    protected val Session.id get() = account.me.id
    protected val Session.phone get() = account.devices.single { it.current }.id

    protected suspend fun ApplicationTestBuilder.share(who: Session, showing: Showing?, vararg hiddenFrom: String): Account =
        ask("PUT", MemberApi.SHARING, who.token, json(Sharing(showing, hiddenFrom.toSet(), fromHere = true))).read()

    protected suspend fun ApplicationTestBuilder.move(who: Session, to: GeoPoint): HttpStatusCode = ask("PUT", MemberApi.POSITION, who.token, json(Position(to))).status
    protected suspend fun ApplicationTestBuilder.crew(who: Session): List<Seen> = ask("GET", MemberApi.CREW, who.token).read()

    /** Someone who belongs to another circle altogether, which only the command line could make. */
    protected suspend fun stranger(name: String, by: Session): Session = by.invites(name).also { new -> database.write { run("DELETE FROM connection WHERE a = ?1 OR b = ?1", new.id) } }

    protected class Ear(val status: CompletableDeferred<HttpResponse>, val events: Channel<String>, val job: Job) {
        suspend fun next(): String = withTimeout(5.seconds) { events.receive() }
        /** The line has ended, and nothing more came. */
        suspend fun ends() = assertTrue(withTimeout(5.seconds) { events.receiveCatching() }.isClosed)
        suspend fun rest(): List<String> = buildList { while (true) add(withTimeoutOrNull(700.milliseconds) { events.receive() } ?: break) }
        suspend fun quiet(time: Duration = 700.milliseconds) = assertNull(withTimeoutOrNull(time) { events.receive() })
    }

    /** Listens until the line ends. What is not an event, a comment or its empty data lets the test fail. */
    protected suspend fun ApplicationTestBuilder.listen(scope: CoroutineScope, who: Session): Ear {
        val answered = CompletableDeferred<HttpResponse>()
        val events = Channel<String>(Channel.UNLIMITED)
        val job = scope.launch {
            client.prepareRequest(MemberApi.LIVE) { header(HttpHeaders.Authorization, "Bearer ${who.token}"); header(HttpHeaders.AcceptEncoding, "gzip") }.execute { response ->
                val lines = response.bodyAsChannel()
                assertEquals(":", lines.readLine())
                answered.complete(response)
                while (true) {
                    val line = lines.readLine() ?: break
                    if (line.startsWith("event: ")) events.send(line.removePrefix("event: ")) else assertTrue(line in setOf(":", "", "data: {}"), line)
                }
            }
            events.close()
        }
        withTimeout(5.seconds) { answered.await() }
        return Ear(answered, events, job)
    }

    protected fun files() = folder.toFile().listFiles()!!.filter { it.isFile }.map { it.readBytes().toString(Charsets.ISO_8859_1) }
    /** The way SQLite writes a number. */
    protected fun bytes(number: Double) = ByteBuffer.allocate(8).putDouble(number).array().toString(Charsets.ISO_8859_1)
    protected fun isInFiles(point: GeoPoint) = files().any { bytes(point.lat) in it || bytes(point.lon) in it }
}

class CrewTest : MemberApiTest() {
    private val kits = GeoPoint(49.268123, -123.155456)
    private val downtown = GeoPoint(49.285613, -123.111512)
    private val berlin = GeoPoint(52.520008, 13.404954)
    private val victoria = GeoPoint(48.4284, -123.3656)

    private val everything = listOf(
        "PUT" to MemberApi.SHARING, "PUT" to MemberApi.POSITION, "GET" to MemberApi.CREW, "POST" to MemberApi.LISTS, "GET" to MemberApi.LIVE,
    )

    // ---- Who may do what ----

    @Test
    fun strangersAndRemovedPhonesGetNothing() = api {
        val ada = owner()
        val gone = ada.anotherPhone()
        assertEquals(HttpStatusCode.NoContent, ask("DELETE", "${MemberApi.DEVICES}/${gone.phone}", ada.token).status)
        for ((verb, path) in everything) for (token in listOf(null, "", Secrets.token(), Secrets.hash(ada.token), gone.token)) {
            assertEquals(HttpStatusCode.Unauthorized, ask(verb, path, token, if (verb == "GET") null else "{}").status, "$verb $path")
        }
        assertEquals(0, live.open)
    }

    @Test
    fun webPagesGetNothing() = api {
        val ada = owner()
        for ((verb, path) in everything + ("GET" to "/v1/me/%6Cive") + ("OPTIONS" to MemberApi.LIVE)) for (origin in listOf("https://vancsplora.fyi", "https://evil.example", "null")) {
            val answer = ask(verb, path, ada.token, if (verb == "GET") null else "{}", origin)
            assertEquals(HttpStatusCode.Forbidden, answer.status, "$verb $path $origin")
            assertTrue(answer.headers.names().none { it.startsWith("Access-Control", ignoreCase = true) })
        }
        assertEquals(0, live.open)
        assertEquals(0, database.count("sharing"))
    }

    // ---- Showing it ----

    @Test
    fun theCrewSeesWhoShowsIt() = api {
        val ada = owner()
        val ben = ada.invites("Ben", household = true)
        val cleo = ada.invites("Cleo")
        assertEquals(Sharing(), ask("GET", MemberApi.ME, ben.token).read<Account>().sharing)
        assertEquals(HttpStatusCode.Conflict, move(ben, kits))
        assertEquals(Sharing(Showing.Exact, fromHere = true), share(ben, Showing.Exact).sharing)
        assertEquals(emptyList(), crew(ada))
        assertEquals(HttpStatusCode.NoContent, move(ben, kits))
        val seen = Seen(ben.account.me, kits, Showing.Exact, clock.now, inTown = true)
        for (who in listOf(ada, ben, cleo)) assertEquals(listOf(seen), crew(who))
        clock.now += 1.hours
        assertEquals(HttpStatusCode.NoContent, move(ben, berlin))
        assertEquals(listOf(seen.copy(point = berlin, at = clock.now, inTown = false)), crew(cleo))
        assertEquals(1, database.count("position"))
        // Changing the name keeps it all.
        val renamed = ask("PUT", MemberApi.ME, ben.token, json(MyDetails("Benno", MemberKind.Alien))).read<Account>()
        assertEquals(Sharing(Showing.Exact, fromHere = true), renamed.sharing)
        assertEquals("Benno", crew(cleo).single().member.name)
    }

    @Test
    fun aStrangerOrSomeoneItIsHiddenFromSeesNothingAtAll() = api {
        val ada = owner()
        val ben = ada.invites("Ben")
        val cleo = ada.invites("Cleo", household = true)
        val eve = stranger("Eve", ada)
        val nothing = ask("GET", MemberApi.CREW, cleo.token).bodyAsText()
        // Only people one knows can be on that list, so it does not tell who else there is.
        val account = share(ben, Showing.Exact, cleo.id, eve.id, ben.id, "nobody", "' OR 1=1 --")
        assertEquals(setOf(cleo.id), account.sharing.hiddenFrom)
        move(ben, kits)
        assertEquals(1, crew(ada).size)
        for (who in listOf(cleo, eve)) assertEquals(nothing, ask("GET", MemberApi.CREW, who.token).bodyAsText())
        assertEquals(Sharing(), ask("GET", MemberApi.ME, cleo.token).read<Account>().sharing)
        // It works one way only, and can be taken back.
        share(cleo, Showing.About)
        move(cleo, downtown)
        assertEquals(listOf("Ben", "Cleo"), crew(ben).map { it.member.name })
        share(ben, Showing.Exact)
        assertEquals(listOf("Ben", "Cleo"), crew(cleo).map { it.member.name })
        // Who joins later sees it too.
        assertEquals(listOf("Ben", "Cleo"), crew(ada.invites("Dora")).map { it.member.name })
    }

    @Test
    fun aPageShowsWhatItsOwnerWants() = api {
        val ada = owner()
        val ben = ada.invites("Ben")
        val eve = stranger("Eve", ada)
        val yes = kotlinx.serialization.json.JsonPrimitive(true)
        val done = Done(
            "d1", kotlinx.datetime.LocalDate(2027, 1, 10), listOf(DoneStop(Stop.Kind.Idea, "lighthouse", "Point Atkinson", point = GeoPoint(49.33, -123.26), activities = setOf(Activity.Hiking))),
            km = 24, low = 10, high = 20, cost = 777, with = "Secret Person",
        )
        ask("POST", MemberApi.SYNC, ben.token, json(SyncRequest(0, listOf(
            Kept(KeptKind.Like, "Hiking", yes, clock.now()), Kept(KeptKind.Trip, "tofino", yes, clock.now()), Kept(KeptKind.Idea, "gone", null, clock.now()),
            Kept(KeptKind.Done, "d1", Api.json.encodeToJsonElement(Done.serializer(), done), clock.now()),
        )))).read<SyncAnswer>()
        val path = "${MemberApi.CREW}/${ben.account.me.id}"
        suspend fun page() = ask("GET", path, ada.token)
        assertEquals(MemberPage(ben.account.me, listOf("Hiking"), LogFigures(1, 1, 24, mapOf("Hiking" to 1))), page().read<MemberPage>())
        val text = page().bodyAsText()
        for (secret in listOf("777", "Secret", "Atkinson", "tofino", "2027", "49.33")) assertTrue(secret !in text, secret)

        assertEquals(PageChoice(figures = false, saved = true), ask("PUT", MemberApi.PAGE, ben.token, json(PageChoice(figures = false, saved = true))).read<Account>().page)
        assertEquals(MemberPage(ben.account.me, trips = listOf("tofino"), ideas = emptyList()), page().read<MemberPage>())
        ask("PUT", MemberApi.PAGE, ben.token, json(PageChoice(figures = false, saved = false))).read<Account>()
        assertEquals(MemberPage(ben.account.me), page().read<MemberPage>())
        // Only for those who know each other.
        val answers = listOf(path, "${MemberApi.CREW}/aaaaaaaaaaaaaaaa").map { ask("GET", it, eve.token) }
        assertEquals(listOf(HttpStatusCode.NotFound, HttpStatusCode.NotFound), answers.map { it.status })
        assertEquals(answers[0].bodyAsText(), answers[1].bodyAsText())
        assertEquals(HttpStatusCode.NotFound, ask("GET", "${MemberApi.CREW}/${eve.account.me.id}", ada.token).status)
    }

    @Test
    fun offDeletesItAtOnce() = api {
        val ada = owner()
        val ben = ada.invites("Ben")
        for (end in listOf(Showing.Off, null)) {
            share(ben, Showing.Exact, ada.id)
            move(ben, berlin)
            assertTrue(isInFiles(berlin))
            assertEquals(Sharing(end, setOf(ada.id)), share(ben, end, ada.id).sharing)
            assertFalse(isInFiles(berlin))
            assertEquals(0, database.count("position"))
            assertEquals(0, database.count("landing WHERE outside IS NOT NULL"))
            assertEquals(HttpStatusCode.Conflict, move(ben, berlin))
            assertEquals(emptyList(), crew(ben))
        }
    }

    @Test
    fun onlyOnePhoneTells() = api {
        val ada = owner()
        val tablet = ada.anotherPhone()
        share(ada, Showing.Exact)
        assertEquals(HttpStatusCode.NoContent, move(ada, kits))
        assertEquals(HttpStatusCode.Conflict, move(tablet, downtown))
        assertEquals(kits, crew(tablet).single().point)
        assertFalse(ask("GET", MemberApi.ME, tablet.token).read<Account>().sharing.fromHere)
        // The last one that asked for it takes over.
        assertTrue(share(tablet, Showing.Exact).sharing.fromHere)
        assertEquals(HttpStatusCode.Conflict, move(ada, kits))
        assertEquals(HttpStatusCode.NoContent, move(tablet, downtown))
        // Any phone can switch it off.
        share(ada, Showing.Off)
        assertEquals(HttpStatusCode.Conflict, move(tablet, downtown))
    }

    @Test
    fun aPlaceGoesWithThePhoneThatToldIt() = api {
        val ada = owner()
        val tablet = ada.anotherPhone()
        val phone = ada.anotherPhone()
        share(phone, Showing.Exact)
        move(phone, kits)
        // Another one makes no difference.
        assertEquals(HttpStatusCode.NoContent, ask("DELETE", "${MemberApi.DEVICES}/${tablet.phone}", ada.token).status)
        assertEquals(1, crew(ada).size)
        assertEquals(HttpStatusCode.NoContent, ask("DELETE", "${MemberApi.DEVICES}/${phone.phone}", ada.token).status)
        assertEquals(emptyList(), crew(ada))
        assertEquals(Sharing(Showing.Off), ask("GET", MemberApi.ME, ada.token).read<Account>().sharing)
        assertFalse(isInFiles(kits))
    }

    @Test
    fun aboutNeverStoresTheExactPoint() = api {
        val ada = owner()
        val ben = ada.invites("Ben")
        share(ben, Showing.About)
        // From an app that forgot to do it itself.
        move(ben, kits)
        assertFalse(isInFiles(kits))
        assertEquals(Api.snap(kits) to Showing.About, crew(ada).single().let { it.point to it.showing })
        // What was exact becomes rough at once, and what is rough does not claim to be exact.
        share(ben, Showing.Exact)
        assertEquals(Showing.About, crew(ada).single().showing)
        move(ben, downtown)
        assertTrue(isInFiles(downtown))
        share(ben, Showing.About)
        assertEquals(Api.snap(downtown) to Showing.About, crew(ada).single().let { it.point to it.showing })
        assertFalse(isInFiles(downtown))
    }

    @Test
    fun onlyTheLastPlaceIsKept() = api {
        val ada = owner()
        share(ada, Showing.Exact)
        move(ada, kits)
        move(ada, downtown)
        assertFalse(isInFiles(kits))
        assertTrue(isInFiles(downtown))
        // Seven copies would be a history as well.
        Backups(database, folder, clock).makeOne()
        val copy = folder.resolve("backups").listDirectoryEntries().single()
        val content = copy.toFile().readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(bytes(downtown.lat) in content || bytes(downtown.lon) in content)
        // Put back, it does not switch on what someone may have switched off since.
        val other = folder.resolve("other").createDirectories()
        Files.copy(copy, other.resolve(Database.FILE))
        Database.open(other).use { old ->
            val accounts = Accounts(old, clock)
            assertEquals(Sharing(), accounts.account(accounts.caller(ada.token)!!).sharing)
        }
        assertEquals(1, crew(ada).size)
    }

    @Test
    fun afterSevenDaysNobodyKnows() = api {
        val ada = owner()
        val ben = ada.invites("Ben")
        share(ben, Showing.Exact)
        move(ben, kits)
        clock.now += 7.days - 1.seconds
        assertEquals(1, crew(ada).size)
        assertNotNull(ask("GET", MemberApi.EXPORT, ben.token).read<Export>().position)
        clock.now += 1.seconds
        assertEquals(emptyList(), crew(ada))
        assertEquals(emptyList(), crew(ben))
        assertNull(ask("GET", MemberApi.EXPORT, ben.token).read<Export>().position)
        Backups(database, folder, clock).makeOne()
        assertEquals(0, database.count("position"))
        assertFalse(isInFiles(kits))
        assertEquals(Showing.Exact, ask("GET", MemberApi.ME, ben.token).read<Account>().sharing.showing)
    }

    @Test
    fun aPlaceMustBeOnEarth() = api {
        val ada = owner()
        share(ada, Showing.Exact)
        for (point in listOf("91,0", "-90.1,0", "0,180.5", "0,-181", "1e999,0", "NaN,0", "\"NaN\",0", "null,0", "0")) {
            val (lat, lon) = point.split(',').let { it[0] to it.getOrNull(1) }
            assertEquals(HttpStatusCode.BadRequest, ask("PUT", MemberApi.POSITION, ada.token, "{\"point\":{\"lat\":$lat${lon?.let { ",\"lon\":$it" }.orEmpty()}}}").status, point)
        }
        assertEquals(HttpStatusCode.BadRequest, ask("PUT", MemberApi.SHARING, ada.token, """{"showing":"Always"}""").status)
        assertEquals(0, database.count("position"))
        for (point in listOf(GeoPoint(-90.0, 180.0), GeoPoint(0.0, 0.0), GeoPoint(-33.86, 151.21))) {
            assertEquals(HttpStatusCode.NoContent, move(ada, point))
            assertEquals(point, crew(ada).single().point)
        }
    }

    @Test
    fun theExportHasOnesOwnPlaceOnly() = api {
        val ada = owner()
        val ben = ada.invites("Ben")
        share(ada, Showing.Exact)
        move(ada, kits)
        assertEquals(crew(ada).single(), ask("GET", MemberApi.EXPORT, ada.token).read<Export>().position)
        assertNull(ask("GET", MemberApi.EXPORT, ben.token).read<Export>().position)
    }

    @Test
    fun placesAndListsStayOutOfTheLog() = api {
        val log = ListAppender<ILoggingEvent>().apply { start() }
        val root = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
        root.addAppender(log)
        try {
            val ada = owner()
            share(ada, Showing.Exact)
            move(ada, kits)
            ask("PUT", MemberApi.POSITION, ada.token, """{"point":{"lat":49.268123,"lon":"x-123.155456"}}""")
            ask("POST", MemberApi.LISTS, ada.token, """{"entries":[{"id":"Secretid","text":5}]}""")
            database.write { run("DROP TABLE position"); run("DROP TABLE entry") }
            val entry = Entry("Secretid", kind = ChecklistKind.ToDo, text = "Secrettext", made = clock.now)
            val answers = listOf(ask("PUT", MemberApi.POSITION, ada.token, json(Position(kits))), ask("POST", MemberApi.LISTS, ada.token, json(ChecklistRequest(entries = listOf(entry)))))
            for (answer in answers) {
                assertEquals(HttpStatusCode.InternalServerError, answer.status)
                assertFalse("49.268" in answer.bodyAsText() || "Secret" in answer.bodyAsText())
            }
            val logged = log.list.joinToString { "${it.formattedMessage} ${it.throwableProxy?.message}" }
            assertTrue("A request failed" in logged)
            for (secret in listOf("49.268", "123.155", "Secret", ada.id)) assertFalse(secret in logged, secret)
        } finally {
            root.detachAppender(log)
        }
        // The second guard, for what a library might write.
        val point = GeoPoint(5.123456, -0.25)
        val entry = Entry("e", "l", text = "Secret \"plan\", twice", made = clock.now)
        for (text in listOf("$point", json(point), "${Position(point)}", "5.123456, -0.25", "lat: 5.123456", "$entry", json(entry))) {
            val safe = redact("Failed with $text")
            assertFalse("5.123456" in safe || "0.25" in safe || "Secret" in safe || "twice" in safe, safe)
        }
    }

    @Test
    fun aTabletDoesNotTakeOverByTheWay() = api {
        val ada = owner()
        val ben = ada.invites("Ben")
        val tablet = ada.anotherPhone()
        share(ada, Showing.Exact)
        assertEquals(HttpStatusCode.NoContent, move(ada, kits))
        suspend fun fromTablet(sharing: Sharing) = ask("PUT", MemberApi.SHARING, tablet.token, json(sharing)).read<Account>().sharing
        // Hiding it from someone, or showing less, works from everywhere.
        assertEquals(Sharing(Showing.About, setOf(ben.id)), fromTablet(Sharing(Showing.About, setOf(ben.id))))
        assertEquals(emptyList(), crew(ben))
        assertEquals(HttpStatusCode.Conflict, move(tablet, downtown))
        assertEquals(HttpStatusCode.NoContent, move(ada, kits))
        assertTrue(fromTablet(Sharing(Showing.About, fromHere = true)).fromHere)
        assertEquals(HttpStatusCode.Conflict, move(ada, kits))
        // When nobody tells, whoever starts does.
        fromTablet(Sharing(Showing.Off))
        assertTrue(ask("PUT", MemberApi.SHARING, ada.token, json(Sharing(Showing.Exact))).read<Account>().sharing.fromHere)
    }

    // ---- An alien has landed ----

    private suspend fun Session.rings(): Session = also { accounts.push(it.caller(), Secrets.hash(it.token).encodeToByteArray().joinToString("") { b -> "%02x".format(b) }) }

    /** Who was told since the last look. */
    private suspend fun told(): List<String> = database.write {
        all("SELECT m.name, o.text, o.open FROM push_outbox o JOIN device d ON d.id = o.device JOIN member m ON m.id = d.member ORDER BY m.name") {
            assertEquals("An alien has landed in Vancouver." to PushOpen.CREW, it.text(1) to it.text(2))
            it.text(0)
        }.also { run("DELETE FROM push_outbox") }
    }

    private suspend fun ApplicationTestBuilder.move(who: Session, to: GeoPoint, after: Duration) {
        clock.now += after
        assertEquals(HttpStatusCode.NoContent, move(who, to))
    }

    @Test
    fun everyoneWhoMaySeeItHearsAboutALandingOnce() = api {
        val ada = owner().rings()
        val zog = ada.invites("Zog").rings()
        ada.invites("Ben", household = true).rings()
        val cleo = ada.invites("Cleo").rings()
        stranger("Eve", ada).rings()
        share(zog, Showing.About, cleo.id)
        move(zog, berlin)
        assertEquals(emptyList(), told())
        move(zog, kits, 12.hours)
        assertEquals(listOf("Ada", "Ben"), told())
        move(zog, downtown, 1.hours)
        // Out and in again within three days is not news, after that it is.
        move(zog, berlin, 12.hours)
        move(zog, kits, 12.hours)
        assertEquals(emptyList(), told())
        move(zog, berlin, 1.days)
        move(zog, kits, 2.days)
        assertEquals(listOf("Ada", "Ben"), told())
        // Switching off and on is no way around it.
        share(zog, Showing.Off)
        share(zog, Showing.Exact)
        move(zog, berlin, 12.hours)
        move(zog, kits, 12.hours)
        assertEquals(emptyList(), told())
    }

    @Test
    fun nobodyIsToldWhenItIsNotKnownThatTheyWereAway() = api {
        val ada = owner().rings()
        val zog = ada.invites("Zog")
        share(zog, Showing.Exact)
        move(zog, kits)
        move(zog, kits, 1.days)
        assertEquals(emptyList(), told())
        // Away, but then switched off: that is forgotten.
        move(zog, berlin, 1.days)
        share(zog, Showing.Off)
        share(zog, Showing.Exact)
        move(zog, kits, 1.days)
        assertEquals(emptyList(), told())
    }

    @Test
    fun aLongSilenceDoesNotHideALanding() = api {
        val ada = owner().rings()
        val zog = ada.invites("Zog")
        share(zog, Showing.Exact)
        move(zog, berlin)
        clock.now += 20.days
        Backups(database, folder, clock).makeOne()
        move(zog, kits)
        assertEquals(listOf("Ada"), told())
    }

    @Test
    fun vancouveritesDoNotLand() = api {
        val ada = owner().rings()
        val ben = ada.invites("Ben", kind = MemberKind.Vancouverite)
        share(ben, Showing.Exact)
        move(ben, berlin)
        move(ben, kits, 1.days)
        assertEquals(emptyList(), told())
        assertEquals(0, database.count("landing"))
    }

    @Test
    fun jumpsAndTheBorderAreNoLandings() = api {
        val ada = owner().rings()
        val zog = ada.invites("Zog")
        share(zog, Showing.Exact)
        // At home here, and the phone is wrong for a moment, or for the first time ever.
        move(zog, berlin)
        repeat(3) { move(zog, kits, 5.minutes) }
        move(zog, berlin, 5.minutes)
        repeat(3) { move(zog, kits, 5.minutes) }
        assertEquals(emptyList(), told())
        // Really in Berlin, and wrong for a moment.
        move(zog, berlin, 1.days)
        move(zog, kits, 5.minutes)
        move(zog, berlin, 5.minutes)
        assertEquals(emptyList(), told())
        // Nearly there, on the way through Victoria, is not there yet. Richmond is, where the airport lies.
        move(zog, berlin, 1.hours)
        move(zog, victoria, 1.days)
        assertEquals(emptyList(), told())
        assertFalse(crew(ada).single().inTown)
        move(zog, GeoPoint(49.1947, -123.1792), 2.hours)
        assertEquals(listOf("Ada"), told())
        assertTrue(crew(ada).single().inTown)
        // Trips over the border, to Bellingham, Whistler and Victoria.
        clock.now += 4.days
        for (trip in listOf(GeoPoint(48.75, -122.48), GeoPoint(50.116, -122.957), victoria)) {
            move(zog, trip, 5.hours)
            move(zog, GeoPoint(49.03, -122.8), 5.hours)
        }
        // And to Seattle, but the phone was wrong.
        move(zog, GeoPoint(47.6, -122.33), 4.hours)
        move(zog, kits, 50.minutes)
        assertEquals(emptyList(), told())
    }

    // ---- Listening ----

    @Test
    fun thoseWhoMaySeeItHearThatSomethingChanged() = api {
        val ada = owner()
        val tablet = ada.anotherPhone()
        val ben = ada.invites("Ben")
        val cleo = ada.invites("Cleo")
        val eve = stranger("Eve", ada)
        coroutineScope {
            val phone = listen(this, ada)
            val ears = listOf(tablet, ben).map { listen(this, it) }
            val deaf = listOf(cleo, eve).map { listen(this, it) }
            share(ada, Showing.Exact, cleo.id)
            // Nothing to see yet, except for one's own other phone.
            assertEquals(LiveEvent.CREW, ears[0].next())
            move(ada, kits)
            ears.forEach { assertEquals(LiveEvent.CREW, it.next()) }
            // Many at once become one right away and one after the pause.
            repeat(10) { move(ada, downtown) }
            ears.forEach { assertTrue(it.rest().size in 1..2) }
            // Someone from whom it is hidden from now on has to look again. After that, nothing.
            share(ada, Showing.Exact, cleo.id, ben.id)
            ears.forEach { assertEquals(LiveEvent.CREW, it.next()) }
            move(ada, kits)
            assertEquals(LiveEvent.CREW, ears[0].next())
            (deaf + ears[1] + phone).forEach { it.quiet() }
            live.stop()
            (deaf + ears + phone).forEach { it.ends() }
        }
    }

    @Test
    fun theOthersHearOfSomeoneNew() = api {
        val ada = owner()
        val ben = ada.invites("Ben")
        val eve = stranger("Eve", ada)
        coroutineScope {
            val (a, b, e) = listOf(ada, ben, eve).map { listen(this, it) }
            ada.invites("Cleo")
            listOf(a, b).forEach { assertEquals(LiveEvent.CREW, it.next()) }
            // Another phone of the same person is nobody new.
            ada.anotherPhone()
            listOf(a, b, e).forEach { it.quiet() }
            live.stop()
        }
    }

    @Test
    fun theLastWordIsNotLost() = api {
        val ada = owner()
        val ben = ada.invites("Ben")
        share(ada, Showing.Exact)
        coroutineScope {
            val ear = listen(this, ben)
            move(ada, kits)
            assertEquals(LiveEvent.CREW, ear.next())
            // Within the pause: it comes, only later.
            move(ada, downtown)
            assertEquals(LiveEvent.CREW, ear.next())
            // Leaving is news as well, and has to end the line of the one who leaves.
            val own = listen(this, ada)
            assertEquals(HttpStatusCode.NoContent, ask("DELETE", MemberApi.ME, ada.token).status)
            own.ends()
            assertEquals(LiveEvent.CREW, ear.next())
            assertEquals(emptyList(), crew(ben))
            live.stop()
        }
    }

    @Test
    fun aVersionOneDatabaseIsBroughtUpToDate() = runBlocking {
        val old = folder.resolve("old").createDirectories()
        val token = Secrets.token()
        Database.open(old, MIGRATIONS.take(1)).use { before ->
            before.write {
                run("INSERT INTO household (id) VALUES ('h')")
                run("INSERT INTO member (id, household, name, kind, owner, made) VALUES ('m', 'h', 'Ada', 'Alien', 1, 5)")
                run("INSERT INTO device (id, member, name, platform, token, seen, made, synced) VALUES ('d', 'm', 'Phone', 'Ios', ?, 5, 5, 77)", Secrets.hash(token))
                run("INSERT INTO kept (member, kind, id, value, changed, stored, seq) VALUES ('m', 'Trip', 'tofino', 'true', '2026-12-20T10:00:00Z', 5, 77)")
                run("UPDATE state SET value = 77 WHERE name = 'seq'")
            }
        }
        Database.open(old).use { now ->
            val accounts = Accounts(now, clock)
            val caller = accounts.caller(token)!!
            assertEquals(Sharing(), accounts.account(caller).sharing)
            assertEquals(listOf("tofino"), Keeping(accounts, clock).sync(caller, 0, emptyList()).items.map { it.id })
            assertEquals(77, Keeping(accounts, clock).sync(caller, 77, emptyList()).at)
            val entry = Entry("l", kind = ChecklistKind.Shopping, text = "Food", made = clock.now)
            assertEquals(listOf(entry), HouseholdLists(accounts, clock).sync(caller, 0, listOf(entry)).entries)
            Crew(accounts, clock).share(caller, Sharing(Showing.Exact))
            assertTrue(Crew(accounts, clock).move(caller, kits))
            assertTrue(accounts.removeDevice(caller, "d"))
            assertEquals(0, now.count("position"))
            assertEquals(1, now.count("sharing WHERE showing = 'Off' AND device IS NULL"))
            assertEquals(MIGRATIONS.size, now.read { one("PRAGMA user_version") { it.int(0) } })
        }
    }
}
