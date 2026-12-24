package tech.hookin.vancsplora.server

import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.atStartOfDayIn
import tech.hookin.vancsplora.model.*

/** Who is asking, known from the token. */
class Caller(val member: String, val device: String, val owner: Boolean)

/** This device was removed between two steps of one request. */
class SignedOut : Exception("Signed out")

/** Members, their phones, invitations and feature requests. Every question is limited to the [Caller]. [live] are the phones that listen for changes. */
class Accounts(private val database: Database, private val clock: Clock = Clock.System, val live: Live = Live()) {
    private fun now() = clock.now().toEpochMilliseconds()

    /** Work in the name of [caller], who may have been removed since the token was checked. */
    suspend fun <T> write(caller: Caller, work: Tx.() -> T): T = database.write { check(caller); work() }
    suspend fun <T> read(caller: Caller, work: Tx.() -> T): T = database.read { check(caller); work() }

    /** Like [write], and what was there before does not stay behind in the log file either. Goes on to the end when the phone hangs up. */
    suspend fun <T> erase(caller: Caller, work: Tx.() -> T): T = withContext(NonCancellable) { write(caller, work).also { database.forget() } }

    private fun Tx.check(caller: Caller) {
        one("SELECT 1 FROM device WHERE id = ? AND member = ?", caller.device, caller.member) { } ?: throw SignedOut()
    }

    /** Null for a token that nobody has. Notes the day, once a day. */
    suspend fun caller(token: String): Caller? {
        val today = clock.today().toEpochDays()
        val (caller, seen, arriving) = database.read {
            one("SELECT m.id, d.id, m.owner, d.seen, EXISTS (SELECT 1 FROM prepared p WHERE p.device = d.id) FROM device d JOIN member m ON m.id = d.member WHERE d.token = ?", Secrets.hash(token)) {
                Triple(Caller(it.text(0), it.text(1), it.flag(2)), it.long(3), it.flag(4))
            }
        } ?: return null
        // The phone has its answer. The home is there now and must not stay here, not even in the log of the database.
        if (arriving) withContext(NonCancellable) {
            database.write { run("UPDATE prepared SET home = NULL, device = NULL, attempt = NULL, pin = NULL WHERE device = ?", caller.device) }
            database.forget()
        }
        if (seen != today) database.write { run("UPDATE device SET seen = ? WHERE id = ?", today, caller.device) }
        return caller
    }

    // ---- Coming and going ----

    /**
     * Null when the code is wrong, used or too old. All three take the same way through here: an attempt to take the
     * code away that finds nothing. Because the code goes in that one step, two phones can never both use it.
     */
    suspend fun join(code: String, name: String, platform: Platform, device: String): Session? {
        val hash = Secrets.hash(InviteCode.read(code).orEmpty())
        val token = Secrets.token()
        val (session, people) = database.write {
            val invite = one("DELETE FROM invite WHERE code = ? AND expires > ? RETURNING inviter, existing, kind, household", hash, now()) {
                TakenInvite(it.text(0), it.textOrNull(1), it.text(2), it.flag(3))
            } ?: return@write null to emptyList()
            val member = invite.existing ?: newMember(name, invite.kind, if (invite.household) householdOf(invite.inviter) else null).also { connect(it, invite.inviter) }
            val phone = newDevice(member, platform, device, token)
            // Whoever has a phone has come.
            if (invite.existing != null) run("UPDATE prepared SET came = 1, attempt = NULL, device = ? WHERE member = ?", phone, member)
            Session(token, account(member, phone), homeOf(member)) to if (invite.existing == null) all(PEOPLE, member) { it.text(0) } else emptyList()
        }
        live.tell(LiveEvent.CREW, people)
        return session
    }

    private fun Tx.newDevice(member: String, platform: Platform, name: String, token: String): String = Secrets.id().also { id ->
        run(
            "INSERT INTO device (id, member, name, platform, token, seen, made) VALUES (?, ?, ?, ?, ?, ?, ?)",
            id, member, name, platform, Secrets.hash(token), clock.today().toEpochDays(), now(),
        )
    }

    // ---- Prepared accounts ----

    /**
     * Makes an account for everyone in [people] who is not there yet, all connected with each other and with everyone
     * else. The code with which each of them can say who they are is in their apps already, so one that still works is only
     * extended, and [Preparation.code] is null. Null altogether when one of them would be a second owner.
     */
    suspend fun prepare(people: List<Prepared>): Preparation? = database.write {
        // Someone may have changed their name since they were in the file.
        fun there(name: String) = one("SELECT member FROM prepared WHERE name = ?", name) { it.text(0) } ?: one("SELECT id FROM member WHERE name = ?", name) { it.text(0) }
        val wanted = people.filter { there(it.name) == null }
        // For whoever starts [again]: their first phone took the home along.
        people.forEach { person ->
            person.home?.let { run("UPDATE prepared SET home = ? WHERE name = ? AND came = 0 AND home IS NULL", Api.json.encodeToString(Home.serializer(), it), person.name) }
        }
        if (wanted.any { it.owner } && one("SELECT 1 FROM member WHERE owner = 1") { } != null) return@write null
        // Someone who is added later moves in with those who are there already.
        val homes = people.filter { it.household != null }.mapNotNull { person ->
            there(person.name)?.let { person.household!! to householdOf(it) }
        }.toMap().toMutableMap()
        val made = wanted.map { person ->
            val id = newMember(person.name, person.kind.name, person.household?.let(homes::get), person.owner)
            person.household?.let { homes[it] = householdOf(id) }
            all("SELECT id FROM member") { it.text(0) }.forEach { connectPair(id, it) }
            val pin = Secrets.pin()
            run("INSERT INTO prepared (member, name, home, pin) VALUES (?, ?, ?, ?)", id, person.name, person.home?.let { Api.json.encodeToString(Home.serializer(), it) }, Secrets.hashPin(id, pin))
            person.name to pin
        }
        val until = Instant.fromEpochMilliseconds(now()) + FAMILY_VALID
        val works = run("UPDATE family SET expires = ? WHERE expires > ?", until.toEpochMilliseconds(), now()) > 0
        Preparation(made, if (works) null else familyCode().first, until)
    }

    /** [made] are the new ones, each with the PIN only they should get. */
    class Preparation(val made: List<Pair<String, String>>, val code: String?, val until: Instant)

    /** Another PIN for someone who has not come yet. The old one ends, and so does waiting after wrong ones. */
    suspend fun newPin(name: String): String? = database.write {
        val member = one("SELECT p.member FROM prepared p JOIN member m ON m.id = p.member WHERE p.came = 0 AND (p.name = ?1 OR m.id = ?1)", name) { it.text(0) } ?: return@write null
        Secrets.pin().also { run("UPDATE prepared SET pin = ?, wrong = 0, again = 0 WHERE member = ?", Secrets.hashPin(member, it), member) }
    }

    /**
     * As if they had never come, with a new PIN: their phones are signed out, and what they saved and told is gone. What
     * they asked for stays, and so do the lists of their household while someone else there has a phone. Null when nobody
     * in the owner's file is called that.
     */
    suspend fun again(name: String): String? = database.write {
        val member = one("SELECT member FROM prepared WHERE name = ?1 OR member = ?1", name) { it.text(0) } ?: return@write null
        listOf(
            "DELETE FROM device WHERE member = ?", "DELETE FROM invite WHERE existing = ?", "DELETE FROM kept WHERE member = ?", "DELETE FROM search_wish WHERE member = ?",
            "DELETE FROM position WHERE member = ?", "DELETE FROM sharing WHERE member = ?", "DELETE FROM hidden WHERE member = ?", "DELETE FROM landing WHERE member = ?",
            "UPDATE member SET name = (SELECT name FROM prepared WHERE member = member.id), start_lat = NULL, start_lon = NULL, page_figures = 1, page_saved = 0 WHERE id = ?",
            """DELETE FROM entry WHERE household = (SELECT household FROM member WHERE id = ?)
                AND NOT EXISTS (SELECT 1 FROM device d JOIN member m ON m.id = d.member WHERE m.household = entry.household)""",
        ).forEach { run(it, member) }
        Secrets.pin().also { run("UPDATE prepared SET came = 0, device = NULL, attempt = NULL, pin = ?, wrong = 0, again = 0 WHERE member = ?", Secrets.hashPin(member, it), member) }
    }.also { database.forget() }

    /** A new code for those who have not come yet. The old one ends. Null when everyone is there. */
    suspend fun newFamilyCode(): Triple<List<String>, String, Instant>? = database.write {
        val waiting = all("SELECT m.name FROM prepared p JOIN member m ON m.id = p.member WHERE p.came = 0 ORDER BY m.name") { it.text(0) }
        if (waiting.isEmpty()) return@write null
        val (code, until) = familyCode()
        Triple(waiting, code, until)
    }

    private fun Tx.familyCode(): Pair<String, Instant> {
        val code = Secrets.code()
        val until = Instant.fromEpochMilliseconds(now()) + FAMILY_VALID
        run("DELETE FROM family")
        run("INSERT INTO family (code, expires) VALUES (?, ?)", Secrets.hash(code), until.toEpochMilliseconds())
        return code to until
    }

    private fun Tx.isFamily(code: String) = one("SELECT 1 FROM family WHERE code = ? AND expires > ?", Secrets.hash(InviteCode.read(code).orEmpty()), now()) { } != null

    /** Who has not come yet. Null when the code is wrong or too old. */
    suspend fun expected(code: String): List<Member>? = database.read {
        if (!isFamily(code)) null
        else all("SELECT id, name, kind FROM member WHERE id IN (SELECT member FROM prepared WHERE came = 0) ORDER BY name, id", read = ::member)
    }

    /**
     * [member] has come, with their first phone. Each account can be taken once: [Taken.Gone] when it was. Only the phone that
     * took it may ask again with the same [attempt], until it has used its token, because an answer can get lost on the way.
     * After every [PIN_ATTEMPTS] wrong PINs the next one has to wait, each time twice as long.
     */
    suspend fun claim(code: String, member: String, pin: String, platform: Platform, device: String, attempt: String?): Taken {
        val token = Secrets.token()
        val secret = attempt?.takeIf { it.length >= 32 }?.let(Secrets::hash)
        return database.write {
            if (!isFamily(code)) return@write Taken.Wrong
            val (before, phone) = one("SELECT came, attempt, device FROM prepared WHERE member = ?", member) {
                (if (it.flag(0)) it.textOrNull(1) ?: "" else null) to it.textOrNull(2)
            } ?: return@write Taken.Gone
            if (before != null) {
                if (secret == null || before != secret) return@write Taken.Gone
                run("DELETE FROM device WHERE id = ? AND member = ?", phone, member)
            } else {
                val (right, wrong, again) = one("SELECT pin, wrong, again FROM prepared WHERE member = ?", member) { Triple(it.textOrNull(0), it.int(1), it.long(2)) }!!
                if (again > now()) return@write Taken.Wait((again - now()).milliseconds)
                if (right != Secrets.hashPin(member, pin)) {
                    val tries = wrong + 1
                    val wait = if (tries % PIN_ATTEMPTS == 0) minOf(PIN_WAIT * (1 shl (tries / PIN_ATTEMPTS - 1).coerceAtMost(10)), 1.days) else Duration.ZERO
                    run("UPDATE prepared SET wrong = ?, again = ? WHERE member = ?", tries, now() + wait.inWholeMilliseconds, member)
                    return@write Taken.NotThem
                }
            }
            val new = newDevice(member, platform, device, token)
            run("UPDATE prepared SET came = 1, attempt = ?, device = ? WHERE member = ?", secret, new, member)
            Taken.Yes(Session(token, account(member, new), homeOf(member)))
        }
    }

    private fun Tx.homeOf(member: String): Home? =
        all("SELECT home FROM prepared WHERE member = ?", member) { it.textOrNull(0) }.firstOrNull()?.let { Api.json.decodeFromString(Home.serializer(), it) }

    sealed interface Taken {
        class Yes(val session: Session) : Taken
        data object Gone : Taken
        data object NotThem : Taken
        class Wait(val time: Duration) : Taken
        data object Wrong : Taken
    }

    private class TakenInvite(val inviter: String, val existing: String?, val kind: String, val household: Boolean)

    private fun Tx.householdOf(member: String): String = one("SELECT household FROM member WHERE id = ?", member) { it.text(0) }!!

    private fun Tx.newMember(name: String, kind: String, household: String?, owner: Boolean = false): String {
        val home = household ?: Secrets.id().also { run("INSERT INTO household (id) VALUES (?)", it) }
        val id = Secrets.id()
        run("INSERT INTO member (id, household, name, kind, owner, made) VALUES (?, ?, ?, ?, ?, ?)", id, home, name, kind, owner, now())
        return id
    }

    /** With [inviter] and everyone they are connected to. */
    private fun Tx.connect(member: String, inviter: String) {
        val others = all("SELECT CASE a WHEN ?1 THEN b ELSE a END FROM connection WHERE a = ?1 OR b = ?1", inviter) { it.text(0) } + inviter
        others.forEach { connectPair(member, it) }
    }

    private fun Tx.connectPair(one: String, other: String) {
        if (one != other) run("INSERT OR IGNORE INTO connection (a, b) VALUES (?, ?)", minOf(one, other), maxOf(one, other))
    }

    /** Null when there are too many open ones. */
    suspend fun invite(caller: Caller, asked: InviteRequest): Invite? = write(caller) {
        run("DELETE FROM invite WHERE expires <= ?", now())
        if (one("SELECT COUNT(*) FROM invite WHERE inviter = ?", caller.member) { it.int(0) }!! >= MOST_INVITES) return@write null
        val (code, expires) = newCode(caller.member, null, asked.kind, asked.household)
        Invite(code, asked.kind, asked.household, expires)
    }

    private fun Tx.newCode(inviter: String, existing: String?, kind: MemberKind, household: Boolean): Pair<String, Instant> {
        val code = Secrets.code()
        val expires = Instant.fromEpochMilliseconds(now()) + VALID
        run(
            "INSERT INTO invite (code, inviter, existing, kind, household, expires) VALUES (?, ?, ?, ?, ?, ?)",
            Secrets.hash(code), inviter, existing, kind, household, expires.toEpochMilliseconds(),
        )
        return code to expires
    }

    /** The first member, with a code for their first phone. Null when there is an owner already. */
    suspend fun makeOwner(name: String): Pair<String, Instant>? = database.write {
        if (one("SELECT 1 FROM member WHERE owner = 1") { } != null) return@write null
        val owner = newMember(name, MemberKind.Vancouverite.name, household = null, owner = true)
        // Only when an earlier owner has left: the new one invites for everybody, so knows everybody.
        all("SELECT id FROM member") { it.text(0) }.forEach { connectPair(owner, it) }
        newCode(owner, owner, MemberKind.Vancouverite, household = true)
    }

    /** Id, name and kind of everyone called [name], or of the one with that id. */
    suspend fun named(name: String): List<Member> = database.read { all("SELECT id, name, kind FROM member WHERE name = ?1 OR id = ?1 ORDER BY made", name, read = ::member) }

    /** A code that signs another phone in as [member]. */
    suspend fun newDevice(member: Member): Pair<String, Instant> = database.write { newCode(member.id, member.id, member.kind, household = true) }

    // ---- Me ----

    suspend fun account(caller: Caller): Account = read(caller) { account(caller.member, caller.device) }

    internal fun Tx.account(member: String, device: String): Account {
        val connected = "SELECT CASE a WHEN ?1 THEN b ELSE a END FROM connection WHERE a = ?1 OR b = ?1"
        val home = "(SELECT household FROM member WHERE id = ?1)"
        return one("SELECT id, name, kind, owner, start_lat, start_lon, page_figures, page_saved FROM member WHERE id = ?", member) { row ->
            Account(
                me = member(row), owner = row.flag(3),
                household = all("SELECT id, name, kind FROM member WHERE household = $home AND id <> ?1 ORDER BY name, id", member, read = ::member),
                friends = all("SELECT id, name, kind FROM member WHERE id IN ($connected) AND household <> $home ORDER BY name, id", member, read = ::member),
                devices = all("SELECT id, name, platform, seen FROM device WHERE member = ? ORDER BY made, id", member) {
                    Device(it.text(0), it.text(1), Platform.valueOf(it.text(2)), it.text(0) == device, LocalDate.fromEpochDays(it.int(3)).atStartOfDayIn(VANCOUVER))
                },
                start = row.doubleOrNull(4)?.let { lat -> row.doubleOrNull(5)?.let { lon -> GeoPoint(lat, lon) } },
                sharing = sharing(member, device),
                page = PageChoice(row.flag(6), row.flag(7)),
            )
        }!!
    }

    private fun Tx.sharing(member: String, device: String): Sharing {
        val (showing, teller) = one("SELECT showing, device FROM sharing WHERE member = ?", member) { it.textOrNull(0)?.let(Showing::valueOf) to it.textOrNull(1) } ?: (null to null)
        return Sharing(showing, all("SELECT other FROM hidden WHERE member = ? ORDER BY other", member) { it.text(0) }.toSet(), fromHere = teller == device)
    }

    internal fun member(row: Row) = Member(row.text(0), row.text(1), MemberKind.valueOf(row.text(2)))

    suspend fun update(caller: Caller, details: MyDetails): Account = write(caller) {
        run(
            "UPDATE member SET name = ?, kind = ?, start_lat = ?, start_lon = ? WHERE id = ?",
            details.name, details.kind, details.start?.lat, details.start?.lon, caller.member,
        )
        account(caller.member, caller.device)
    }

    suspend fun choosePage(caller: Caller, choice: PageChoice): Account = write(caller) {
        run("UPDATE member SET page_figures = ?, page_saved = ? WHERE id = ?", choice.figures, choice.saved, caller.member)
        account(caller.member, caller.device)
    }

    /** The database takes everything that belongs to the member along, and the household when nobody is left in it. */
    suspend fun delete(caller: Caller) = remove(caller) {
        all("SELECT id FROM device WHERE member = ?", caller.member) { it.text(0) }.also { run("DELETE FROM member WHERE id = ?", caller.member) }
    }.let { }

    /** False when the caller has no such phone. The place that it told goes with it. */
    suspend fun removeDevice(caller: Caller, id: String): Boolean =
        remove(caller) { if (run("DELETE FROM device WHERE id = ? AND member = ?", id, caller.member) > 0) listOf(id) else emptyList() }.isNotEmpty()

    /** [work] says which phones it signed out. Their lines end at once, and nobody who hangs up in between can prevent that. */
    private suspend fun remove(caller: Caller, work: Tx.() -> List<String>): List<String> = withContext(NonCancellable) {
        val (gone, watching) = write(caller) { watchers(caller.member).let { work() to it } }
        live.end(gone)
        if (gone.isNotEmpty()) live.tell(LiveEvent.CREW, watching + caller.member, except = caller.device)
        database.forget()
        gone
    }

    /** [token] null switches push off. A phone that changed hands gets messages only for whoever uses it now. */
    suspend fun push(caller: Caller, token: String?) = write(caller) {
        if (token != null) run("UPDATE device SET push = NULL WHERE push = ? AND id <> ?", token, caller.device)
        else run("DELETE FROM push_outbox WHERE device = ?", caller.device)
        run("UPDATE device SET push = ? WHERE id = ?", token, caller.device)
        Unit
    }

    suspend fun platform(caller: Caller): Platform = read(caller) { one("SELECT platform FROM device WHERE id = ?", caller.device) { Platform.valueOf(it.text(0)) }!! }

    // ---- Feature requests ----

    private val requests = "SELECT r.id, r.text, r.status, r.made, r.changed, m.id, m.name, m.kind FROM feature_request r JOIN member m ON m.id = r.member"

    private fun request(row: Row) = FeatureRequest(
        row.text(0), row.text(1), RequestStatus.valueOf(row.text(2)), Member(row.text(5), row.text(6), MemberKind.valueOf(row.text(7))),
        Instant.fromEpochMilliseconds(row.long(3)), Instant.fromEpochMilliseconds(row.long(4)),
    )

    /** One's own, and for the owner everyone's unless [own]. */
    suspend fun requests(caller: Caller, own: Boolean = false): List<FeatureRequest> = read(caller) {
        all("$requests WHERE r.member = ? OR ? ORDER BY r.made DESC, r.id", caller.member, caller.owner && !own, read = ::request)
    }

    /** For the command line, which only someone with access to the laptop can use. */
    suspend fun allRequests(): List<FeatureRequest> = database.read { all("$requests ORDER BY r.made DESC, r.id", read = ::request) }

    /** Null when the caller sent [MOST_REQUESTS] within a day. */
    suspend fun ask(caller: Caller, text: String): FeatureRequest? = write(caller) {
        val now = now()
        val lately = one("SELECT COUNT(*) FROM feature_request WHERE member = ? AND made > ?", caller.member, now - 1.days.inWholeMilliseconds) { it.int(0) }!!
        if (lately >= MOST_REQUESTS) return@write null
        val id = Secrets.id()
        run("INSERT INTO feature_request (id, member, text, status, made, changed) VALUES (?, ?, ?, ?, ?, ?)", id, caller.member, text, RequestStatus.Received, now, now)
        one("SELECT id FROM member WHERE owner = 1") { it.text(0) }?.takeIf { it != caller.member }
            ?.let { tell(it, "There is a new feature request.", PushOpen.REQUESTS, now) }
        one("$requests WHERE r.id = ?", id, read = ::request)
    }

    suspend fun decide(caller: Caller, id: String, status: RequestStatus): FeatureRequest? = write(caller) { decide(id, status, by = caller.member) }
    suspend fun decide(id: String, status: RequestStatus): FeatureRequest? = database.write { decide(id, status, by = null) }

    /** Null when there is no such request. Its author hears about it, unless they decided it themselves. */
    private fun Tx.decide(id: String, status: RequestStatus, by: String?): FeatureRequest? {
        val now = now()
        val changed = run("UPDATE feature_request SET status = ?1, changed = ?2 WHERE id = ?3 AND status <> ?1", status, now, id) > 0
        val request = one("$requests WHERE r.id = ?", id, read = ::request) ?: return null
        if (changed && request.by.id != by) tell(request.by.id, "There is news about a feature you asked for.", PushOpen.REQUESTS, now)
        return request
    }

    companion object {
        val VALID = 7.days
        /** Until everyone has their phone in hand. */
        val FAMILY_VALID = 60.days
        /** From everywhere together. One address gets fewer, so nobody can easily keep somebody else waiting. */
        const val PIN_ATTEMPTS = 25
        private val PIN_WAIT = 15.minutes
        const val MOST_INVITES = 20
        const val MOST_REQUESTS = 20
    }
}
