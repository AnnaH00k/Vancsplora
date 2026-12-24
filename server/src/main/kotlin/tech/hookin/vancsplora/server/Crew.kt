package tech.hookin.vancsplora.server

import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.DurationUnit
import kotlin.time.Instant
import tech.hookin.vancsplora.model.*

/** Everyone whom member ?1 is connected to or lives with. */
internal const val PEOPLE = """SELECT id FROM member WHERE id <> ?1 AND (household = (SELECT household FROM member WHERE id = ?1)
    OR id IN (SELECT CASE a WHEN ?1 THEN b ELSE a END FROM connection WHERE a = ?1 OR b = ?1))"""

/** Who may see where [member] is, while [member] shows it. */
internal fun Tx.seers(member: String): List<String> = all("$PEOPLE AND id NOT IN (SELECT other FROM hidden WHERE member = ?1)", member) { it.text(0) }

/** Who sees [member] at this moment. Empty when there is nothing to see. */
internal fun Tx.watchers(member: String): List<String> = if (one("SELECT 1 FROM position WHERE member = ?", member) { } == null) emptyList() else seers(member)

/**
 * Where members are. There is one place per member and never an older one: not in a table, not in the log of the
 * database (see [Accounts.erase]), not in backups, and not in an error. Do not put a point into any message here.
 */
class Crew(private val accounts: Accounts, private val clock: Clock = Clock.System) {
    /** Whoever may not see a member gets the same as when that member shows nothing. */
    suspend fun seen(caller: Caller): List<Seen> = accounts.read(caller) {
        all(
            """$SEEN AND (m.id = ?1 OR (m.id IN ($PEOPLE) AND NOT EXISTS (SELECT 1 FROM hidden h WHERE h.member = m.id AND h.other = ?1)))
                ORDER BY m.name, m.id""",
            caller.member, since(), read = ::seen,
        )
    }

    /** Null for someone the caller does not know, which is the same as nobody. */
    suspend fun page(caller: Caller, id: String): MemberPage? = accounts.read(caller) {
        val (member, choice) = one("SELECT id, name, kind, page_figures, page_saved FROM member WHERE id = ?2 AND id IN ($PEOPLE)", caller.member, id) {
            accounts.member(it) to PageChoice(it.flag(3), it.flag(4))
        } ?: return@read null
        fun ids(kind: KeptKind) = all("SELECT id FROM kept WHERE member = ? AND kind = ? AND value IS NOT NULL ORDER BY id", id, kind) { it.text(0) }
        MemberPage(
            member, if (choice.figures) ids(KeptKind.Like) else null, if (choice.figures) statsOf(log(id)).figures() else null,
            if (choice.saved) ids(KeptKind.Trip) else null, if (choice.saved) ids(KeptKind.Idea) else null,
        )
    }

    /** Only what the figures need, because a logbook can be long. */
    private fun Tx.log(member: String): List<Done> = all("SELECT value FROM kept WHERE member = ? AND kind = ? AND value IS NOT NULL", member, KeptKind.Done) { row ->
        runCatching { Api.json.decodeFromString(Done.serializer(), row.text(0)) }.getOrNull()?.let { done -> done.copy(stops = done.stops.map { it.copy(name = "", point = null) }, with = "") }
    }.filterNotNull()

    /** The caller's own place, for "download my data". */
    suspend fun own(caller: Caller): Seen? = accounts.read(caller) { one("$SEEN AND m.id = ?1", caller.member, since(), read = ::seen) }

    private fun since() = (clock.now() - KEEP).toEpochMilliseconds()

    private fun seen(row: Row): Seen {
        val point = GeoPoint(row.double(3), row.double(4))
        return Seen(accounts.member(row), point, Showing.valueOf(row.text(5)), Instant.fromEpochMilliseconds(row.long(6)), inTown(point))
    }

    private fun inTown(point: GeoPoint) = Metro.shared.city(point.lat, point.lon) != null

    /** The phone that asks becomes the one that tells when it says so, or when no other does. */
    suspend fun share(caller: Caller, asked: Sharing): Account {
        val shows = asked.showing != null && asked.showing != Showing.Off
        val (account, watching) = accounts.erase(caller) {
            val before = watchers(caller.member)
            val teller = one("SELECT device FROM sharing WHERE member = ?", caller.member) { it.textOrNull(0) }
            run(
                """INSERT INTO sharing (member, showing, device) VALUES (?, ?, ?)
                    ON CONFLICT (member) DO UPDATE SET showing = excluded.showing, device = excluded.device""",
                caller.member, asked.showing, if (!shows) null else if (asked.fromHere) caller.device else teller ?: caller.device,
            )
            val people = all(PEOPLE, caller.member) { it.text(0) }
            run("DELETE FROM hidden WHERE member = ?", caller.member)
            people.filter { it in asked.hiddenFrom }.forEach { run("INSERT INTO hidden (member, other) VALUES (?, ?)", caller.member, it) }
            if (!shows) {
                run("DELETE FROM position WHERE member = ?", caller.member)
                run("UPDATE landing SET outside = NULL WHERE member = ?", caller.member)
            } else if (asked.showing == Showing.About) {
                one("SELECT lat, lon FROM position WHERE member = ?", caller.member) { GeoPoint(it.double(0), it.double(1)) }?.let(Api::snap)?.let {
                    run("UPDATE position SET lat = ?, lon = ?, showing = ? WHERE member = ?", it.lat, it.lon, Showing.About, caller.member)
                }
            }
            // Someone from whom it is hidden from now on has to look again too.
            with(accounts) { account(caller.member, caller.device) } to before + watchers(caller.member)
        }
        accounts.live.tell(LiveEvent.CREW, watching + caller.member, except = caller.device)
        return account
    }

    /** False when this phone is not the one that tells, or nothing is shown. */
    suspend fun move(caller: Caller, to: GeoPoint): Boolean {
        val watching = accounts.erase(caller) {
            val showing = one("SELECT showing FROM sharing WHERE member = ? AND device = ?", caller.member, caller.device) { it.textOrNull(0) }?.let(Showing::valueOf)
            if (showing == null || showing == Showing.Off) return@erase null
            val point = if (showing == Showing.About) Api.snap(to) else to
            val now = clock.now()
            val before = one("SELECT lat, lon, at FROM position WHERE member = ?", caller.member) {
                GeoPoint(it.double(0), it.double(1)) to Instant.fromEpochMilliseconds(it.long(2))
            }
            run(
                """INSERT INTO position (member, lat, lon, showing, at) VALUES (?, ?, ?, ?, ?)
                    ON CONFLICT (member) DO UPDATE SET lat = excluded.lat, lon = excluded.lon, showing = excluded.showing, at = excluded.at""",
                caller.member, point.lat, point.lon, showing, now.toEpochMilliseconds(),
            )
            val seers = seers(caller.member)
            // No name and no place: this goes through Apple and Google, and shows on locked phones.
            if (landed(caller.member, before, point, now)) seers.forEach { tell(it, "An alien has landed in Vancouver.", PushOpen.CREW, now.toEpochMilliseconds()) }
            seers
        } ?: return false
        accounts.live.tell(LiveEvent.CREW, watching + caller.member, except = caller.device)
        return true
    }

    /**
     * Whether an alien has just arrived, and notes what is needed to know it next time. In doubt nobody is told: a
     * message that is missing does less harm than a wrong one. So there is none
     * - when it is not known that they were outside before,
     * - when they were outside for less than an hour, or never further than Whistler, Victoria or Bellingham,
     * - when they came faster than a plane: then one of the two points is wrong, and nobody knows which.
     */
    private fun Tx.landed(member: String, before: Pair<GeoPoint, Instant>?, point: GeoPoint, now: Instant): Boolean {
        val (outside, told) = one("SELECT outside, told FROM landing WHERE member = ?", member) { it.longOrNull(0) to it.longOrNull(1) } ?: (null to null)
        val jumped = before != null && Geo.km(before.first, point) > WAVER + PLANE * (now - before.second).toDouble(DurationUnit.HOURS).coerceAtLeast(0.0)
        val alien = one("SELECT kind FROM member WHERE id = ?", member) { it.text(0) } == MemberKind.Alien.name
        fun note(outside: Long?, told: Long?) = run(
            "INSERT INTO landing (member, outside, told) VALUES (?, ?, ?) ON CONFLICT (member) DO UPDATE SET outside = excluded.outside, told = excluded.told",
            member, outside, told,
        )
        val at = now.toEpochMilliseconds()
        if (alien && !jumped && !inTown(point)) {
            if (outside == null && !isNear(point)) note(at, told)
            return false
        }
        if (outside == null) return false
        val landed = alien && !jumped && at - outside >= AWAY.inWholeMilliseconds && (told == null || at - told >= QUIET.inWholeMilliseconds)
        note(null, if (landed) at else told)
        return landed
    }

    companion object {
        /** A place older than this is nobody's any more. */
        val KEEP = 7.days
        /** Between two messages about the same alien. */
        val QUIET = 3.days
        private val AWAY = 1.hours
        /** Kilometres that a phone may be wrong by. */
        private const val WAVER = 50.0
        /** Kilometres per hour, with the wind behind it. */
        private const val PLANE = 1_100.0

        private const val SEEN = """SELECT m.id, m.name, m.kind, p.lat, p.lon, p.showing, p.at FROM position p
            JOIN member m ON m.id = p.member JOIN sharing s ON s.member = p.member WHERE p.at > ?2 AND s.showing IN ('About', 'Exact')"""

        /** What a copy of the database leaves out: seven of them would be a diary of where everyone was. And whoever stopped showing it since is asked again. */
        internal val NOT_IN_COPIES = listOf("DELETE FROM position", "DELETE FROM landing", "UPDATE sharing SET showing = NULL, device = NULL", "UPDATE prepared SET home = NULL, pin = NULL")
    }
}
