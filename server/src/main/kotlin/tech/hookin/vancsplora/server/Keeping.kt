package tech.hookin.vancsplora.server

import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.model.Kept as Item

/** What members keep in step between their phones. */
class Keeping(private val accounts: Accounts, private val clock: Clock = Clock.System) {
    /**
     * Takes in what a phone changed and answers with what it does not know yet.
     *
     * Every change that is accepted gets the next number, and phones ask for what is above the last number they saw.
     * The numbers never fall behind the clock, in milliseconds: after a backup was put back, new changes would
     * otherwise get numbers that some phone has seen already.
     */
    suspend fun sync(caller: Caller, after: Long, items: List<Item>): SyncAnswer = accounts.write(caller) {
        // No phone knows a higher number than the last one we told it, unless an older copy of the database was put back
        // since. Then nothing is taken in yet: the phone starts over, and settles what is newer on which side.
        if (after > one("SELECT synced FROM device WHERE id = ?", caller.device) { it.long(0) }!!) return@write SyncAnswer(0, emptyList())
        val refused = if (items.isEmpty()) emptyList() else Store(this, caller.member, after).let { store -> items.filterNot { if (readable(it)) store.take(it) else it.value == null } }
        val answer = page(caller.member, after)
        run("UPDATE device SET synced = ? WHERE id = ? AND synced < ?", answer.at, caller.device, answer.at)
        answer.copy(refused = refused.map { it.key })
    }

    /** All of it, piece by piece, because it can be more than fits into memory. Also what was removed. */
    suspend fun export(caller: Caller, use: suspend (List<Item>) -> Unit) {
        var at = 0L
        do {
            val page = accounts.read(caller) { page(caller.member, at) }
            if (page.items.isNotEmpty()) use(page.items)
            at = page.at
        } while (page.more)
    }

    private fun Tx.page(member: String, after: Long): SyncAnswer {
        val found = mutableListOf<Item>()
        var at = after
        var size = 0
        var more = false
        each("SELECT kind, id, value, changed, seq FROM kept WHERE member = ? AND seq > ? ORDER BY seq", member, after) { row ->
            val value = row.textOrNull(2)
            size += value?.length ?: 0
            more = found.size == MemberApi.SYNC_ITEMS || (found.isNotEmpty() && size > PAGE)
            if (!more) {
                found += Item(KeptKind.valueOf(row.text(0)), row.text(1), value?.let(Api.json::parseToJsonElement), Instant.parse(row.text(3)))
                at = row.long(4)
            }
            !more
        }
        return SyncAnswer(at, found, more)
    }

    private inner class Store(private val tx: Tx, private val member: String, private val after: Long) {
        private val now = clock.now()
        private var live = count("AND value IS NOT NULL")
        private var all = count("")

        private fun count(which: String) = tx.one("SELECT COUNT(*) FROM kept WHERE member = ? $which", member) { it.int(0) }!!

        /** False when there is no room for it. */
        fun take(sent: Item): Boolean {
            // A phone whose clock is ahead must not win against everyone until that time has come.
            val item = if (sent.changed > now) sent.copy(changed = now) else sent
            val old = tx.one("SELECT value, changed, seq FROM kept WHERE member = ? AND kind = ? AND id = ?", member, item.kind, item.id) {
                Item(item.kind, item.id, it.textOrNull(0)?.let(Api.json::parseToJsonElement), Instant.parse(it.text(1))) to it.long(2)
            }
            val adds = if (item.value != null && old?.first?.value == null) 1 else 0
            if (old == null) {
                if (live + adds > MemberApi.MAX_KEPT || all >= MOST_ROWS) return item.value == null
                put(item)
                all++
            } else {
                val (known, seq) = old
                val same = known.value?.toString() == item.value?.toString()
                if (same && (known.changed >= item.changed || item !== sent)) return true
                if (Sync.later(known, item) === known) {
                    // This phone believes in something that lost, and may have seen the winner long ago. Tell it again.
                    if (seq <= after) put(known)
                    return true
                }
                if (live + adds > MemberApi.MAX_KEPT) return false
                put(item)
                if (item.value == null && known.value != null) live--
            }
            live += adds
            // The same search kept again later starts anew.
            if (item.kind == KeptKind.Wish && item.value == null) tx.run("DELETE FROM search_wish WHERE member = ? AND wish = ?", member, item.id)
            return true
        }

        private fun put(item: Item) {
            val seq = tx.one("UPDATE state SET value = MAX(value + 1, ?) WHERE name = 'seq' RETURNING value", now.toEpochMilliseconds()) { it.long(0) }!!
            tx.run(
                """INSERT INTO kept (member, kind, id, value, changed, stored, seq) VALUES (?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (member, kind, id) DO UPDATE SET value = excluded.value, changed = excluded.changed, stored = excluded.stored, seq = excluded.seq""",
                member, item.kind, item.id, item.value?.toString(), "${item.changed}", now.toEpochMilliseconds(), seq,
            )
        }
    }

    companion object {
        /** Characters of one answer. 200 of the largest items would be more than 6 MB. */
        private const val PAGE = 1_000_000
        /** Removals count too, or they could go on without end. */
        private const val MOST_ROWS = MemberApi.MAX_KEPT * 2
        private const val MAX_ID = 1_000

        /** Whether another phone could do something with [item]. */
        internal fun readable(item: Item): Boolean =
            item.id.isNotBlank() && item.id.length <= MAX_ID && isPlain(item.id) && item.value.let { it == null || fits(item.kind, it) }

        private fun fits(kind: KeptKind, value: JsonElement): Boolean = value.toString().length <= MemberApi.MAX_VALUE && runCatching {
            when (kind) {
                KeptKind.Trip, KeptKind.Idea, KeptKind.Like -> value is JsonPrimitive && !value.isString && value.content == "true"
                KeptKind.Plan -> Api.json.decodeFromJsonElement(DayPlan.serializer(), value).stops.isNotEmpty()
                KeptKind.Done -> Api.json.decodeFromJsonElement(Done.serializer(), value).let { true }
                KeptKind.List -> Api.json.decodeFromJsonElement(PlaceList.serializer(), value).let { true }
                KeptKind.Wish -> Api.json.decodeFromJsonElement(Wish.serializer(), value).let { true }
                KeptKind.Film -> Api.json.decodeFromJsonElement(Film.serializer(), value).isSound
                KeptKind.Event -> Api.json.decodeFromJsonElement(CityEvent.serializer(), value).let { true }
            }
        }.getOrDefault(false)
    }
}
