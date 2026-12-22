package tech.hookin.vancsplora.screens

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.number
import kotlinx.datetime.plus
import tech.hookin.vancsplora.model.CityEvent
import tech.hookin.vancsplora.model.Geo
import tech.hookin.vancsplora.model.GeoPoint
import tech.hookin.vancsplora.model.Neighbourhood
import kotlin.math.roundToInt

enum class DateFilter { Any, Weekend, Week, Month }

/** Dates in events: an event with only an [CityEvent.end] is running already, and one with neither has no confirmed dates. */
val CityEvent.isDated: Boolean get() = start != null || end != null
private val CityEvent.lastDay: LocalDate? get() = end ?: start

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

private val filler = setOf("the", "a", "annual", "vancouver", "festival", "at", "in", "of")

/** "The 12th Annual PuSh Festival 2027" and "PuSh Festival" are the same event. */
internal fun eventKey(name: String): String {
    val words = name.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() && !it.matches(Regex("\\d{4}|\\d+(st|nd|rd|th)")) }
    return words.filter { it !in filler }.ifEmpty { words }.joinToString(" ")
}

private fun overlap(a: CityEvent, b: CityEvent): Boolean {
    if (!a.isDated || !b.isDated) return true
    val startsBeforeEnd = { x: CityEvent, y: CityEvent -> x.start?.let { s -> y.lastDay?.let { s <= it } } ?: true }
    return startsBeforeEnd(a, b) && startsBeforeEnd(b, a)
}

/** Our own notes come first. A live listing of the same event only fills the gaps, such as a date announced since. */
fun mergeEvents(bundled: List<CityEvent>, live: List<CityEvent>): List<CityEvent> {
    val left = live.sortedWith(compareBy(nullsLast()) { it.start }).toMutableList()
    val known = bundled.map { ours ->
        val same = left.filter { eventKey(it.name) == eventKey(ours.name) && overlap(it, ours) }
        val first = same.firstOrNull() ?: return@map ours
        if (ours.isDated) {
            left.removeAll(same)
            if (ours.start == first.start && ours.lastDay == first.lastDay) ours.copy(startTime = ours.startTime ?: first.startTime.takeIf { ours.whenText == null }, price = ours.price ?: first.price)
            else ours
        } else if (first.isDated && ours.months.size < 12) {
            // Further dates of the same event stay in the list as their own lines.
            left.remove(first)
            ours.copy(start = first.start, end = first.end, startTime = first.startTime, whenText = null, venue = first.venue ?: ours.venue, price = ours.price ?: first.price)
        } else ours
    }
    return (known + left).distinctBy { it.id }.distinctBy { Triple(eventKey(it.name), it.start, it.startTime) }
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

/**
 * The centre of the neighbourhood an event is in, when its area names exactly one. Names shared by several cities,
 * such as "Downtown", mean the City of Vancouver, where most events are.
 */
fun areaPoint(area: String?, neighbourhoods: List<Neighbourhood>): GeoPoint? {
    if (area.isNullOrBlank()) return null
    val same = neighbourhoods.filter { it.name.equals(area.trim(), ignoreCase = true) }
    return (same.singleOrNull() ?: same.filter { it.city == "Vancouver" }.singleOrNull())?.point
}

/** Whole kilometres from [from], at least 1: an area centre is no more precise than that. */
fun kmTo(from: GeoPoint, to: GeoPoint): Int = Geo.km(from, to).roundToInt().coerceAtLeast(1)
