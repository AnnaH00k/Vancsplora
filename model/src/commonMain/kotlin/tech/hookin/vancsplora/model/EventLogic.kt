package tech.hookin.vancsplora.model

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.number
import kotlinx.datetime.plus
import kotlin.math.roundToInt

enum class DateFilter { Any, Weekend, Week, Month }

/** Dates in events: an event with only an [CityEvent.end] is running already, and one with neither has no confirmed dates. */
val CityEvent.isDated: Boolean get() = start != null || end != null
private val CityEvent.lastDay: LocalDate? get() = end ?: start

/** For children and nobody else, such as story time. */
val CityEvent.isForChildren: Boolean get() = Topic.Family in topics && (topics - setOf(Topic.Family, Topic.Free, Topic.Seasonal)).isEmpty() && startTime != null

/** An event that comes back, such as a weekly film night, once with its next date and how many more there are. */
fun onePerSeries(events: List<CityEvent>): List<Pair<CityEvent, Int>> =
    events.groupBy { listOf(eventKey(it.name), it.source, it.venue) }.values.map { same -> same.minWith(compareBy(nullsLast()) { it.start }) to same.size - 1 }

fun CityEvent.isOver(today: LocalDate): Boolean = lastDay?.let { it < today } ?: false

/** The days a filter covers, or null for any time. */
fun DateFilter.days(today: LocalDate): ClosedRange<LocalDate>? = when (this) {
    DateFilter.Any -> null
    DateFilter.Weekend -> {
        val sunday = today.plus(7 - today.dayOfWeek.isoDayNumber, DateTimeUnit.DAY)
        maxOf(today, sunday.plus(-1, DateTimeUnit.DAY))..sunday
    }
    DateFilter.Week -> today..today.plus(6, DateTimeUnit.DAY)
    DateFilter.Month -> today..today.plus(29, DateTimeUnit.DAY)
}

/** Events without confirmed dates only match "any time". */
fun CityEvent.isWithin(days: ClosedRange<LocalDate>?): Boolean {
    if (days == null) return true
    val last = lastDay ?: return false
    return last >= days.start && (start ?: days.start) <= days.endInclusive
}

private val NOT_WORDS = Regex("[^\\p{L}\\p{N}]+")
private val COUNTERS = Regex("\\d{4}|\\d+(st|nd|rd|th)")
private val filler = setOf("the", "a", "annual", "vancouver", "festival", "at", "in", "of")

/** "The 12th Annual PuSh Festival 2027" and "PuSh Festival" are the same event. */
fun eventKey(name: String): String {
    val words = name.lowercase().split(NOT_WORDS).filter { it.isNotEmpty() && !it.matches(COUNTERS) }
    return words.filter { it !in filler }.ifEmpty { words }.joinToString(" ")
}

private fun overlap(a: CityEvent, b: CityEvent): Boolean {
    if (!a.isDated || !b.isDated) return true
    val startsBeforeEnd = { x: CityEvent, y: CityEvent -> x.start?.let { s -> y.lastDay?.let { s <= it } } ?: true }
    return startsBeforeEnd(a, b) && startsBeforeEnd(b, a)
}

/** Our own notes come first. A live listing of the same event only fills the gaps, such as a date announced since. */
fun mergeEvents(bundled: List<CityEvent>, live: List<CityEvent>): List<CityEvent> {
    val byKey = live.sortedWith(compareBy(nullsLast()) { it.start }).groupBy { eventKey(it.name) }
    val used = mutableSetOf<CityEvent>()
    val known = bundled.map { ours ->
        val same = byKey[eventKey(ours.name)].orEmpty().filter { it !in used && overlap(it, ours) }
        val first = same.firstOrNull() ?: return@map ours
        if (ours.isDated) {
            used += same
            val timed = ours.startTime == null && ours.whenText == null
            if (ours.start == first.start && ours.lastDay == first.lastDay) ours.copy(
                startTime = if (timed) first.startTime else ours.startTime, price = ours.price ?: first.price, point = ours.point ?: first.point,
                endTime = ours.endTime ?: first.endTime.takeIf { timed || ours.startTime == first.startTime },
            )
            else ours
        } else if (first.isDated && ours.months.size < 12) {
            // Further dates of the same event stay in the list as their own lines.
            used += first
            ours.copy(start = first.start, end = first.end, startTime = first.startTime, endTime = first.endTime, whenText = null,
                venue = first.venue ?: ours.venue, point = first.point ?: ours.point, price = ours.price ?: first.price)
        } else ours
    }
    // The same programme in two libraries at the same time is two events.
    return (known + byKey.values.flatten().filter { it !in used }).distinctBy { it.id }.distinctBy { listOf(eventKey(it.name), it.start, it.startTime, it.venue) }
}

sealed interface EventSection {
    /** Started before today and still running. */
    data object OnNow : EventSection
    data object ThisWeek : EventSection
    data object LaterThisMonth : EventSection
    /** No confirmed dates, but it usually runs this month. */
    data object AroundNow : EventSection
    data class InMonth(val month: YearMonth) : EventSection
    data object DatesToCome : EventSection
}

/** Upcoming events in reading order. Undated ones sit under the next month they usually run in. */
fun sectionEvents(events: List<CityEvent>, today: LocalDate): List<Pair<EventSection, List<CityEvent>>> {
    val sunday = today.plus(7 - today.dayOfWeek.isoDayNumber, DateTimeUnit.DAY)
    val now = YearMonth(today.year, today.month)
    fun section(event: CityEvent): EventSection {
        val start = event.start
        if (event.isDated) return when {
            start == null || start < today -> EventSection.OnNow
            start <= sunday -> EventSection.ThisWeek
            start.year == today.year && start.month == today.month -> EventSection.LaterThisMonth
            else -> EventSection.InMonth(YearMonth(start.year, start.month))
        }
        val wait = event.months.filter { it in 1..12 }.minOfOrNull { (it - today.month.number + 12) % 12 }
        return when (wait) {
            null -> EventSection.DatesToCome
            0 -> EventSection.AroundNow
            else -> EventSection.InMonth(now.plus(wait, DateTimeUnit.MONTH))
        }
    }
    fun rank(section: EventSection): Int = when (section) {
        EventSection.ThisWeek -> 0
        EventSection.OnNow -> 1
        EventSection.LaterThisMonth -> 2
        EventSection.AroundNow -> 3
        is EventSection.InMonth -> 4 + (section.month.year - now.year) * 12 + section.month.month.number
        EventSection.DatesToCome -> Int.MAX_VALUE
    }
    return events.filterNot { it.isOver(today) }
        .sortedWith(
            compareBy<CityEvent> { !it.isDated }
                // What is already running is ordered by how soon it ends.
                .thenBy(nullsLast()) { if (it.start == null || it.start!! < today) it.end else it.start }
                .thenBy(nullsLast()) { it.startTime }
                .thenBy { it.name },
        )
        .groupBy(::section).toList().sortedBy { rank(it.first) }
}

/** What the date column of a timetable row says. */
sealed interface EventWhen {
    data class Day(val date: LocalDate, val time: String?) : EventWhen
    data class Span(val start: LocalDate, val end: LocalDate) : EventWhen
    /** Running already, or with no announced start. */
    data class Until(val end: LocalDate) : EventWhen
    /** No confirmed dates: the months it usually runs in, in calendar order. */
    data class Months(val months: List<Int>) : EventWhen
    data object Unknown : EventWhen
}

fun CityEvent.whenLead(today: LocalDate): EventWhen {
    val first = start
    val last = end ?: first
    if (last == null) return months.filter { it in 1..12 }.sorted().takeIf { it.isNotEmpty() }?.let(EventWhen::Months) ?: EventWhen.Unknown
    if (first == null || (first < today && last >= today)) return EventWhen.Until(last)
    return if (first == last) EventWhen.Day(first, startTime) else EventWhen.Span(first, last)
}

/** Parts of Vancouver that events name although they are not official neighbourhoods. */
val DISTRICTS: Map<String, GeoPoint> = mapOf(
    "yaletown" to GeoPoint(49.2750, -123.1210), "coal harbour" to GeoPoint(49.2900, -123.1240), "gastown" to GeoPoint(49.2838, -123.1088),
    "chinatown" to GeoPoint(49.2797, -123.0995), "granville island" to GeoPoint(49.2712, -123.1340), "false creek" to GeoPoint(49.2735, -123.1065),
    "olympic village" to GeoPoint(49.2718, -123.1030), "commercial drive" to GeoPoint(49.2695, -123.0696),
)

/** The middle of whole towns: enough to tell which part of the map something is in, too rough for a distance. */
private val TOWNS = mapOf(
    "vancouver" to GeoPoint(49.2500, -123.1100), "east vancouver" to GeoPoint(49.2600, -123.0600), "south vancouver" to GeoPoint(49.2200, -123.0900),
    "north vancouver" to GeoPoint(49.3200, -123.0700), "west vancouver" to GeoPoint(49.3280, -123.1600), "burnaby" to GeoPoint(49.2488, -122.9805),
    "new westminster" to GeoPoint(49.2057, -122.9110), "richmond" to GeoPoint(49.1666, -123.1336), "delta" to GeoPoint(49.0847, -123.0587),
    "surrey" to GeoPoint(49.1913, -122.8490), "white rock" to GeoPoint(49.0253, -122.8029), "langley" to GeoPoint(49.1042, -122.6604),
    "coquitlam" to GeoPoint(49.2838, -122.7932), "port coquitlam" to GeoPoint(49.2628, -122.7811), "port moody" to GeoPoint(49.2788, -122.8420),
    "maple ridge" to GeoPoint(49.2193, -122.5984), "squamish" to GeoPoint(49.7016, -123.1558), "whistler" to GeoPoint(50.1163, -122.9574),
    "bowen island" to GeoPoint(49.3806, -123.3340), "victoria" to GeoPoint(48.4284, -123.3656), "abbotsford" to GeoPoint(49.0504, -122.3045),
)

/** Somewhere in the town that [area] names, or null. */
fun townPoint(area: String?): GeoPoint? = area?.let { TOWNS[it.trim().lowercase()] }

/**
 * The centre of the neighbourhood an event is in, when its area names exactly one. Names shared by several cities,
 * such as "Downtown", mean the City of Vancouver, where most events are.
 */
fun areaPoint(area: String?, neighbourhoods: List<Neighbourhood>): GeoPoint? {
    if (area.isNullOrBlank()) return null
    val same = neighbourhoods.filter { it.name.equals(area.trim(), ignoreCase = true) }
    return (same.singleOrNull() ?: same.filter { it.city == "Vancouver" }.singleOrNull())?.point ?: DISTRICTS[area.trim().lowercase()]
}

/** Whole kilometres from [from], at least 1: an area centre is no more precise than that. */
fun kmTo(from: GeoPoint, to: GeoPoint): Int = Geo.km(from, to).roundToInt().coerceAtLeast(1)
