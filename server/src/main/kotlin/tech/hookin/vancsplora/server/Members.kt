package tech.hookin.vancsplora.server

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.decodeURLPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.http.content.suppressCompression
import io.ktor.server.netty.NettyApplicationCall
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.method
import io.ktor.server.routing.route
import io.ktor.utils.io.readBuffer
import io.ktor.utils.io.writeStringUtf8
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.IOException
import kotlinx.io.readByteArray
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.long
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.model.Kept as Item

/** Everything behind the member routes. */
class Members(val accounts: Accounts, val keeping: Keeping, val searches: Searches, val crew: Crew, val lists: HouseholdLists, /** Null when there are no sources to search. */ val hunting: Hunting? = null)

/** An answer that is not the one asked for. [message] is shown to people and never holds anything they sent. */
internal class Refusal(val status: HttpStatusCode, override val message: String, val wait: Duration? = null) : Exception(message)

private const val BODY = 8 * 1024
private const val SYNC_BODY = 1024 * 1024
private const val MAX_PUSH_TOKEN = 4096
/** Lists inside of lists. Ours need fewer than ten, and thousands would crash whoever reads them. */
private const val MAX_DEPTH = 40
private val APPLE_TOKEN = Regex("([0-9a-fA-F]{2}){32,100}")
private val GOOGLE_TOKEN = Regex("[A-Za-z0-9_:.-]{20,$MAX_PUSH_TOKEN}")
private val BEARER = Regex("Bearer (${Secrets.TOKEN.pattern})", RegexOption.IGNORE_CASE)

/** [MemberApi.JOIN], [MemberApi.ME] and what is below, however they are spelled. */
internal fun isForMembers(call: ApplicationCall): Boolean {
    val parts = runCatching { call.request.path().split('/').filter { it.isNotEmpty() }.map { it.decodeURLPart() } }.getOrDefault(emptyList())
    return parts.size >= 2 && parts[0] == "v1" && (parts[1] == "me" || parts[1] == "join")
}

/** Only phones may use these paths. Browsers always say where a page comes from, so a web page gets nothing here, also not ours. Before CORS. */
internal val NoWebPages = createApplicationPlugin("NoWebPages") {
    onCall { call ->
        if (call.request.headers[HttpHeaders.Origin] != null && isForMembers(call)) call.problem(HttpStatusCode.Forbidden, "Web pages may not use this.")
    }
}

/** At most [limit] times in any [period] for each key. */
internal class Allowance(private val limit: Int, private val period: Duration, private val clock: Clock) {
    private val used = HashMap<String, ArrayDeque<Instant>>()

    /** Null when there is one left, otherwise how long to wait. */
    @Synchronized fun wait(key: String): Duration? {
        val since = clock.now() - period
        val times = used[key] ?: return null
        while (times.isNotEmpty() && times.first() <= since) times.removeFirst()
        if (times.isEmpty()) used.remove(key)
        return if (times.size < limit) null else times.first() - since
    }

    /** Like [wait], and counts this one when there is one left. */
    @Synchronized fun take(key: String): Duration? {
        wait(key)?.let { return it }
        if (used.size >= MOST_KEYS) {
            val since = clock.now() - period
            used.values.removeIf { it.last() <= since }
            if (used.size >= MOST_KEYS) return period
        }
        used.getOrPut(key) { ArrayDeque() }.addLast(clock.now())
        return null
    }

    private companion object { const val MOST_KEYS = 5_000 }
}

/** The routes of [MemberApi]. [who] names the address a request comes from, for counting only. */
internal fun Route.memberRoutes(members: Members, limits: Limits, clock: Clock, who: (ApplicationCall) -> String) {
    val accounts = members.accounts
    val joins = Allowance(limits.joins, 10.minutes, clock)
    // A whole family behind one address looks at the names, some of them twice.
    val looks = Allowance(limits.joins * 4, 10.minutes, clock)
    val allJoins = Allowance(limits.allJoins, 10.minutes, clock)
    val allLooks = Allowance(limits.allJoins, 10.minutes, clock)
    val strangers = Allowance(limits.wrongTokens, 10.minutes, clock)
    val each = Allowance(limits.perMember, 1.minutes, clock)
    // A full sync takes many times its size while it is read. One at a time keeps that within the memory we have.
    val heavy = Mutex()

    /** Who is asking, before anything else of the request is looked at. */
    suspend fun ApplicationCall.caller(): Caller {
        val address = who(this)
        strangers.wait(address)?.let { throw Refusal(HttpStatusCode.TooManyRequests, "Too many requests. Try again later.", it) }
        val token = request.headers.getAll(HttpHeaders.Authorization)?.singleOrNull()?.let(BEARER::matchEntire)?.groupValues?.get(1)
        val caller = token?.let { accounts.caller(it) }
        if (caller == null) {
            strangers.take(address)
            throw SignedOut()
        }
        each.take(caller.member)?.let { throw Refusal(HttpStatusCode.TooManyRequests, "Too many requests. Wait a minute.", it) }
        return caller
    }

    fun member(verb: HttpMethod, path: String, handle: suspend ApplicationCall.(Caller) -> Unit) = route(path) {
        method(verb) {
            handle {
                call.noWebPages()
                call.handle(call.caller())
            }
        }
    }

    // For each address and name, so that whoever guesses keeps only themselves waiting.
    val wrongPins = Allowance(5, 15.minutes, clock)
    fun manyPins(wait: Duration) = Refusal(HttpStatusCode.TooManyRequests, "That was a lot of wrong PINs. Try again later.", wait)
    fun tooMany(wait: Duration) = Refusal(HttpStatusCode.TooManyRequests, "That was a lot of attempts. Try again in 10 minutes.", wait)
    fun wrongCode() = Refusal(HttpStatusCode.NotFound, "This code does not work. It may be mistyped, used already or too old.")
    // Only wrong codes count here, so strangers who guess cannot keep the family out.
    suspend fun wrongLook() = allLooks.take("all")?.let(::tooMany) ?: wrongCode()

    route(MemberApi.FAMILY) {
        method(HttpMethod.Post) {
            handle {
                call.noWebPages()
                looks.take(who(call))?.let { throw tooMany(it) }
                val people = accounts.expected(call.read(FamilyCode.serializer()).code) ?: throw wrongLook()
                call.answer(ListSerializer(Member.serializer()), people)
            }
        }
    }
    route(MemberApi.JOIN) {
        method(HttpMethod.Post) {
            handle {
                call.noWebPages()
                val asked = call.read(JoinRequest.serializer())
                (if (asked.member == null) joins.take(who(call)) ?: allJoins.take("all") else looks.take(who(call)))?.let { throw tooMany(it) }
                val member = asked.member
                val guesser = "${who(call)} $member"
                if (member != null) wrongPins.wait(guesser)?.let { throw manyPins(it) }
                val session = if (member == null) accounts.join(asked.code, name(asked.name), asked.platform, name(asked.device)) ?: throw wrongCode()
                else when (val taken = accounts.claim(asked.code, member, asked.pin.orEmpty(), asked.platform, name(asked.device), asked.attempt)) {
                    is Accounts.Taken.Yes -> taken.session
                    Accounts.Taken.Gone -> throw Refusal(HttpStatusCode.Conflict, "Someone has already come as this person. If that was not you, ask the owner for a code.")
                    Accounts.Taken.NotThem -> { wrongPins.take(guesser); throw Refusal(HttpStatusCode.Forbidden, "This PIN does not belong to this name.") }
                    is Accounts.Taken.Wait -> throw manyPins(taken.time)
                    Accounts.Taken.Wrong -> throw wrongLook()
                }
                call.answer(Session.serializer(), session)
            }
        }
    }

    member(HttpMethod.Get, MemberApi.ME) { answer(Account.serializer(), accounts.account(it)) }
    member(HttpMethod.Put, MemberApi.ME) { caller ->
        val asked = read(MyDetails.serializer())
        val start = asked.start?.let { if (isNear(it)) Api.snap(it) else throw bad("The start must be a point in Metro Vancouver.") }
        val account = accounts.update(caller, MyDetails(name(asked.name), asked.kind, start))
        members.searches.remember(caller.member)
        answer(Account.serializer(), account)
    }
    member(HttpMethod.Delete, MemberApi.ME) {
        accounts.delete(it)
        nothing()
    }

    member(HttpMethod.Get, MemberApi.EXPORT) { caller ->
        // Before the first byte goes out, because after that there is no way to say that something went wrong.
        val account = accounts.account(caller)
        val requests = accounts.requests(caller, own = true)
        val position = members.crew.own(caller)
        response.header(HttpHeaders.CacheControl, "no-store")
        respondTextWriter(ContentType.Application.Json) {
            write("""{"account":${Api.json.encodeToString(Account.serializer(), account)},"requests":""")
            write(Api.json.encodeToString(ListSerializer(FeatureRequest.serializer()), requests))
            write(""","made":"${clock.now()}"""")
            if (position != null) write(""","position":${Api.json.encodeToString(Seen.serializer(), position)}""")
            var first = true
            fun <T> pieces(type: KSerializer<T>, items: List<T>) {
                items.forEach { item ->
                    if (!first) write(",")
                    first = false
                    write(Api.json.encodeToString(type, item))
                }
                flush()
            }
            write(",\"kept\":[")
            members.keeping.export(caller) { pieces(Item.serializer(), it) }
            write("],\"lists\":[")
            first = true
            members.lists.export(caller) { pieces(Entry.serializer(), it) }
            write("]}")
        }
    }

    member(HttpMethod.Post, MemberApi.INVITES) { caller ->
        if (!caller.owner) throw Refusal(HttpStatusCode.Forbidden, "Only the owner can invite people.")
        val invite = accounts.invite(caller, read(InviteRequest.serializer()))
            ?: throw Refusal(HttpStatusCode.TooManyRequests, "There are many open invitations already. They run out after 7 days.")
        answer(Invite.serializer(), invite)
    }

    member(HttpMethod.Delete, "${MemberApi.DEVICES}/{id}") { caller ->
        if (!accounts.removeDevice(caller, id())) throw missing()
        nothing()
    }

    member(HttpMethod.Put, MemberApi.PUSH) { caller ->
        val asked = read(PushTarget.serializer())
        if (asked.platform != accounts.platform(caller)) throw bad("This phone joined as another kind of phone.")
        val fine = when (asked.platform) {
            Platform.Ios -> APPLE_TOKEN.matches(asked.token)
            Platform.Android -> GOOGLE_TOKEN.matches(asked.token)
        }
        if (!fine) throw bad("This is not a push token.")
        accounts.push(caller, asked.token)
        nothing()
    }
    member(HttpMethod.Delete, MemberApi.PUSH) {
        accounts.push(it, null)
        nothing()
    }

    member(HttpMethod.Post, MemberApi.SYNC) { caller ->
        val text = text(SYNC_BODY)
        val json = heavy.withLock {
            val (after, items) = changes(text, "items", Item.serializer())
            val answer = members.keeping.sync(caller, after, items)
            if (items.any { it.kind == KeptKind.Wish }) members.searches.remember(caller.member)
            Api.json.encodeToString(SyncAnswer.serializer(), answer)
        }
        response.header(HttpHeaders.CacheControl, "no-store")
        body(json, HttpStatusCode.OK)
    }

    member(HttpMethod.Put, MemberApi.SHARING) { caller -> answer(Account.serializer(), members.crew.share(caller, read(Sharing.serializer()))) }
    member(HttpMethod.Put, MemberApi.POSITION) { caller ->
        val point = read(Position.serializer()).point
        // Also false for what is not a number.
        if (point.lat !in -90.0..90.0 || point.lon !in -180.0..180.0) throw bad("This is not a place on Earth.")
        if (!members.crew.move(caller, point)) throw Refusal(HttpStatusCode.Conflict, "This phone does not show where you are.")
        nothing()
    }
    member(HttpMethod.Get, MemberApi.CREW) { answer(ListSerializer(Seen.serializer()), members.crew.seen(it)) }

    member(HttpMethod.Get, "${MemberApi.CREW}/{id}") { caller ->
        val page = heavy.withLock { members.crew.page(caller, id()) } ?: throw missing()
        answer(MemberPage.serializer(), page)
    }
    member(HttpMethod.Put, MemberApi.PAGE) { answer(Account.serializer(), accounts.choosePage(it, read(PageChoice.serializer()))) }

    member(HttpMethod.Get, MemberApi.HUNT) { answer(Hunt.serializer(), (members.hunting ?: throw missing()).state()) }
    member(HttpMethod.Post, MemberApi.HUNT) { answer(Hunt.serializer(), (members.hunting ?: throw missing()).start()) }

    member(HttpMethod.Post, MemberApi.LISTS) { caller ->
        val text = text(SYNC_BODY)
        val json = heavy.withLock {
            val (after, entries) = changes(text, "entries", Entry.serializer())
            Api.json.encodeToString(ChecklistAnswer.serializer(), members.lists.sync(caller, after, entries))
        }
        response.header(HttpHeaders.CacheControl, "no-store")
        body(json, HttpStatusCode.OK)
    }

    member(HttpMethod.Get, MemberApi.LIVE) { caller ->
        val live = accounts.live
        val line = live.open(caller.member, caller.device) ?: throw Refusal(HttpStatusCode.ServiceUnavailable, "Too many phones are listening.", 1.minutes)
        try {
            // Once more, now that signing out would find the line: it could have happened just before.
            accounts.read(caller) { }
            response.header(HttpHeaders.CacheControl, "no-store")
            // The connection has lost its time limit, so it is not used again.
            response.header(HttpHeaders.Connection, "close")
            suppressCompression()
            mayStayOpen()
            respondBytesWriter(ContentType.Text.EventStream) {
                try {
                    live.talk(line) { writeStringUtf8(it); flush() }
                } catch (_: IOException) {
                    // The phone hung up. That is how most lines end.
                }
            }
        } finally {
            live.end(line)
        }
    }

    member(HttpMethod.Get, MemberApi.REQUESTS) { answer(ListSerializer(FeatureRequest.serializer()), accounts.requests(it)) }
    member(HttpMethod.Post, MemberApi.REQUESTS) { caller ->
        val text = read(NewFeatureRequest.serializer()).text.replace("\r\n", "\n").trim()
        if (text.isEmpty() || text.length > MemberApi.MAX_REQUEST) throw bad("Write 1 to ${MemberApi.MAX_REQUEST} characters.")
        if (!isPlain(text.replace('\n', ' ').replace('\t', ' '))) throw bad("The text has characters that are not allowed.")
        val made = accounts.ask(caller, text) ?: throw Refusal(HttpStatusCode.TooManyRequests, "That was a lot of ideas for one day. Try again tomorrow.")
        answer(FeatureRequest.serializer(), made)
    }
    member(HttpMethod.Put, "${MemberApi.REQUESTS}/{id}") { caller ->
        if (!caller.owner) throw Refusal(HttpStatusCode.Forbidden, "Only the owner can decide this.")
        val status = read(FeatureDecision.serializer()).status
        answer(FeatureRequest.serializer(), accounts.decide(caller, id(), status) ?: throw missing())
    }
}

/**
 * A phone that listens sends nothing, and Netty would take it for one that hangs and cut the line in the middle of the
 * answer. Not in tests, which have no Netty. The name is Ktor's, see NettyChannelInitializer; the test over Netty in ChecklistsTest.kt notices when it changes.
 */
private fun ApplicationCall.mayStayOpen() {
    val pipeline = ((this as? RoutingCall)?.pipelineCall?.engineCall as? NettyApplicationCall)?.context?.pipeline() ?: return
    if (pipeline.get("readTimeout") != null) pipeline.remove("readTimeout")
}

private fun bad(message: String) = Refusal(HttpStatusCode.BadRequest, message)
private fun missing() = Refusal(HttpStatusCode.NotFound, "There is nothing here.")

/** The second guard, in case a path is spelled in a way that [isForMembers] does not see. */
private fun ApplicationCall.noWebPages() {
    if (request.headers[HttpHeaders.Origin] != null) throw Refusal(HttpStatusCode.Forbidden, "Web pages may not use this.")
}

// ---- Reading ----

private fun ApplicationCall.id(): String = parameters["id"]?.takeIf(Secrets.ID::matches) ?: throw missing()

private fun name(text: String): String = text.trim().also {
    if (it.isEmpty() || it.length > MemberApi.MAX_NAME) throw bad("A name needs 1 to ${MemberApi.MAX_NAME} characters.")
    if (!isPlain(it)) throw bad("The name has characters that are not allowed.")
}

private suspend fun <T> ApplicationCall.read(type: KSerializer<T>): T {
    val text = text(BODY)
    // What the reader complains about holds pieces of the text, so it goes no further.
    return runCatching { Api.json.decodeFromString(type, text) }.getOrNull() ?: throw bad("The request could not be read.")
}

/** The body, as long as it is JSON and not longer than [most] bytes, whatever its headers promise. */
private suspend fun ApplicationCall.text(most: Int): String {
    val type = request.headers[HttpHeaders.ContentType]?.let { runCatching { ContentType.parse(it) }.getOrNull() }
    if (type == null || !type.match(ContentType.Application.Json) || request.headers[HttpHeaders.ContentEncoding] != null) {
        throw Refusal(HttpStatusCode.UnsupportedMediaType, "Send plain application/json.")
    }
    val promised = request.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: 0
    val bytes = if (promised > most) null else receiveChannel().readBuffer(most + 1L).readByteArray().takeIf { it.size <= most }
    if (bytes == null) {
        // The rest is not worth waiting for.
        response.header(HttpHeaders.Connection, "close")
        throw Refusal(HttpStatusCode.PayloadTooLarge, "That is too much at once.")
    }
    val text = runCatching { bytes.decodeToString(throwOnInvalidSequence = true) }.getOrNull()
    return text?.takeIf(::isShallow) ?: throw bad("The request could not be read.")
}

/** Checked before anything else reads it, because readers call themselves once per level. */
internal fun isShallow(json: String): Boolean {
    var depth = 0
    var quoted = false
    var i = 0
    while (i < json.length) {
        when (json[i]) {
            '\\' -> if (quoted) i++
            '"' -> quoted = !quoted
            '[', '{' -> if (!quoted && ++depth > MAX_DEPTH) return false
            ']', '}' -> if (!quoted) depth--
        }
        i++
    }
    return true
}

/** A [SyncRequest] or [ChecklistRequest], but an item that cannot be read, perhaps from a newer app, does not take the others with it. */
private fun <T> changes(text: String, name: String, type: KSerializer<T>): Pair<Long, List<T>> {
    val all = runCatching { Api.json.parseToJsonElement(text) as JsonObject }.getOrNull() ?: throw bad("The request could not be read.")
    val after = all["after"]?.let { runCatching { (it as JsonPrimitive).long }.getOrNull() ?: throw bad("\"after\" must be a number.") } ?: 0
    if (after < 0) throw bad("\"after\" must not be below 0.")
    val items = all[name]?.let { it as? JsonArray ?: throw bad("\"$name\" must be a list.") }.orEmpty()
    if (items.size > MemberApi.SYNC_ITEMS) throw bad("Send at most ${MemberApi.SYNC_ITEMS} items at a time.")
    return after to items.mapNotNull { runCatching { Api.json.decodeFromJsonElement(type, it) }.getOrNull() }
}

// ---- Answering ----

private suspend fun <T> ApplicationCall.answer(type: KSerializer<T>, value: T) = send(type, value, Duration.ZERO)

private suspend fun ApplicationCall.nothing() {
    response.header(HttpHeaders.CacheControl, "no-store")
    respond(HttpStatusCode.NoContent)
}

/** Whether a request to a member path may carry this method. The public API only ever reads. */
internal fun mayWrite(call: ApplicationCall): Boolean =
    call.request.httpMethod in setOf(HttpMethod.Post, HttpMethod.Put, HttpMethod.Delete) && isForMembers(call)
