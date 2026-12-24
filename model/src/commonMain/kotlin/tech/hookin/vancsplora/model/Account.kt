package tech.hookin.vancsplora.model

import kotlin.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * What members can do on top of the public [Api]. Phones only: the server refuses these paths to web pages.
 *
 * Everything except [JOIN] and [FAMILY] needs `Authorization: Bearer <token>`. Bodies and answers are JSON. A 401 means that this
 * device was signed out: the app forgets its token and keeps everything saved on the phone.
 *
 * - POST [JOIN] [JoinRequest] → [Session]. 404 when the code is wrong, used or too old, without saying which.
 * - POST [FAMILY] [FamilyCode] → List<[Member]>: whom the owner prepared an account for and who has not come yet, so empty
 *   when everyone is there. 404 as above.
 *   One of them joins through [JOIN] with the same code and their id in [JoinRequest.member]: 409 when someone was quicker,
 *   403 when the PIN is wrong, 429 after a few wrong ones.
 * - GET [ME] → [Account]; PUT [ME] [MyDetails] → [Account]; DELETE [ME] → 204, and everything about the member is gone
 * - GET [EXPORT] → [Export]
 * - POST [INVITES] [InviteRequest] → [Invite]. The owner only, otherwise 403.
 * - DELETE [DEVICES]`/{id}` → 204. Signing out is deleting the current device.
 * - PUT [PUSH] [PushTarget] → 204; DELETE [PUSH] → 204
 * - POST [SYNC] [SyncRequest] → [SyncAnswer]
 * - GET [REQUESTS] → List<[FeatureRequest]>, newest first: one's own, and for the owner everyone's
 * - POST [REQUESTS] [NewFeatureRequest] → [FeatureRequest]
 * - PUT [REQUESTS]`/{id}` [FeatureDecision] → [FeatureRequest]. The owner only.
 * - PUT [SHARING] [Sharing] → [Account]. [Showing.Off] deletes the position at once.
 * - PUT [POSITION] [Position] → 204. 409 when this member shows nothing, or shows it from another phone: then the app stops.
 * - GET [CREW] → List<[Seen]>: everyone connected who shows it to the one who asks, and oneself
 * - POST [LISTS] [ChecklistRequest] → [ChecklistAnswer], for the whole household
 * - GET [LIVE] → server-sent events, see [LiveEvent]. A comment every 20 seconds shows that the line still stands.
 */
object MemberApi {
    const val JOIN = "/v1/join"
    const val FAMILY = "/v1/join/family"
    const val ME = "/v1/me"
    const val EXPORT = "/v1/me/export"
    const val INVITES = "/v1/me/invites"
    const val DEVICES = "/v1/me/devices"
    const val PUSH = "/v1/me/push"
    const val SYNC = "/v1/me/sync"
    const val REQUESTS = "/v1/me/requests"
    const val SHARING = "/v1/me/sharing"
    const val POSITION = "/v1/me/position"
    /** With "/id" behind it: the page of one of them, a [MemberPage]. */
    const val CREW = "/v1/me/crew"
    const val PAGE = "/v1/me/page"
    /** GET for how the last search for events went, POST for a new one. Both answer with a [Hunt]. */
    const val HUNT = "/v1/me/hunt"
    const val LISTS = "/v1/me/lists"
    const val LIVE = "/v1/me/live"

    const val MAX_NAME = 40
    const val MAX_REQUEST = 1_000

    /** Of one [SyncRequest] or [SyncAnswer]. Whoever has more sends the rest in the next one. */
    const val SYNC_ITEMS = 200
    /** Characters of one [Kept.value] as JSON. */
    const val MAX_VALUE = 32_000
    /** Items one member may keep in all. */
    const val MAX_KEPT = 5_000
    /** Characters of [Entry.text]. */
    const val MAX_ENTRY = 200
    /** Entries one household may keep, lists and lines together. */
    const val MAX_ENTRIES = 2_000
}

/** Aliens are visitors from far away. */
@Serializable enum class MemberKind { Vancouverite, Alien }
@Serializable enum class Platform { Ios, Android }

@Serializable data class Member(val id: String, val name: String, val kind: MemberKind)

/**
 * With [member], [code] is that of the family, and [name] does not count. [pin] is the one the owner
 * gave that person. [attempt] is then a secret the phone made up: with
 * the same one it may ask again when it never heard the answer.
 */
@Serializable data class JoinRequest(
    val code: String, val name: String, val platform: Platform, val device: String, val member: String? = null, val attempt: String? = null,
    val pin: String? = null,
) {
    companion object { const val PIN_LENGTH = 6 }
}
@Serializable data class FamilyCode(val code: String)
/**
 * [token] is shown this one time. The server keeps only its hash. [home] is what the owner wrote down for a prepared
 * account. The server forgets it as soon as the phone uses its token: from then on it is only on the phone, like everyone's.
 */
@Serializable data class Session(val token: String, val account: Account, val home: Home? = null)

@Serializable
data class Account(
    val me: Member,
    /** The one who invites people and decides about feature requests. */
    val owner: Boolean = false,
    /** Who lives together, without [me]. */
    val household: List<Member> = emptyList(),
    /** Everyone else this member is connected to. */
    val friends: List<Member> = emptyList(),
    val devices: List<Device> = emptyList(),
    val start: GeoPoint? = null,
    val sharing: Sharing = Sharing(),
    val page: PageChoice = PageChoice(),
)

/** What the others see on someone's page beside the name: [figures] are likes and the logbook in numbers, [saved] the saved trips and ideas. */
@Serializable data class PageChoice(val figures: Boolean = true, val saved: Boolean = false)

/**
 * Someone's page as the others see it. Null is what they keep to themselves. Money, dates and company are never in it.
 * Activities go by [Activity.name], so that an older app only misses those it does not know.
 */
@Serializable
data class MemberPage(
    val member: Member, val likes: List<String>? = null, val figures: LogFigures? = null,
    /** Ids in the catalogue. */
    val trips: List<String>? = null, val ideas: List<String>? = null,
)

/** [activities] says in how many adventures there was each, most first. */
@Serializable data class LogFigures(val adventures: Int, val places: Int, val km: Int, val activities: Map<String, Int> = emptyMap())

@Serializable
data class Device(val id: String, val name: String, val platform: Platform, val current: Boolean, /** To the day. */ val seen: Instant? = null)

/**
 * [start] is where saved searches count travel from: [Api.snap] of the home, never the home itself, and only sent while
 * there is a saved search. The server snaps it again.
 */
@Serializable data class MyDetails(val name: String, val kind: MemberKind, val start: GeoPoint? = null)

/** [household] is true for someone who lives with the owner. */
@Serializable data class InviteRequest(val kind: MemberKind, val household: Boolean)
@Serializable data class Invite(val code: String, val kind: MemberKind, val household: Boolean, val expires: Instant)

/** Codes are read out and typed, so there are no letters that look like others. 20 of these are 100 bits. */
object InviteCode {
    const val LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    const val LENGTH = 20

    /** "abcd-efgh ..." as people type it, or the end of an invitation link. Null when it cannot be a code. */
    fun read(text: String): String? = text.trim().substringAfterLast('#').substringAfterLast('/').uppercase()
        .filter { it != '-' && !it.isWhitespace() }.takeIf { it.length == LENGTH && it.all(LETTERS::contains) }

    /** In groups of four: ABCD-EFGH-... */
    fun show(code: String): String = code.chunked(4).joinToString("-")
}

@Serializable data class PushTarget(val platform: Platform, val token: String)

/** What a notification opens, in its `open` field. The text itself says as little as possible. */
object PushOpen {
    const val WISHES = "wishes"
    const val REQUESTS = "requests"
    const val CREW = "crew"
}

@Serializable enum class RequestStatus { Received, Approved, Building, Ready, Declined }
@Serializable data class NewFeatureRequest(val text: String)
@Serializable data class FeatureDecision(val status: RequestStatus)
@Serializable data class FeatureRequest(val id: String, val text: String, val status: RequestStatus, val by: Member, val at: Instant, val changed: Instant = at)

/** Everything the server knows about a member, for "download my data". */
@Serializable
data class Export(
    val account: Account, val kept: List<Kept>, val requests: List<FeatureRequest>, val made: Instant,
    val position: Seen? = null, val lists: List<Entry> = emptyList(),
)

/**
 * A search for new events that some member asked for. [done] of [total] websites have answered or [failed]. [fresh] are the
 * ids of what was not there before. For [wait] more seconds there will be no other search.
 */
@Serializable
data class Hunt(
    val running: Boolean, val done: Int = 0, val total: Int = 0, val failed: Int = 0, val finished: Instant? = null, val fresh: List<String> = emptyList(), val wait: Int = 0,
) {
    companion object { const val MAX_FRESH = 200 }
}

// ---- Keeping phones the same ----

/**
 * What is kept in step. The ids are those of the things themselves, or [Activity.name] for [KeptKind.Like]. A server or
 * phone that is older than a kind skips it without a word, so a server always learns a new one before the apps do.
 */
@Serializable enum class KeptKind { Trip, Idea, Plan, Like, Done, List, Wish, Film, Event }

/**
 * One saved thing. [value] is the [DayPlan], [Done], [PlaceList], [Wish], [Film] or [CityEvent] as JSON, and `true` for what is only an id.
 * Null means that it was removed: that has to travel too, or another phone would bring it back.
 */
@Serializable data class Kept(val kind: KeptKind, val id: String, val value: JsonElement? = null, val changed: Instant)

/** [after] is [SyncAnswer.at] of the last answer, 0 the first time. */
@Serializable data class SyncRequest(val after: Long = 0, val items: List<Kept> = emptyList())

/**
 * What changed since [SyncRequest.after], also through the request itself. Ask again from [at] while there is [more].
 *
 * An [at] below [SyncRequest.after] means that the server went back to an older copy of its database. Then it took in
 * nothing of this request: read everything from 0, and send what it does not have.
 */
@Serializable data class SyncAnswer(
    val at: Long, val items: List<Kept>, val more: Boolean = false,
    /** Sent, but not kept: there is no room left ([MemberApi.MAX_KEPT]), or it is nothing the server can read. */
    val refused: List<KeptKey> = emptyList(),
)

@Serializable data class KeptKey(val kind: KeptKind, val id: String)
val Kept.key get() = KeptKey(kind, id)

object Sync {
    /**
     * Which of two versions stays, on every phone and on the server alike: the later one, and of two from the same
     * moment always the same one, whichever arrives first.
     */
    fun later(a: Kept, b: Kept): Kept = when {
        a.changed != b.changed -> if (a.changed > b.changed) a else b
        a.value.toString() >= b.value.toString() -> a
        else -> b
    }

    /** What someone did between two looks at what is saved on a phone. */
    fun changes(before: Map<KeptKey, JsonElement>, now: Map<KeptKey, JsonElement>, at: Instant): List<Kept> =
        now.filter { (key, value) -> before[key] != value }.map { (key, value) -> Kept(key.kind, key.id, value, at) } +
            (before.keys - now.keys).map { Kept(it.kind, it.id, null, at) }

    /**
     * What a phone has after an answer. Its own changes that are still [waiting] to be sent stay when they are later.
     */
    fun merged(mine: Map<KeptKey, JsonElement>, waiting: List<Kept>, incoming: List<Kept>): Map<KeptKey, JsonElement> {
        val own = waiting.associateBy { it.key }
        val all = mine.toMutableMap()
        incoming.forEach { theirs ->
            val wins = own[theirs.key]?.let { later(it, theirs) } ?: theirs
            wins.value?.let { all[theirs.key] = it } ?: all.remove(theirs.key)
        }
        return all
    }
}
