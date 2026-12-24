package tech.hookin.vancsplora.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.russhwolf.settings.Settings
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import tech.hookin.vancsplora.model.*

/**
 * Keeps [saved] the same on every phone of a member. The screens change [Saved] and know nothing about this; [note]
 * finds out what changed since last time, and [sync] sends it and takes over what other phones did.
 *
 * Everything between two requests happens in one go on the thread that draws the screen. So a change someone makes
 * while a request is on its way is either part of it or found afterwards, and never overwritten unseen.
 */
class Keeper(
    private val saved: Saved,
    private val crew: Crew,
    private val settings: Settings = Settings(),
    private val clock: () -> Instant = { Clock.System.now() },
) {
    private val one = Mutex()
    private var state = State()
    /** What the server did not keep. It still waits in [state], and is tried again with the next change or start. */
    private val refused = mutableSetOf<KeptKey>()
    /** How many things are too long to be sent. */
    private var long = 0

    init { if (!crew.joined) settings.remove(KEY) }

    /** How many changes the server has not confirmed yet. */
    var waiting by mutableStateOf(0); private set
    /** How many things are only on this phone, because the server has no room for them or they are too long. */
    var onlyHere by mutableStateOf(0); private set
    /** Why the last attempt failed, or null when it worked. */
    var trouble by mutableStateOf<Reply.No?>(null); private set
    /** When the server last answered, as long as the app is open. */
    var last by mutableStateOf<Instant?>(null); private set

    /** True while there is something to tell the server. */
    val due: Boolean get() = crew.joined && (!state.begun || waiting > 0 || startDue())

    /** What the server and this phone last agreed on, and what came after it. */
    private class State(
        val session: String? = null,
        /** False until what was on this phone and on the server before they met has been joined. */
        var begun: Boolean = false,
        var after: Long = 0,
        /** As the server has it. Removed things stay in here with their time, so putting them back counts as later. */
        val base: MutableMap<KeptKey, Kept> = LinkedHashMap(),
        val waiting: MutableMap<KeptKey, Kept> = LinkedHashMap(),
        /** Written by a newer version of the app. An update of this one may understand it. */
        val unread: MutableMap<KeptKey, Kept> = LinkedHashMap(),
        /** What this phone last sent as [MyDetails.start]. */
        var start: GeoPoint? = null,
    ) {
        /** What this phone knows, with the times. Empty before it first met the server. */
        val known: Map<KeptKey, Kept> get() = base + waiting
    }

    /** Writes down what changed on this phone since the last look. It survives closing the app. */
    fun note() {
        open()
        val known = state.known
        if (!state.begun && known.isEmpty()) return
        val before = known.mapNotNull { (key, kept) -> kept.value?.let { key to it } }.toMap()
        val now = LinkedHashMap<KeptKey, JsonElement>()
        long = 0
        saved.kept().forEach { (key, value) ->
            val was = before[key]
            if (tooLong(value)) long++
            when {
                was != null && sameKept(key.kind, was, value) -> now[key] = was
                !tooLong(value) && key !in state.unread -> now[key] = value
                // Too long for the server, or older than what it has and we cannot read. It stays here, and the server keeps what it has.
                was != null -> now[key] = was
            }
        }
        val at = moment()
        val changes = Sync.changes(before, now, at)
        if (changes.isEmpty()) return count()
        // A phone whose clock is slow must not lose against what it has already seen.
        changes.forEach { state.waiting[it.key] = it.copy(changed = maxOf(at, (known[it.key]?.changed ?: Instant.DISTANT_PAST) + 1.milliseconds)) }
        store()
    }

    /** Brings this phone and the server to the same state. Safe to call at any time. */
    suspend fun sync(): Reply<Unit> = one.withLock {
        val reply = run()
        trouble = reply as? Reply.No
        if (reply is Reply.Yes) last = clock()
        reply
    }

    private suspend fun run(): Reply<Unit> {
        open()
        val session = state.session ?: return Reply.SignedOut
        if (!state.begun) begin(session)?.let { return it }
        note()
        var again = false
        var more = false
        refused.clear()
        do {
            val sent = block()
            val asked = state.after
            val answer = when (val reply = crew.sync(SyncRequest(asked, sent))) { is Reply.Yes -> reply.value; is Reply.No -> return reply }
            if (crew.session != session) return Reply.SignedOut
            // First what changed meanwhile, or it would look like something the server does not want.
            note()
            if (answer.at < asked) {
                // The server went back to an older copy. It took nothing in, and does not know everything we thought it did.
                state.begun = false
                store()
                if (again) return Reply.Offline
                again = true
                more = false
                begin(session)?.let { return it }
                note()
                continue
            }
            refused += answer.refused
            sent.forEach { if (it.key !in answer.refused) { if (state.waiting[it.key] == it) state.waiting.remove(it.key); state.base[it.key] = it } }
            take(answer.items)
            state.after = answer.at
            store()
            // A server that promises more without getting anywhere would keep us here forever.
            more = answer.more && answer.at > asked
        } while (state.waiting.keys.any { it !in refused } || more)
        return sendStart()
    }

    /** What fits into one request, in the order it happened. Removals come first, because they make room. */
    private fun block(): List<Kept> {
        var length = 0
        return state.waiting.values.filter { it.key !in refused }.sortedBy { it.value != null }.take(MemberApi.SYNC_ITEMS).takeWhile { kept -> (length == 0 || length + kept.length() <= BLOCK).also { length += kept.length() } }
    }
    private fun Kept.length() = 100 + id.length + value.toString().length

    /**
     * Reads everything the server has, then joins it with what is here. The first time, both sides may have lived without
     * each other for a while, so whatever only one of them knows stays, also what was removed on another phone.
     *
     * When the server went back to an older copy, this phone knows when things changed. Then the later one counts, as
     * always, and the server gets back what it lost.
     */
    private suspend fun begin(session: String): Reply.No? {
        val theirs = LinkedHashMap<KeptKey, Kept>()
        var after = 0L
        do {
            val asked = after
            val answer = when (val reply = crew.sync(SyncRequest(asked))) { is Reply.Yes -> reply.value; is Reply.No -> return reply }
            if (crew.session != session) return Reply.SignedOut
            answer.items.forEach { new -> theirs[new.key] = theirs[new.key]?.let { Sync.later(it, new) } ?: new }
            after = answer.at
        } while (answer.more && after > asked)
        saved.nameWishes()
        note()
        val known = state.known
        state.base.clear()
        state.waiting.clear()
        val mine = saved.kept()
        val both = LinkedHashMap(mine)
        theirs.values.sortedBy { it.changed }.forEach { raw ->
            val kept = understood(raw) ?: return@forEach
            state.base[kept.key] = kept
            val here = mine[kept.key]
            val value = kept.value
            val old = known[kept.key]
            when {
                old != null && Sync.later(old, kept) == old -> if (old != kept) state.waiting[kept.key] = old
                // As in [take]: what is too long to send is only here.
                old != null && here?.let(::tooLong) == true -> {}
                old != null && value == null -> both.remove(kept.key)
                value != null -> both[kept.key] = if (old != null || here == null) value else joinKept(kept.kind, here, value)
            }
        }
        known.values.forEach { if (it.key !in theirs) state.waiting[it.key] = it }
        saved.take(Sync.changes(mine, both, moment()))
        state.after = after
        state.begun = true
        store()
        return null
    }

    private fun take(items: List<Kept>) {
        val incoming = items.sortedBy { it.changed }.mapNotNull(::understood)
        val mine = saved.kept()
        // What is too long to send is only here. Taking over the shorter one would lose it.
        val welcome = incoming.filter { kept -> mine[kept.key]?.let(::tooLong) != true }
        saved.take(Sync.changes(mine, Sync.merged(mine, state.waiting.values.toList(), welcome), moment()))
        incoming.forEach { theirs ->
            state.base[theirs.key] = theirs
            if (state.waiting[theirs.key]?.let { Sync.later(it, theirs) == theirs } == true) state.waiting.remove(theirs.key)
        }
    }

    /** Written our way, or put aside when this version cannot read it. */
    private fun understood(kept: Kept): Kept? {
        val value = kept.value ?: return kept.also { state.unread.remove(kept.key) }
        val ours = readKept(kept.kind, kept.id, value)
        if (ours == null) state.unread[kept.key] = kept else state.unread.remove(kept.key)
        return ours?.let { kept.copy(value = it) }
    }

    // ---- Where saved searches count from ----

    /** The rough area, and only while there is a search that needs it. */
    private fun start(): GeoPoint? = saved.home?.point?.let(Api::snap)?.takeIf { saved.wishes.isNotEmpty() }

    /** Each phone reports only changes of its own, or two phones with different homes would take turns. Without wishes all agree. */
    private fun startDue(): Boolean = start() != state.start || saved.wishes.isEmpty() && crew.account?.start != null

    private suspend fun sendStart(): Reply<Unit> {
        if (!startDue()) return Reply.Yes(Unit)
        // The name may have changed on another phone, and it is sent along.
        val account = when (val now = crew.refresh()) { is Reply.Yes -> now.value; is Reply.No -> return now }
        val start = start()
        if (start != state.start || start != account.start) {
            val told = crew.change(MyDetails(account.me.name, account.me.kind, start))
            // A place the server does not want will not get better by asking again. Then wishes count from downtown.
            if (told is Reply.No && told !is Reply.Refused) return told
        }
        state.start = start
        store()
        return Reply.Yes(Unit)
    }

    // ---- What survives closing the app ----

    /** Makes sure that [state] belongs to the account this phone has now. */
    private fun open() {
        if (crew.session == state.session) return
        state = crew.session?.let { load(it) ?: State(it) } ?: State()
        refused.clear()
        long = 0
        if (state.session == null) settings.remove(KEY)
        count()
    }

    private fun count() {
        val not = state.waiting.keys.count { it in refused }
        waiting = state.waiting.size - not
        onlyHere = not + long
    }

    private fun store() {
        count()
        val text = buildJsonObject {
            put("session", JsonPrimitive(state.session))
            put("kinds", JsonArray(KeptKind.entries.map { JsonPrimitive(it.name) }))
            put("begun", JsonPrimitive(state.begun))
            put("after", JsonPrimitive(state.after))
            put("base", write(state.base))
            put("waiting", write(state.waiting))
            put("unread", write(state.unread))
            put("start", state.start?.let { Api.json.encodeToJsonElement(GeoPoint.serializer(), it) } ?: JsonNull)
        }.toString()
        // In one piece, so that it always fits together. Always after Saved: the other way round, a phone that dies in between would undo what arrived.
        try { settings.putString(KEY, text) } catch (_: Throwable) { }
    }

    private fun load(session: String): State? = try {
        settings.getStringOrNull(KEY)?.let { Api.json.parseToJsonElement(it).jsonObject }?.takeIf { it["session"]?.jsonPrimitive?.content == session }?.let { all ->
            State(
                session, all.getValue("begun").jsonPrimitive.content == "true" && knewAll(all["kinds"]), all.getValue("after").jsonPrimitive.long,
                read(all.getValue("base")), read(all.getValue("waiting")), read(all.getValue("unread")),
                all["start"]?.takeIf { it != JsonNull }?.let { Api.json.decodeFromJsonElement(GeoPoint.serializer(), it) },
            ).also(::reread)
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Whether the version of the app that wrote this knew every kind that this one knows. If not, it has skipped some
     * of what the server sent, and the server does not send it twice: then everything is read once more.
     */
    private fun knewAll(kinds: JsonElement?): Boolean {
        val then = kinds?.jsonArray?.map { it.jsonPrimitive.content } ?: FIRST_KINDS
        return KeptKind.entries.all { it.name in then }
    }

    /**
     * Another version of the app may be running than the one that wrote this. What it cannot read any more must not
     * look as if someone had removed it, and what it can read now is taken over.
     */
    private fun reread(state: State) {
        state.base.values.toList().forEach { kept ->
            val value = kept.value ?: return@forEach
            readKept(kept.kind, kept.id, value)?.let { state.base[kept.key] = kept.copy(value = it) } ?: run { state.base.remove(kept.key); state.unread[kept.key] = kept }
        }
        val readable = state.unread.values.mapNotNull { kept -> kept.value?.let { readKept(kept.kind, kept.id, it) }?.let { kept.copy(value = it) } }.filter { it.key !in state.waiting }
        if (readable.isEmpty()) return
        val mine = saved.kept()
        saved.take(readable.map { theirs -> theirs.copy(value = mine[theirs.key]?.let { joinKept(theirs.kind, it, theirs.value!!) } ?: theirs.value) })
        readable.forEach { state.base[it.key] = it; state.unread.remove(it.key) }
    }

    private fun write(all: Map<KeptKey, Kept>) = Api.json.encodeToJsonElement(ListSerializer(Kept.serializer()), all.values.toList())
    private fun read(all: JsonElement) = Api.json.decodeFromJsonElement(ListSerializer(Kept.serializer()), all).associateByTo(LinkedHashMap()) { it.key }

    /** To the millisecond, because that is what every clock and database agrees on. */
    private fun moment() = Instant.fromEpochMilliseconds(clock().toEpochMilliseconds())
    private fun tooLong(value: JsonElement) = value.toString().length > MemberApi.MAX_VALUE

    private companion object {
        const val KEY = "sync"
        /** What there was before the kinds were written down. */
        val FIRST_KINDS = listOf("Trip", "Idea", "Plan", "Like", "Done", "List", "Wish")
        /** Characters. Long lists of places should not make one request too heavy for a phone on the road. */
        const val BLOCK = 250_000
    }
}
