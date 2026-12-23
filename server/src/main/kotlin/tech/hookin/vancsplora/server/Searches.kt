package tech.hookin.vancsplora.server

import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalTime
import kotlinx.datetime.atTime
import kotlinx.datetime.minus
import kotlinx.datetime.toInstant
import org.slf4j.LoggerFactory
import tech.hookin.vancsplora.model.*

/**
 * Runs the searches that members saved, and tells them when something new fits. What was told is written down together
 * with the message itself, so a restart in between neither loses a message nor sends it twice.
 *
 * @param ours the events that came with the app. The phone puts them together with the live ones, and so do we.
 */
class Searches(
    private val database: Database,
    private val data: Data,
    private val ours: List<CityEvent> = shippedEvents(),
    private val hoods: List<Neighbourhood> = shippedNeighbourhoods(),
    private val clock: Clock = Clock.System,
) {
    private val log = LoggerFactory.getLogger("vancsplora.searches")
    private val ourIds = ours.map { it.id }.toSet()

    /**
     * Runs until cancelled: one round after each of the [times] at which events are fetched, as soon as [settled] says
     * that every source has answered or failed since then. Rounds that were missed are made up for with one.
     */
    suspend fun run(times: List<LocalTime>, settled: (Instant) -> Boolean) {
        val started = clock.now()
        while (true) {
            delay(LOOK)
            try {
                val due = due(times)
                val waited = clock.now() - maxOf(due, started) > PATIENCE
                if (lastRound() < due && (settled(due) || waited) && !round(due)) delay(PATIENCE)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                log.error("Saved searches failed ({})", e.javaClass.simpleName)
                delay(PATIENCE)
            }
        }
    }

    /** The last of the [times], on Vancouver's clock, that has passed. */
    internal fun due(times: List<LocalTime>): Instant {
        val today = clock.today()
        return listOf(today, today.minus(1, DateTimeUnit.DAY)).flatMap { day -> times.map { day.atTime(it).toInstant(VANCOUVER) } }.filter { it <= clock.now() }.max()
    }

    private suspend fun lastRound(): Instant =
        Instant.fromEpochMilliseconds(database.read { one("SELECT value FROM state WHERE name = 'searched'") { it.long(0) } }!!)

    /** Everyone's searches. False when there are no events yet: then everything would look new the next time. */
    suspend fun round(due: Instant = clock.now()): Boolean {
        val events = events() ?: return false
        val members = database.read { all("SELECT DISTINCT member FROM kept WHERE kind = 'Wish' AND value IS NOT NULL") { it.text(0) } }
        // One by one, so that nobody waits long for the database.
        members.forEach { member -> database.write { look(member, events, onlyNew = false) } }
        database.write { run("UPDATE state SET value = ? WHERE name = 'searched'", due.toEpochMilliseconds()) }
        log.info("Saved searches done")
        return true
    }

    /** Right after someone saved or changed a search, or where they start: from now on, only what is added is news. */
    suspend fun remember(member: String) {
        val events = events() ?: return
        database.write { look(member, events, onlyNew = true) }
    }

    private fun events(): List<CityEvent>? = data.events().takeIf { it.isNotEmpty() }?.let { mergeEvents(ours, it) }

    private fun Tx.look(member: String, events: List<CityEvent>, onlyNew: Boolean) {
        run("DELETE FROM search_wish WHERE member = ?1 AND wish NOT IN (SELECT id FROM kept WHERE member = ?1 AND kind = 'Wish' AND value IS NOT NULL)", member)
        val start = one("SELECT start_lat, start_lon FROM member WHERE id = ?", member) { row ->
            row.doubleOrNull(0)?.let { lat -> row.doubleOrNull(1)?.let { lon -> GeoPoint(lat, lon) } }
        }
        val from = start?.let { "${it.lat},${it.lon}" }.orEmpty()
        val catalogue = data.catalogue()
        val search = Search(catalogue.ideas, catalogue.trips, events, start ?: Geo.DOWNTOWN, hoods)
        val today = clock.today()
        val news = mutableSetOf<String>()
        all("SELECT id, value FROM kept WHERE member = ? AND kind = 'Wish' AND value IS NOT NULL ORDER BY seq DESC LIMIT $MOST", member) { it.text(0) to it.text(1) }.forEach { (id, value) ->
            val wish = runCatching { Api.json.decodeFromString(Wish.serializer(), value) }.getOrNull() ?: return@forEach
            val before = one("SELECT query, start FROM search_wish WHERE member = ? AND wish = ?", member, id) { it.text(0) to it.text(1) }
            // From another place everything costs something else, so that counts like another query.
            val known = before != null && before.second == from && runCatching { Api.json.decodeFromString(SearchQuery.serializer(), before.first) }.getOrNull() == wish.query
            if (known && onlyNew) return@forEach
            val results = search.find(wish.query, today)
            if (known) {
                val told = all("SELECT hit FROM search_hit WHERE member = ? AND wish = ?", member, id) { it.text(0) }.toSet()
                // What someone has already seen on the phone is no news either. Our own events arrive with a new app, not from here.
                news += wish.copy(seen = told + wish.seen.orEmpty()).news(results).filter { it.event == null || it.event!!.id !in ourIds }.map { it.key }
            } else run(
                """INSERT INTO search_wish (member, wish, query, start) VALUES (?, ?, ?, ?)
                    ON CONFLICT (member, wish) DO UPDATE SET query = excluded.query, start = excluded.start""",
                member, id, Api.json.encodeToString(SearchQuery.serializer(), wish.query), from,
            )
            // Never forgotten, unlike on the phone: nobody is told the same thing twice.
            wish.copy(seen = emptySet()).looked(results).seen!!.forEach { run("INSERT OR IGNORE INTO search_hit (member, wish, hit) VALUES (?, ?, ?)", member, id, it) }
        }
        if (news.isNotEmpty()) {
            val text = if (news.size == 1) "Something new fits a search you saved." else "${news.size} new things fit searches you saved."
            tell(member, text, PushOpen.WISHES, clock.now().toEpochMilliseconds())
        }
    }

    companion object {
        /** Searches per member. Nobody follows more, and every one of them costs time in each round. */
        const val MOST = 100
        private val LOOK = 15.seconds
        private val PATIENCE = 10.minutes
    }
}
