package tech.hookin.vancsplora.model

import kotlin.time.Instant
import kotlinx.serialization.Serializable

// ---- Where the crew is ----

/** How much of a position others see. [About] is [Api.snap] of it. */
@Serializable enum class Showing { Off, About, Exact }

/**
 * What a member decided about showing where they are. Only one phone at a time tells the server, or a tablet at home
 * would argue with the phone in the pocket: the first one that sends anything but [Showing.Off], until another takes over.
 */
@Serializable
data class Sharing(
    /** Null until they have been asked. That counts as [Showing.Off]. */
    val showing: Showing? = null,
    /** Ids of members who do not see it. Everyone else in the crew does, also who joins later. */
    val hiddenFrom: Set<String> = emptySet(),
    /**
     * In an answer: whether the phone that asks is the one that tells. In a request, true takes over from another phone,
     * and false leaves that as it is.
     */
    val fromHere: Boolean = false,
)

/** Where a phone is. The app sends [Api.snap] of it for [Showing.About], and the server snaps it again. */
@Serializable data class Position(val point: GeoPoint)

/** Someone who shows where they are. The server keeps this one position only, and forgets it after 7 days. */
@Serializable
data class Seen(
    val member: Member,
    val point: GeoPoint,
    val showing: Showing,
    val at: Instant,
    /** In Metro Vancouver. */
    val inTown: Boolean,
)

// ---- Lists of a household ----

@Serializable enum class ChecklistKind { Shopping, ToDo }

/**
 * A list, or one line of a list. Phones make these with ids of their own, also offline.
 *
 * What it says and whether it is ticked change apart from each other, each with its own time. So a tick on one phone
 * and a correction on another at the same moment both stay, see [Checklists.merged].
 */
@Serializable
data class Entry(
    val id: String,
    /** The list this line is on. Null for a list itself. */
    val list: String? = null,
    /** For a list. */
    val kind: ChecklistKind? = null,
    val text: String,
    val made: Instant,
    /** When [text] or [gone] last changed. */
    val written: Instant = made,
    /** Removed, and for good: whatever another phone wrote meanwhile. It travels like any other change. The lines of a list that is gone are gone too. */
    val gone: Boolean = false,
    val done: Boolean = false,
    /** When [done] last changed. */
    val ticked: Instant = made,
    /** Id of the member who ticked it last. Set by the server. */
    val by: String? = null,
)

/** Works like [SyncRequest], for what a household shares. [after] is [ChecklistAnswer.at] of the last answer, 0 the first time. */
@Serializable data class ChecklistRequest(val after: Long = 0, val entries: List<Entry> = emptyList())

/** Works like [SyncAnswer], also when [at] is below [ChecklistRequest.after]. [refused] holds ids. */
@Serializable data class ChecklistAnswer(val at: Long, val entries: List<Entry>, val more: Boolean = false, val refused: List<String> = emptyList())

object Checklists {
    /** One entry from two versions of it: the later text and the later tick, and gone when one of them is. The same whatever the order, on phones and server alike. */
    fun merged(a: Entry, b: Entry): Entry {
        val words = maxOf(a, b, compareBy({ it.gone }, { it.written }, { it.text }, { it.list.orEmpty() }, { it.kind }))
        val tick = maxOf(a, b, compareBy({ it.ticked }, { it.done }, { it.by.orEmpty() }))
        return words.copy(made = minOf(a.made, b.made), done = tick.done, ticked = tick.ticked, by = tick.by)
    }

    /** What to show: lists in the order they were made. */
    fun lists(all: Collection<Entry>): List<Entry> = all.filter { it.list == null && !it.gone }.sortedWith(compareBy({ it.made }, { it.id }))

    /** The lines of [list]: open ones as they were written down, then what is done, the latest first. */
    fun lines(all: Collection<Entry>, list: String): List<Entry> {
        val (done, open) = all.filter { it.list == list && !it.gone }.partition { it.done }
        return open.sortedWith(compareBy({ it.made }, { it.id })) + done.sortedWith(compareByDescending<Entry> { it.ticked }.thenBy { it.id })
    }
}

/**
 * The events of [MemberApi.LIVE]. They carry no data: a phone that hears one asks for what is new. So nothing private
 * is on the line, and an event that gets lost does no harm.
 */
object LiveEvent {
    const val LISTS = "lists"
    const val CREW = "crew"
}
