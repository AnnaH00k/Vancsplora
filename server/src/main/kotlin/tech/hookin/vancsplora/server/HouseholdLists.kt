package tech.hookin.vancsplora.server

import kotlin.time.Clock
import kotlin.time.Instant
import tech.hookin.vancsplora.model.*

/** The lists that a household shares. Works like [Keeping], except that both sides of a conflict can stay, see [Checklists.merged]. */
class HouseholdLists(private val accounts: Accounts, private val clock: Clock = Clock.System) {
    /** Takes in what a phone changed and answers with what it does not know yet. The numbers are those of [Keeping.sync], and so is what they are for. */
    suspend fun sync(caller: Caller, after: Long, entries: List<Entry>): ChecklistAnswer {
        val work: Tx.() -> Pair<ChecklistAnswer, List<String>> = work@{
            // An older copy of the database was put back since: the phone starts over, and nothing is taken in yet.
            if (after > one("SELECT lists_synced FROM device WHERE id = ?", caller.device) { it.long(0) }!!) return@work ChecklistAnswer(0, emptyList()) to emptyList()
            val household = household(caller)
            val store = if (entries.isEmpty()) null else Store(this, household, caller.member, after)
            val refused = entries.filterNot { sent -> tidied(sent)?.let { store!!.take(it) } ?: sent.gone }.map { it.id }
            val answer = page(household, after)
            run("UPDATE device SET lists_synced = ? WHERE id = ? AND lists_synced < ?", answer.at, caller.device, answer.at)
            answer.copy(refused = refused) to if (store?.changed == true) all("SELECT id FROM member WHERE household = ?", household) { it.text(0) } else emptyList()
        }
        // What someone removes is gone from the disk at once, see [Accounts.erase].
        val (answer, others) = if (entries.any { it.gone }) accounts.erase(caller, work) else accounts.write(caller, work)
        accounts.live.tell(LiveEvent.LISTS, others, except = caller.device)
        return answer
    }

    /** All of it, piece by piece. Also what was removed, which has no text any more. */
    suspend fun export(caller: Caller, use: suspend (List<Entry>) -> Unit) {
        var at = 0L
        do {
            val page = accounts.read(caller) { page(household(caller), at) }
            if (page.entries.isNotEmpty()) use(page.entries)
            at = page.at
        } while (page.more)
    }

    private fun Tx.household(caller: Caller): String = one("SELECT household FROM member WHERE id = ?", caller.member) { it.text(0) }!!

    private fun Tx.page(household: String, after: Long): ChecklistAnswer {
        val found = all("SELECT $FIELDS FROM entry WHERE household = ? AND seq > ? ORDER BY seq LIMIT ${MemberApi.SYNC_ITEMS + 1}", household, after, read = ::entry)
        val page = found.take(MemberApi.SYNC_ITEMS)
        return ChecklistAnswer(page.lastOrNull()?.second ?: after, page.map { it.first }, more = found.size > page.size)
    }

    private fun entry(row: Row): Pair<Entry, Long> = Entry(
        id = row.text(0), list = row.textOrNull(1), kind = row.textOrNull(2)?.let(ChecklistKind::valueOf), text = row.text(3), made = Instant.parse(row.text(4)),
        written = Instant.parse(row.text(5)), gone = row.flag(6), done = row.flag(7), ticked = Instant.parse(row.text(8)), by = row.textOrNull(9),
    ) to row.long(10)

    private inner class Store(private val tx: Tx, private val household: String, private val member: String, private val after: Long) {
        private val now = clock.now()
        private var live = count("AND gone = 0")
        private var all = count("")
        /** Whether the other phones have something to ask for. */
        var changed = false
            private set

        private fun count(which: String) = tx.one("SELECT COUNT(*) FROM entry WHERE household = ? $which", household) { it.int(0) }!!

        /** False when there is no room for it, or when it turns a list into a line. */
        fun take(sent: Entry): Boolean {
            val old = tx.one("SELECT $FIELDS FROM entry WHERE household = ? AND id = ?", household, sent.id, read = ::entry)
            val known = old?.first
            if (known != null && (known.list == null) != (sent.list == null)) return false
            val mine = timed(sent, known)
            var next = if (known == null) mine else Checklists.merged(known, mine)
            // Written on a phone that had not heard yet that the list is gone.
            if (!next.gone && next.list != null && tx.one("SELECT gone FROM entry WHERE household = ? AND id = ?", household, next.list) { it.flag(0) } == true) {
                next = next.copy(text = "", gone = true)
            }
            if (next == known) {
                // This phone believes in something that lost, and may have seen the winner long ago. Tell it again.
                if (mine != known && old.second <= after) put(known)
                return true
            }
            val adds = (if (next.gone) 0 else 1) - (if (known == null || known.gone) 0 else 1)
            if (adds > 0 && live >= MemberApi.MAX_ENTRIES) return false
            if (known == null && all >= MOST_ROWS) return next.gone
            put(next)
            changed = true
            live += adds
            if (known == null) all++
            if (next.list == null && next.gone && known?.gone != true) removeLines(next)
            return true
        }

        /**
         * [sent] with times that have come already, or a phone whose clock is ahead would win against everyone until
         * then, and with who ticked it according to us. What we have already stays as it is, however often it arrives
         * from the future.
         */
        private fun timed(sent: Entry, known: Entry?): Entry {
            var mine = sent.copy(made = minOf(sent.made, now), written = minOf(sent.written, now), ticked = minOf(sent.ticked, now))
            if (known != null && sent.written > now && mine.text == known.text && mine.gone == known.gone && mine.list == known.list && mine.kind == known.kind) {
                mine = mine.copy(written = known.written)
            }
            if (known != null && sent.ticked > now && mine.done == known.done) mine = mine.copy(ticked = known.ticked)
            if (known != null && sent.made > now) mine = mine.copy(made = known.made)
            return mine.copy(
                by = when {
                    known != null && mine.done == known.done && mine.ticked == known.ticked -> known.by
                    // Never ticked at all.
                    known == null && !mine.done && mine.ticked == mine.made -> null
                    else -> member
                },
            )
        }

        private fun removeLines(list: Entry) {
            val lines = tx.all("SELECT $FIELDS FROM entry WHERE household = ? AND list = ? AND gone = 0", household, list.id) { entry(it).first }
            lines.forEach { put(it.copy(text = "", gone = true, written = maxOf(it.written, list.written))) }
            live -= lines.size
        }

        private fun put(entry: Entry) {
            val seq = tx.one("UPDATE state SET value = MAX(value + 1, ?) WHERE name = 'seq' RETURNING value", now.toEpochMilliseconds()) { it.long(0) }!!
            tx.run(
                """INSERT INTO entry (household, id, list, kind, text, made, written, gone, done, ticked, ticker, stored, seq) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (household, id) DO UPDATE SET list = excluded.list, kind = excluded.kind, text = excluded.text, made = excluded.made, written = excluded.written,
                    gone = excluded.gone, done = excluded.done, ticked = excluded.ticked, ticker = excluded.ticker, stored = excluded.stored, seq = excluded.seq""",
                household, entry.id, entry.list, entry.kind, entry.text, "${entry.made}", "${entry.written}", entry.gone, entry.done, "${entry.ticked}", entry.by,
                now.toEpochMilliseconds(), seq,
            )
        }
    }

    companion object {
        private const val FIELDS = "id, list, kind, text, made, written, gone, done, ticked, ticker, seq"
        /** With what was removed in the last half year. Shopping lists turn over quickly, and a removal takes little room. */
        private const val MOST_ROWS = MemberApi.MAX_ENTRIES * 10
        private const val MAX_ID = 100

        private fun fine(id: String) = id.isNotBlank() && id.length <= MAX_ID && isPlain(id)

        /** As we keep it, or null when no phone could do something with it. What was removed keeps no text: nobody needs it any more. */
        internal fun tidied(sent: Entry): Entry? {
            val list = sent.list
            val text = if (sent.gone) "" else sent.text.trim()
            val fits = fine(sent.id) && (list == null || (fine(list) && list != sent.id)) && (list == null) != (sent.kind == null)
            return sent.copy(text = text).takeIf { fits && (sent.gone || (text.isNotEmpty() && text.length <= MemberApi.MAX_ENTRY && isPlain(text))) }
        }
    }
}
