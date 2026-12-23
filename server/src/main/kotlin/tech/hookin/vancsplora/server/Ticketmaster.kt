package tech.hookin.vancsplora.server

import java.io.InputStream
import java.util.Locale
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlinx.coroutines.delay
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.decodeFromStream
import tech.hookin.vancsplora.model.Api
import tech.hookin.vancsplora.model.CityEvent
import tech.hookin.vancsplora.model.Topic

/** British Columbia stays on UTC-7 all year since March 2026. Fixed here because older Java versions do not know. */
internal val VANCOUVER = UtcOffset(hours = -7).asTimeZone()

internal fun Clock.today(): LocalDate = now().toLocalDateTime(VANCOUVER).date

/**
 * Events from the Ticketmaster Discovery API. The terms (https://developer.ticketmaster.com/support/terms-of-use/)
 * allow keeping event details only for a reasonable period and ask for removals within 24 hours. So the feed drops its
 * copy after two days, and [hidden] leaves events out. We keep no pictures and always link to the event's own page.
 */
class Ticketmaster(
    private val out: Outbound,
    private val key: String,
    private val hidden: Set<String> = emptySet(),
    private val clock: Clock = Clock.System,
) {
    /** Six months, a month at a time, because one search stops at 1,000 results. */
    suspend fun events(): List<CityEvent> {
        val found = mutableListOf<CityEvent>()
        val now = Instant.fromEpochSeconds(clock.now().epochSeconds)
        repeat(MONTHS) { month ->
            var number = 0
            do {
                val answer = page(now + (30 * month).days, now + (30 * (month + 1)).days, number)
                answer.embedded?.events.orEmpty().mapNotNullTo(found) { cityEvent(it, clock.today()) }
                number++
                // They allow five requests a second.
                delay(400.milliseconds)
            } while (number < answer.page.totalPages && number < MAX_PAGES)
        }
        return tidyEvents(found, hidden)
    }

    private suspend fun page(from: Instant, to: Instant, number: Int): TmAnswer = out.fetch(
        Outbound.TICKETMASTER, "/discovery/v2/events.json",
        mapOf(
            "apikey" to key,
            // The middle of Burnaby. 40 km reaches Horseshoe Bay, Langley and Maple Ridge.
            "geoPoint" to "c2b8180", "radius" to "40", "unit" to "km", "countryCode" to "CA",
            "startDateTime" to "$from", "endDateTime" to "$to",
            "includeTest" to "no", "locale" to "*", "sort" to "date,asc",
            "size" to "$PAGE_SIZE", "page" to "$number",
        ),
        maxBytes = 12_000_000, read = ::readEvents,
    )

    private companion object {
        const val MONTHS = 6
        const val PAGE_SIZE = 200
        const val MAX_PAGES = 5
    }
}

@Serializable
internal data class TmAnswer(@SerialName("_embedded") val embedded: Events? = null, val page: Page = Page()) {
    @Serializable data class Events(val events: List<TmEvent> = emptyList())
    @Serializable data class Page(val totalPages: Int = 0)
}

@Serializable
internal data class TmEvent(
    val id: String,
    val name: String,
    val url: String? = null,
    val test: Boolean = false,
    val dates: Dates = Dates(),
    val classifications: List<Classification> = emptyList(),
    val priceRanges: List<Price> = emptyList(),
    @SerialName("_embedded") val embedded: Embedded? = null,
) {
    @Serializable data class Dates(val start: Start? = null, val end: End? = null, val status: Status? = null)
    @Serializable data class Start(
        val localDate: String? = null,
        val localTime: String? = null,
        val dateTBA: Boolean = false,
        val dateTBD: Boolean = false,
        val timeTBA: Boolean = false,
        val noSpecificTime: Boolean = false,
    )
    @Serializable data class End(val localDate: String? = null)
    @Serializable data class Status(val code: String? = null)
    @Serializable data class Named(val name: String? = null)
    @Serializable data class Classification(
        val primary: Boolean = false,
        val family: Boolean = false,
        val segment: Named? = null,
        val genre: Named? = null,
        val subGenre: Named? = null,
    )
    @Serializable data class Price(val currency: String? = null, val min: Double? = null, val max: Double? = null)
    @Serializable data class Embedded(val venues: List<Venue> = emptyList())
    @Serializable data class Venue(val name: String? = null, val city: Named? = null)
}

@OptIn(ExperimentalSerializationApi::class)
internal fun readEvents(from: InputStream): TmAnswer = Api.json.decodeFromStream(from)

/** Null for anything we cannot show well: cancelled, undated, or without a link to the ticket page. */
internal fun cityEvent(from: TmEvent, today: LocalDate): CityEvent? {
    val start = from.dates.start ?: return null
    if (from.test || start.dateTBA || start.dateTBD || from.dates.status?.code in setOf("cancelled", "canceled")) return null
    val date = start.localDate?.let(LocalDate.Formats.ISO::parseOrNull) ?: return null
    val kind = from.classifications.firstOrNull { it.primary } ?: from.classifications.firstOrNull()
    val venue = from.embedded?.venues?.firstOrNull()
    val price = from.priceRanges.firstOrNull { it.currency == "CAD" && it.min != null }
    return CityEvent(
        id = "tm-${from.id}",
        name = clean(from.name, 200) ?: return null,
        summary = kind?.let(::described) ?: "Event",
        topics = topics(kind, free = price?.max == 0.0),
        start = date,
        end = from.dates.end?.localDate?.let(LocalDate.Formats.ISO::parseOrNull)?.takeIf { it > date },
        startTime = start.localTime?.take(5)?.takeIf { !start.timeTBA && !start.noSpecificTime && TIME.matches(it) },
        venue = clean(venue?.name, 120),
        area = clean(venue?.city?.name, 60),
        price = price?.let(::priceText),
        url = webAddress(from.url?.replaceFirst("http://", "https://")) ?: return null,
        source = "Ticketmaster",
        checked = today,
    )
}

/** Soonest first, without removed events and without the second listing that VIP packages get. */
internal fun tidyEvents(events: List<CityEvent>, hidden: Set<String>): List<CityEvent> = events
    // An address hides everything under it: ids change when an event moves, its page does not.
    .filter { event -> event.id !in hidden && event.id.removePrefix("tm-") !in hidden && hidden.none { it.startsWith("https://") && event.url.startsWith(it) } }
    .distinctBy { it.id }
    .sortedWith(compareBy({ it.start }, { it.startTime ?: "" }, { it.name }, { it.id }))
    .distinctBy { listOf(it.name, it.start, it.startTime, it.venue) }

private val TIME = Regex("([01]\\d|2[0-3]):[0-5]\\d")
private val NOTHING = setOf("undefined", "other", "miscellaneous")

private fun TmEvent.Named?.useful(): String? = this?.name?.takeIf { it.lowercase() !in NOTHING }

private fun described(kind: TmEvent.Classification): String =
    clean(listOfNotNull(kind.genre.useful(), kind.subGenre.useful()).distinct().joinToString(", "), 120)
        ?: clean(kind.segment.useful(), 120) ?: "Event"

internal fun topics(kind: TmEvent.Classification?, free: Boolean = false): Set<Topic> = buildSet {
    val words = listOfNotNull(kind?.segment, kind?.genre, kind?.subGenre).joinToString(" ") { it.name.orEmpty() }.lowercase()
    when (kind?.segment?.name) {
        "Music" -> add(Topic.Music)
        "Sports" -> add(Topic.Sports)
        "Arts & Theatre", "Film" -> add(Topic.Arts)
    }
    if (kind?.family == true || FAMILY.any { it in words }) add(Topic.Family)
    if ("food" in words) add(Topic.Food)
    if ("holiday" in words || "christmas" in words) add(Topic.Seasonal)
    if (free) add(Topic.Free)
}

private val FAMILY = listOf("family", "children", "circus", "ice shows", "puppetry")

private fun priceText(price: TmEvent.Price): String? {
    val min = price.min ?: return null
    val max = price.max ?: min
    fun money(value: Double) = if (value % 1.0 == 0.0) "$${value.toInt()}" else String.format(Locale.ROOT, "$%.2f", value)
    return when {
        max == 0.0 -> "Free"
        max > min -> "${money(min)} to ${money(max)}"
        else -> money(min)
    }
}
