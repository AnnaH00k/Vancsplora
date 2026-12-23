package tech.hookin.vancsplora.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.russhwolf.settings.Settings
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import tech.hookin.vancsplora.model.*

/**
 * The lists a household shares. A change shows at once and is written down before anything is sent, so it survives closing
 * the app. [sync] brings it to the server and takes over what the others did, see [Checklists.merged].
 *
 * They belong to the household, not to the phone: when it is signed out, they go.
 */
class Pinboard(private val crew: Crew, private val settings: Settings = Settings(), private val clock: () -> Instant = { Clock.System.now() }) {
    private val one = Mutex()
    private var session: String? = null
    private var after = 0L
    private val waiting = mutableSetOf<String>()
    /** What the server did not keep. It waits until something changes, because then there may be room. */
    private val refused = mutableSetOf<String>()

    /** By id, also what is gone: that has to be known for as long as another phone may still have it. */
    var entries by mutableStateOf<Map<String, Entry>>(emptyMap()); private set
    /** How many things are only on this phone, because the household's lists are full. */
    var onlyHere by mutableStateOf(0); private set
    /** Why the last attempt failed, or null when it worked. */
    var trouble by mutableStateOf<Reply.No?>(null); private set
    /** Whether changes wait for a connection. */
    var due by mutableStateOf(false); private set
    /** True while someone looks at a list. */
    var watched = false

    init { open() }

    /** Makes sure that what is here belongs to the account this phone has now. */
    fun open() {
        if (crew.session == session && session != null) return
        session = crew.session
        after = 0
        waiting.clear()
        refused.clear()
        entries = emptyMap()
        if (session == null) settings.remove(KEY) else load()
        count()
    }

    // ---- What people do ----

    fun addList(name: String, kind: ChecklistKind): Entry? = made(name, null, kind)
    fun add(list: String, text: String): Entry? = made(text, list, null)

    private fun made(text: String, list: String?, kind: ChecklistKind?): Entry? {
        val words = clean(text) ?: return null
        val id = @OptIn(ExperimentalUuidApi::class) Uuid.random().toString()
        // Several in the same moment stay in the order they were written down.
        val made = maxOf(moment(), entries.values.filter { it.list == list }.maxOfOrNull { it.made }?.takeIf { it < moment() + 1.days }?.plus(1.milliseconds) ?: Instant.DISTANT_PAST)
        return Entry(id, list, kind, words, made).also { put(listOf(it)) }
    }

    fun rename(id: String, text: String) {
        val old = there(id) ?: return
        val words = clean(text)?.takeIf { it != old.text } ?: return
        put(listOf(old.copy(text = words, written = after(old.written))))
    }

    fun tick(id: String, done: Boolean) {
        val old = there(id)?.takeIf { it.done != done } ?: return
        // The server puts in who it was, too. Here it shows at once.
        put(listOf(old.copy(done = done, ticked = after(old.ticked), by = crew.account?.me?.id)))
    }

    /** A line, or a list with everything on it. */
    fun remove(id: String) { there(id)?.let { put(listOf(gone(it))) } }

    fun clearDone(list: String) = put(Checklists.lines(entries.values, list).filter { it.done }.map(::gone))

    /** What is gone stays gone, also when someone still had it open to change it. */
    private fun there(id: String) = entries[id]?.takeIf { !it.gone }

    /** Nobody needs the words any more. */
    private fun gone(entry: Entry) = entry.copy(text = "", gone = true, written = after(entry.written))

    /** On one line, because that is what a list is made of. */
    private fun clean(text: String): String? {
        // The server refuses signs that nobody can see. They come along with what is pasted.
        val plain = text.map { if (it.category in HIDDEN || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069') ' ' else it }.joinToString("").trim()
        // Never half an emoji.
        return plain.take(MemberApi.MAX_ENTRY).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }.trim().ifEmpty { null }
    }

    private fun put(changed: List<Entry>) {
        open()
        if (session == null || changed.isEmpty()) return
        entries = entries + changed.associateBy { it.id }
        waiting += changed.map { it.id }
        refused.clear()
        store()
    }

    // ---- In step with the others ----

    /** Safe to call at any time. */
    suspend fun sync(): Reply<Unit> = one.withLock { run().also { trouble = it as? Reply.No } }

    private suspend fun run(): Reply<Unit> {
        open()
        val mine = session ?: return Reply.SignedOut
        var again = false
        var more: Boolean
        do {
            val sent = block()
            val asked = after
            val answer = when (val reply = crew.lists(ChecklistRequest(asked, sent))) { is Reply.Yes -> reply.value; is Reply.No -> return reply }
            if (crew.session != mine) return Reply.SignedOut
            if (answer.at < asked) {
                // The server went back to an older copy. It took nothing in, and does not have everything we thought it did.
                if (again) return Reply.Offline
                again = true
                more = false
                startOver(mine)?.let { return it }
                continue
            }
            refused += answer.refused
            // What changed again since it was sent waits for the next round.
            sent.forEach { if (it.id !in answer.refused && entries[it.id] == it) waiting -= it.id }
            take(answer.entries)
            after = answer.at
            store()
            // A server that promises more without getting anywhere would keep us here forever.
            more = answer.more && answer.at > asked
        } while (more || waiting.any { it !in refused })
        return Reply.Yes(Unit)
    }

    /** What fits into one request: what is gone first, because it makes room, and lists before their lines. */
    private fun block(): List<Entry> = waiting.filter { it !in refused }.mapNotNull { entries[it] }
        .sortedWith(compareBy({ !it.gone }, { it.list != null }, { it.made })).take(MemberApi.SYNC_ITEMS)

    /**
     * What waits here is joined with what the server has. Everything else the server knows already, and has set right: a
     * phone whose clock is ahead would otherwise keep its own words against everyone.
     */
    private fun take(incoming: List<Entry>) {
        if (incoming.isEmpty()) return
        entries = entries + incoming.associate { theirs ->
            val both = entries[theirs.id]?.takeIf { it.id in waiting }?.let { Checklists.merged(it, theirs) } ?: theirs
            if (both == theirs) waiting -= theirs.id
            theirs.id to both
        }
        // Someone may have made room.
        if (incoming.any { it.gone }) refused.clear()
    }

    /** Reads everything the server has, joins it with what is here, and keeps ready to send what it lacks. */
    private suspend fun startOver(mine: String): Reply.No? {
        val theirs = LinkedHashMap<String, Entry>()
        var at = 0L
        do {
            val asked = at
            val answer = when (val reply = crew.lists(ChecklistRequest(asked))) { is Reply.Yes -> reply.value; is Reply.No -> return reply }
            if (crew.session != mine) return Reply.SignedOut
            answer.entries.forEach { new -> theirs[new.id] = theirs[new.id]?.let { Checklists.merged(it, new) } ?: new }
            at = answer.at
        } while (answer.more && at > asked)
        waiting.clear()
        refused.clear()
        entries = (entries.keys + theirs.keys).associateWith { id ->
            val (here, there) = entries[id] to theirs[id]
            val both = if (here != null && there != null) Checklists.merged(here, there) else here ?: there!!
            if (both != there) waiting += id
            both
        }
        after = maxOf(at, 0)
        store()
        return null
    }

    // ---- What survives closing the app ----

    private fun count() {
        due = waiting.any { it !in refused }
        onlyHere = refused.count { id -> entries[id]?.let { !it.gone && it.list?.let { list -> entries[list]?.gone } != true } == true }
    }

    private fun store() {
        count()
        val text = buildJsonObject {
            put("session", JsonPrimitive(session))
            put("after", JsonPrimitive(after))
            put("entries", Api.json.encodeToJsonElement(ListSerializer(Entry.serializer()), entries.values.toList()))
            put("waiting", JsonArray(waiting.map(::JsonPrimitive)))
        }.toString()
        // In one piece, so that it always fits together. A full storage must not stop anyone.
        try { settings.putString(KEY, text) } catch (_: Throwable) { }
    }

    private fun load() {
        val all = try { settings.getStringOrNull(KEY)?.let { Api.json.parseToJsonElement(it).jsonObject } } catch (_: Exception) { null }
        if (all?.get("session")?.jsonPrimitive?.content != session) return
        try {
            val read = Api.json.decodeFromJsonElement(ListSerializer(Entry.serializer()), all!!.getValue("entries")).associateBy { it.id }
            val open = all.getValue("waiting").jsonArray.map { it.jsonPrimitive.content }.filter { it in read }
            // By now every phone knows that these are gone, and the server has forgotten them as well.
            fun old(entry: Entry?) = entry != null && entry.gone && clock() - entry.written > FORGOTTEN
            entries = read.filterValues { it.id in open || !old(it) && !old(it.list?.let(read::get)) }
            waiting += open
            after = all.getValue("after").jsonPrimitive.long
        } catch (_: Exception) {
            // Written by another version of the app. The server still has it.
            entries = emptyMap()
        }
    }

    /** To the millisecond, because that is what every clock and database agrees on. */
    private fun moment() = Instant.fromEpochMilliseconds(clock().toEpochMilliseconds())
    /** Now, but later than [old]: a phone whose clock is slow must not lose against what it has already seen. */
    private fun after(old: Instant) = maxOf(moment(), old + 1.milliseconds)

    private companion object {
        const val KEY = "checklists"
        val HIDDEN = setOf(CharCategory.CONTROL, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR, CharCategory.PRIVATE_USE)
        val FORGOTTEN = 180.days
    }
}
