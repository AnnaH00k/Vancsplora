package tech.hookin.vancsplora

import com.russhwolf.settings.Settings
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.coroutines.flow.flowOf
import tech.hookin.vancsplora.data.Beacon
import tech.hookin.vancsplora.data.Compass
import tech.hookin.vancsplora.data.Crew
import tech.hookin.vancsplora.data.Keeper
import tech.hookin.vancsplora.data.Pinboard
import tech.hookin.vancsplora.data.Saved
import tech.hookin.vancsplora.data.Vault
import tech.hookin.vancsplora.data.VaultLocked
import tech.hookin.vancsplora.model.*

internal const val CODE = "ABCDEFGHJKLMNPQRSTUV"

internal class MemoryVault(var token: String? = null, var broken: Boolean = false) : Vault {
    override fun read() = if (broken && token != null) throw VaultLocked() else token
    override fun write(token: String): Boolean { if (!broken) this.token = token; return !broken }
    override fun clear() { token = null }
    /** As on an iPhone, which knows this even before it is unlocked. */
    override var marked = false; private set
    override fun mark() { marked = true }
}

/** A phone at [at], whose owner answers [says] to every question. */
internal class FakeCompass(var says: Compass.Leave = Compass.Leave.WhileOpen, var at: GeoPoint = Geo.DOWNTOWN) : Compass {
    override var leave = Compass.Leave.None
    override val precise = true
    var asked = 0
    /** What the phone does while the app is closed. */
    var awake = Showing.Off
    override suspend fun ask(showing: Showing): Compass.Leave { asked++; leave = says; return leave }
    override suspend fun askAlways(): Compass.Leave { leave = Compass.Leave.Always; return leave }
    override fun openSettings() {}
    override fun follow(showing: Showing) = flowOf(at)
    override fun wake(showing: Showing) { awake = showing }
    override fun whenConnected() {}
}

/** One member with several phones, as [MemberApi] describes the server. It keeps to [Sync.later], and never more than [page] items an answer. */
internal class FakeServer(var page: Int = MemberApi.SYNC_ITEMS) {
    class Asked(val method: HttpMethod, val url: String, val auth: String?, val body: String)

    val asked = mutableListOf<Asked>()
    /** Each with the number of its last change. */
    val kept = LinkedHashMap<KeptKey, Pair<Kept, Long>>()
    private val devices = LinkedHashMap<String, Platform>()
    /** What the one member decided, and the phone that tells. */
    var sharing = Sharing()
    var teller: String? = null
    /** Every position that ever arrived. The real server keeps only the last. */
    val positions = mutableListOf<GeoPoint>()
    /** The lists of the household, each with the number of its last change. */
    val entries = LinkedHashMap<String, Pair<Entry, Long>>()
    private val listsTold = HashMap<String, Long>()
    var entryRoom = MemberApi.MAX_ENTRIES
    /** Answers the live line. */
    var line: (suspend MockRequestHandleScope.() -> HttpResponseData)? = null
    /** The highest number each phone was told. */
    private val told = HashMap<String, Long>()
    private var seq = 0L
    /** How many things fit. */
    var room = MemberApi.MAX_KEPT
    var name = ""
    var start: GeoPoint? = null
    var push: String? = null
    var choice = PageChoice()
    /** What the server says about a search, one after the other. The last one stays. */
    var hunts = mutableListOf(Hunt(false, total = 3))
    var huntsAsked = 0
    /** What others show, as text. */
    var pages = mapOf<String, String>()
    /** Whom someone prepared an account for. */
    var expected = listOf<Member>()
    private val came = HashMap<String, Pair<Member, String>>()
    /** The next one who takes an account never hears that it worked. */
    var loseAnswer = false
    var requests = listOf<FeatureRequest>()
    var up = true
    /** Answers everything in its own way while it is set. */
    var instead: Pair<HttpStatusCode, String>? = null
    /** Runs once, while a sync is on its way back to the phone. */
    var meanwhile: (() -> Unit)? = null
    /** Runs once after the account was read, while the answer is on its way. */
    var whileReadingMe: (suspend () -> Unit)? = null
    /** The same for a list of feature requests. */
    var whileReading: (suspend () -> Unit)? = null

    val syncs get() = asked.filter { it.url.endsWith(MemberApi.SYNC) }
    val live get() = kept.values.map { it.first }.filter { it.value != null }

    val http = HttpClient(MockEngine { request ->
        val asked = Asked(request.method, request.url.toString(), request.headers[HttpHeaders.Authorization], request.body.toByteArray().decodeToString()).also { this@FakeServer.asked += it }
        if (!up) error("No connection")
        if (asked.url.endsWith(MemberApi.LIVE)) line?.let { return@MockEngine it() }
        instead?.let { (status, text) -> return@MockEngine respond(text, status, headersOf(HttpHeaders.Location, "http://elsewhere/")) }
        answer(asked, request.url.encodedPath).also { if (asked.method == HttpMethod.Get && asked.url.endsWith(MemberApi.REQUESTS)) whileReading?.let { whileReading = null; it() } }
            .also { if (asked.method == HttpMethod.Get && asked.url.endsWith(MemberApi.ME)) whileReadingMe?.let { whileReadingMe = null; it() } }
    })

    private fun MockRequestHandleScope.answer(asked: Asked, path: String): HttpResponseData {
        if (path == MemberApi.FAMILY) {
            if (expected.isEmpty() && came.isEmpty() || Api.json.decodeFromString(FamilyCode.serializer(), asked.body).code != CODE) return respond("""{"message":"Not a family."}""", HttpStatusCode.NotFound)
            return json(ListSerializer(Member.serializer()), expected)
        }
        if (path == MemberApi.JOIN) {
            val join = Api.json.decodeFromString(JoinRequest.serializer(), asked.body)
            join.member?.let { id ->
                val person = expected.firstOrNull { it.id == id } ?: came[id]?.takeIf { it.second == join.attempt }?.first ?: return respond("""{"message":"Taken."}""", HttpStatusCode.Conflict)
                if (join.pin != "123456") return respond("""{"message":"Wrong PIN."}""", HttpStatusCode.Forbidden)
                expected = expected - person
                came[id] = person to join.attempt!!
                if (loseAnswer) { loseAnswer = false; error("No connection") }
                val token = "secret-token-${devices.size + 1}"
                devices[token] = join.platform
                name = person.name
                return json(Session.serializer(), Session(token, account(token), Home(Home.Kind.Exact, "1 Example Street", Geo.DOWNTOWN)))
            }
            if (join.code != CODE) return respond("""{"message":"This code does not work."}""", HttpStatusCode.NotFound)
            val token = "secret-token-${devices.size + 1}"
            devices[token] = join.platform
            name = join.name
            return json(Session.serializer(), Session(token, account(token)))
        }
        val token = asked.auth?.removePrefix("Bearer ")
        if (token !in devices) return respond("", HttpStatusCode.Unauthorized)
        fun <T> read(type: KSerializer<T>) = Api.json.decodeFromString(type, asked.body)
        return when {
            path == MemberApi.LISTS -> json(ChecklistAnswer.serializer(), checklists(token!!, read(ChecklistRequest.serializer()))).also { meanwhile?.let { meanwhile = null; it() } }
            path == MemberApi.SHARING -> {
                sharing = read(Sharing.serializer())
                teller = if (sharing.showing == Showing.Off) null else if (sharing.fromHere) token else teller ?: token
                json(Account.serializer(), account(token!!)).also { meanwhile?.let { meanwhile = null; it() } }
            }
            path == MemberApi.POSITION -> {
                if (teller != token) return respond("""{"message":"Not from here"}""", HttpStatusCode.Conflict)
                positions += read(Position.serializer()).point
                respond("", HttpStatusCode.NoContent).also { meanwhile?.let { meanwhile = null; it() } }
            }
            path == MemberApi.CREW -> json(ListSerializer(Seen.serializer()), positions.takeLast(1).map { Seen(account(token!!).me, it, sharing.showing!!, Instant.parse("2027-01-13T20:00:00Z"), true) })
            path == MemberApi.HUNT -> { if (asked.method == HttpMethod.Post) huntsAsked++; json(Hunt.serializer(), if (hunts.size > 1) hunts.removeAt(0) else hunts.first()) }
            path == MemberApi.PAGE -> { choice = read(PageChoice.serializer()); json(Account.serializer(), account(token!!)) }
            path.startsWith("${MemberApi.CREW}/") -> pages[path.substringAfterLast('/')]?.let { respond(it, HttpStatusCode.OK) } ?: respond("""{"message":"Not here"}""", HttpStatusCode.NotFound)
            path == MemberApi.SYNC -> json(SyncAnswer.serializer(), sync(token!!, read(SyncRequest.serializer()))).also { meanwhile?.let { meanwhile = null; it() } }
            path == MemberApi.ME && asked.method == HttpMethod.Get -> json(Account.serializer(), account(token!!))
            path == MemberApi.ME && asked.method == HttpMethod.Put -> { read(MyDetails.serializer()).let { name = it.name; start = it.start }; json(Account.serializer(), account(token!!)) }
            path == MemberApi.ME -> { devices.clear(); kept.clear(); respond("", HttpStatusCode.NoContent) }
            path == MemberApi.PUSH -> { push = if (asked.method == HttpMethod.Put) read(PushTarget.serializer()).token else null; respond("", HttpStatusCode.NoContent) }
            path == MemberApi.REQUESTS && asked.method == HttpMethod.Get -> json(ListSerializer(FeatureRequest.serializer()), requests)
            path == MemberApi.REQUESTS -> {
                val new = FeatureRequest("r${requests.size + 1}", read(NewFeatureRequest.serializer()).text, RequestStatus.Received, account(token!!).me, Instant.parse("2027-01-13T20:00:00Z"))
                requests = listOf(new) + requests
                json(FeatureRequest.serializer(), new)
            }
            path.startsWith(MemberApi.DEVICES) -> { devices.remove(devices.keys.first { idOf(it) == path.substringAfterLast('/') }); respond("", HttpStatusCode.NoContent) }
            else -> respond("""{"message":"Not here"}""", HttpStatusCode.NotFound)
        }
    }

    fun signOutAll() = devices.clear()

    /** As if an older copy of the database had been put back. */
    fun copy(): () -> Unit {
        val (then, heard) = kept.toMap() to told.toMap()
        val (lines, linesHeard) = entries.toMap() to listsTold.toMap()
        // Numbers follow the clock, so new ones are higher than those that got lost.
        return { kept.clear(); kept.putAll(then); told.clear(); told.putAll(heard); entries.clear(); entries.putAll(lines); listsTold.clear(); listsTold.putAll(linesHeard); seq += 1_000 }
    }

    private fun idOf(token: String) = "device" + token.substringAfterLast('-')
    private fun account(token: String) =
        Account(Member("m1", name, MemberKind.Vancouverite), devices = devices.map { (each, platform) -> Device(idOf(each), "Phone", platform, each == token) }, start = start, sharing = sharing.copy(fromHere = teller == token), page = choice)

    private fun sync(token: String, request: SyncRequest): SyncAnswer {
        if (request.after > (told[token] ?: 0)) return SyncAnswer(0, emptyList())
        val refused = mutableListOf<KeptKey>()
        check(request.items.size <= MemberApi.SYNC_ITEMS)
        request.items.forEach { item ->
            val old = kept[item.key]?.first
            if (item.value != null && old?.value == null && live.size >= room) refused += item.key
            else if (old == null || old != item && Sync.later(old, item) == item) kept[item.key] = item to ++seq
        }
        val from = request.after
        val news = kept.values.filter { it.second > from }.sortedBy { it.second }
        val now = news.take(page)
        val at = now.lastOrNull()?.second ?: from
        told[token] = maxOf(at, told[token] ?: 0)
        return SyncAnswer(at, now.map { it.first }, more = news.size > now.size, refused)
    }

    /** Another phone, or someone else in the household. */
    fun write(vararg changed: Entry) = changed.forEach { new -> entries[new.id] = (entries[new.id]?.let { Checklists.merged(it.first, new) } ?: new) to ++seq }

    private fun checklists(token: String, request: ChecklistRequest): ChecklistAnswer {
        if (request.after > (listsTold[token] ?: 0)) return ChecklistAnswer(0, emptyList())
        check(request.entries.size <= MemberApi.SYNC_ITEMS)
        val refused = request.entries.filter { it.id !in entries && !it.gone && entries.values.count { old -> !old.first.gone } >= entryRoom || it.text.length > MemberApi.MAX_ENTRY }
        write(*(request.entries - refused.toSet()).filter { entries[it.id]?.first != it }.toTypedArray())
        val news = entries.values.filter { it.second > request.after }.sortedBy { it.second }
        val now = news.take(page)
        val at = now.lastOrNull()?.second ?: request.after
        listsTold[token] = maxOf(at, listsTold[token] ?: 0)
        return ChecklistAnswer(at, now.map { it.first }, more = news.size > now.size, refused.map { it.id })
    }

    private fun <T> MockRequestHandleScope.json(type: KSerializer<T>, value: T) = respond(Api.json.encodeToString(type, value), headers = headersOf(HttpHeaders.ContentType, "application/json"))
}

/** The time in a test. It moves on with every look, as it does in real life. */
internal class TestClock(private var at: Instant = Instant.parse("2027-01-13T20:00:00Z")) {
    fun now(): Instant { at += 1.minutes; return at }
}

/** A phone with its own storage. [restart] closes the app and opens it again. */
internal class TestPhone(private val server: FakeServer, private val clock: () -> Instant, val settings: Settings = MemorySettings(), val vault: MemoryVault = MemoryVault()) {
    lateinit var saved: Saved
    lateinit var crew: Crew
    lateinit var keeper: Keeper
    lateinit var beacon: Beacon
    lateinit var board: Pinboard
    val compass = FakeCompass()

    init { restart() }

    fun restart() {
        saved = Saved(settings)
        crew = Crew(server.http, settings, vault, "http://test")
        keeper = Keeper(saved, crew, settings, clock)
        beacon = Beacon(crew, compass, settings, clock)
        board = Pinboard(crew, settings, clock)
    }

    suspend fun join() = crew.join(CODE, "Kim", Platform.Android, "Pixel")
    suspend fun joinAndSync() = also { join(); it.keeper.sync() }
}
