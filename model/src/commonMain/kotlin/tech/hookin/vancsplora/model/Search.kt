package tech.hookin.vancsplora.model

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.number
import kotlinx.datetime.plus
import kotlinx.serialization.Serializable

/** Rough parts of the map someone would name when asked where they want to go. */
@Serializable
enum class SearchArea {
    Vancouver, NorthShore, Metro, SeaToSky, Coast, Island, Valley;

    companion object {
        fun of(p: GeoPoint): SearchArea = when {
            p.lat < 48.7 || p.lon < -124.3 -> Island
            p.lon < -123.3 -> Coast
            p.lon > -122.4 -> Valley
            p.lat > 49.47 -> SeaToSky
            // Burrard Inlet: Stanley Park's tip reaches 49.314, the North Shore begins just above.
            p.lat > (if (p.lon < -123.1) 49.316 else 49.302) && p.lon < -122.93 -> NorthShore
            // The Fraser's north arm bends up towards the sea; the airport south of it is Richmond.
            p.lat > (if (p.lon < -123.13) 49.219 else 49.199) && p.lon < -123.023 -> Vancouver
            else -> Metro
        }
    }
}

/**
 * What someone is looking for. Everything is optional, and everything given must fit: one of the [areas], one of the
 * [activities], the dates, the words and the price. Kept on the device, and later on the server for saved wishes.
 */
@Serializable
data class SearchQuery(
    val words: String = "",
    /** Whole dollars per person, the way there and back included. */
    val minPrice: Int? = null,
    val maxPrice: Int? = null,
    val areas: Set<SearchArea> = emptySet(),
    val from: LocalDate? = null,
    val to: LocalDate? = null,
    val activities: Set<Activity> = emptySet(),
) {
    val isEmpty: Boolean get() = this == SearchQuery()

    /** All of its days have passed. */
    fun isOver(today: LocalDate): Boolean = to != null && maxOf(from ?: to, to) < today
}

/** Something a search can find, reduced to what is compared and shown. */
data class Hit(
    val kind: Stop.Kind,
    val id: String,
    val name: String,
    val summary: String,
    val area: String?,
    val activities: Set<Activity>,
    /** One way from the reader's home. Null when we do not know where it is. */
    val minutes: Int?,
    /** There and back per person, already part of [total]. Null when we cannot say, and then [total] is without it. */
    val travel: IntRange?,
    /** Per person with travel. Null when the price of the thing itself is unknown. */
    val total: IntRange?,
    val event: CityEvent? = null,
    /** Further dates of the same event. */
    val moreDates: Int = 0,
) {
    /** Stays the same when an event moves on to its next date, unlike [id]. */
    val key: String get() = if (event == null) "$kind $id" else "$kind ${eventKey(name)} ${event.venue.orEmpty()}"

    /** How far the cheapest way of doing it lies above [budget]; 0 when only the dearest does. */
    fun over(budget: Int): Int = ((total?.first ?: 0) - budget).coerceAtLeast(0)
}

data class SearchResults(
    /** Closest to the budget first, or the nearest first when no budget is given. */
    val fits: List<Hit>,
    /** Matches in every other way, but nobody says what it costs. */
    val unpriced: List<Hit>,
    /** Matches in every way except the price, closest first. */
    val closest: List<Hit>,
)

/** Searches trips, ideas and events together, seen from [origin]. */
class Search(
    private val ideas: List<Idea>,
    private val trips: List<Trip>,
    private val events: List<CityEvent>,
    private val origin: GeoPoint = Geo.DOWNTOWN,
    private val hoods: List<Neighbourhood> = emptyList(),
) {
    fun find(query: SearchQuery, today: LocalDate): SearchResults {
        if (query.isOver(today)) return SearchResults(emptyList(), emptyList(), emptyList())
        val days = days(query, today)
        val words = query.words.lowercase().split(' ', ',').filter { it.length > 1 }
        val coming = events.filter { !it.isOver(today) && it.isWithin(days) && (!it.isForChildren || words.isNotEmpty()) }.sortedWith(compareBy(nullsLast()) { it.start })

        val found = (trips.filter { it.goes(days) }.map(::found) + ideas.filter { it.goes(days) }.map(::found) + coming.map(::found)).filter { one ->
            (query.areas.isEmpty() || one.point != null && SearchArea.of(one.point) in query.areas) &&
                (query.activities.isEmpty() || one.hit.activities.any { it in query.activities }) &&
                words.all(one::says)
        }.map { it.hit }

        // Someone who types the higher price first means the same range.
        val prices = listOfNotNull(query.minPrice, query.maxPrice)
        val min = if (prices.size == 2) prices.min() else query.minPrice
        val max = if (prices.size == 2) prices.max() else query.maxPrice
        val (priced, unpriced) = found.partition { it.total != null }
        val (fits, others) = priced.partition { (max == null || it.total!!.last <= max) && (min == null || it.total!!.last >= min) }
        val near = compareBy<Hit> { it.minutes ?: Int.MAX_VALUE }.thenBy { it.name }
        // An event on several dates shows up once, with the best that can be said about it.
        val fit = fits.oncePerSeries()
        val open = unpriced.oncePerSeries(fit)
        return SearchResults(
            fits = fit.sortedWith(if (max == null) near else compareByDescending<Hit> { it.total!!.last }.then(near)),
            unpriced = open.sortedWith(near),
            closest = if (max == null) emptyList() else
                others.filter { it.total!!.last > max }.sortedWith(compareBy<Hit> { it.over(max) }.thenBy { it.total!!.last }.then(near)).oncePerSeries(fit + open).take(CLOSEST),
        )
    }

    /** The first of each, without those already in [shown]. */
    private fun List<Hit>.oncePerSeries(shown: List<Hit> = emptyList()): List<Hit> {
        val known = shown.map { it.key }.toSet()
        return groupBy { it.key }.filterKeys { it !in known }.values.map { same -> same.first().copy(moreDates = same.size - 1) }
    }

    // ---- When ----

    private fun days(query: SearchQuery, today: LocalDate): ClosedRange<LocalDate>? {
        if (query.from == null && query.to == null) return null
        val from = query.from ?: today
        val to = query.to ?: from.plus(OPEN_END, DateTimeUnit.DAY)
        // Someone who picks the later day first means the same span, and nothing can be done about the past.
        return maxOf(minOf(from, to), today)..maxOf(from, to, today)
    }

    private fun Trip.goes(days: ClosedRange<LocalDate>?): Boolean =
        days == null || (days.start.daysUntil(days.endInclusive) >= nights && days.any { seasonOf(it) in seasons })

    private fun Idea.goes(days: ClosedRange<LocalDate>?): Boolean {
        if (days == null) return true
        val open = hours?.let { OpeningHours.parse(it) ?: return false }
        // As in the day planner: posted hours do not count on holidays they say nothing about.
        return days.any { (months.isEmpty() || it.month.number in months) && it !in closed && (open == null || open.holdOn(it) && open.ranges(it).isNotEmpty()) }
    }

    private inline fun ClosedRange<LocalDate>.any(test: (LocalDate) -> Boolean): Boolean {
        var day = start
        while (day <= endInclusive) {
            if (test(day)) return true
            day = day.plus(1, DateTimeUnit.DAY)
        }
        return false
    }

    // ---- What it costs with the way there ----

    /** A match with what is searched but not shown. [point] may be no more than the middle of a town. */
    private class Found(val hit: Hit, val point: GeoPoint?, area: String? = null) {
        private val text = listOfNotNull(hit.name, hit.summary, hit.area, area, hit.activities.joinToString(" ")).joinToString(" ").lowercase()
        private val words by lazy { text.split(NOT_LETTERS).toSet() }

        /** "Surfing" finds surf and surfers' beaches, "markets" finds a market. */
        fun says(word: String): Boolean = word in text || listOf("ing", "s").any { word.length > it.length + 2 && word.endsWith(it) && word.removeSuffix(it) in words }
    }

    private fun found(trip: Trip): Found {
        val share = if (trip.price?.forTwo == true) 2 else 1
        fun each(sum: Int) = (sum + share - 1) / share
        val downtown = fare(origin, Geo.DOWNTOWN) ?: 0..0
        val ticket = trip.price?.lines.orEmpty().filter { it.label.startsWith(TRANSLINK) }
        val way = when {
            // The content's fare counts from downtown. From further out the ticket covers more zones, never fewer.
            ticket.isNotEmpty() -> maxOf(each(ticket.sumOf { it.low }), downtown.first)..maxOf(each(ticket.sumOf { it.high }), downtown.last)
            // A shared car starts at the door.
            trip.legs.firstOrNull { it.mode != TravelMode.Walk }?.mode == TravelMode.Car -> 0..0
            // Coaches and shuttles start downtown and take no TransLink ticket.
            else -> downtown
        }
        val total = trip.price?.let { price ->
            val rest = price.lines - ticket.toSet()
            each(rest.sumOf { it.low }) + way.first..each(rest.sumOf { it.high }) + way.last
        }
        return Found(
            Hit(Stop.Kind.Trip, trip.id, trip.name, trip.summary, trip.region, trip.tags.mapNotNull { it.activity }.toSet(), trip.minutesFrom(origin), way, total),
            trip.point,
        )
    }

    private fun found(idea: Idea): Found {
        val way = fare(origin, idea.point)
        return Found(
            Hit(
                Stop.Kind.Idea, idea.id, idea.name, idea.summary, idea.area, idea.activities,
                minutesBetween(origin, idea.point), way, idea.low + (way?.first ?: 0)..idea.high + (way?.last ?: 0),
            ),
            idea.point,
        )
    }

    private fun found(event: CityEvent): Found {
        val point = event.point ?: areaPoint(event.area, hoods)
        val town = if (point == null) townPoint(event.area) else null
        // Somewhere in the same town may be next door or need a ticket.
        val way = point?.let { fare(origin, it) } ?: town?.let { fare(origin, it, walkable = 0.0) }?.let { if (it == ONE_ZONE) 0..it.last else it }
        val price = priceIn(event.price) ?: if (event.price == null && Topic.Free in event.topics) 0..0 else null
        return Found(
            Hit(
                Stop.Kind.Event, event.id, event.name, event.summary, event.venue ?: event.area, event.topics.flatMap { it.activities }.toSet(),
                point?.let { minutesBetween(origin, it) }, way, price?.let { it.first + (way?.first ?: 0)..it.last + (way?.last ?: 0) }, event,
            ),
            point ?: town, event.area,
        )
    }

    companion object {
        /** How far to look when only the first day is given. */
        private const val OPEN_END = 90
        private const val CLOSEST = 5
        /** How the price lines of trips.json that are TransLink tickets begin. */
        private const val TRANSLINK = "TransLink"
        private val ONE_ZONE = 6..7
        private val NOT_LETTERS = Regex("[^\\p{L}\\p{N}]+")
        private val METRO = setOf(SearchArea.Vancouver, SearchArea.NorthShore, SearchArea.Metro)

        /** TransLink's fare zones, by rough outline. */
        private fun zone(p: GeoPoint): Int = when (SearchArea.of(p)) {
            SearchArea.Vancouver -> 1
            SearchArea.NorthShore -> 2
            // Burnaby, Richmond and New Westminster are zone 2, everything further out zone 3.
            else -> if (p.lat in 49.12..49.3 && p.lon < -122.893) 2 else 3
        }

        /**
         * There and back with TransLink, from Compass card in the evening to cash on a weekday: the same figures as in
         * trips.json, compared with TransLink's fare page on December 23, 2026. Nothing for what is close enough to walk, and null
         * outside Metro Vancouver, where TransLink does not go.
         */
        fun fare(from: GeoPoint, to: GeoPoint, walkable: Double = WALKABLE_KM): IntRange? {
            if (Geo.km(from, to) <= walkable) return 0..0
            if (SearchArea.of(from) !in METRO || SearchArea.of(to) !in METRO) return null
            return when (kotlin.math.abs(zone(from) - zone(to))) {
                0 -> ONE_ZONE
                1 -> 6..10
                else -> 6..13
            }
        }
    }
}

/** How many matches a wish remembers, unless more fit at once. */
private const val MOST = 1000

/**
 * A search someone keeps. [seen] are the matches already shown for it, so only new ones are pointed out. It is null
 * until the search has run once with everything we know, because what was there from the start is not news.
 */
@Serializable
data class Wish(val id: String, val query: SearchQuery, val seen: Set<String>? = null) {
    /** Things without a price count too: they may well fit. When their price arrives and fits, they are news again. */
    fun news(results: SearchResults): List<Hit> {
        val known = seen ?: return emptyList()
        return results.fits.filter { it.key !in known } + results.unpriced.filter { it.key !in known && unpriced(it) !in known }
    }

    /** What is missing today, perhaps because a site did not answer, stays known and does not count as new tomorrow. */
    fun looked(results: SearchResults): Wish {
        val now = results.fits.map { it.key } + results.unpriced.map(::unpriced)
        // What is on the list now is never forgotten, or it would come back as new.
        val before = (seen.orEmpty() - now.toSet()).toList()
        return copy(seen = before.takeLast((MOST - now.size).coerceAtLeast(0)).toSet() + now)
    }

    private fun unpriced(hit: Hit) = "? ${hit.key}"
}
