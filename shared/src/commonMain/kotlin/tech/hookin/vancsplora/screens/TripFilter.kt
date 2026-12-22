package tech.hookin.vancsplora.screens

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import kotlinx.datetime.LocalDate
import kotlinx.datetime.number
import kotlin.math.roundToInt
import tech.hookin.vancsplora.model.*

enum class Nights { None, One, TwoOrMore }

/** What the reader asked for on the Trips screen. Null means "any". */
data class TripFilter(
    val tags: Set<TripTag> = emptySet(),
    val season: Season? = null,
    val nights: Nights? = null,
    /** One way from the reader's origin. */
    val maxMinutes: Int? = null,
    /** Dollars per person, compared with the high end of the estimate. */
    val maxPrice: Int? = null,
    val savedOnly: Boolean = false,
) {
    val isActive: Boolean get() = this != TripFilter()

    /** Active choices that only show once "More filters" is open. */
    val hiddenCount: Int
        get() = tags.count { it !in QUICK_TAGS } +
            listOf(season != null, nights != null && nights != Nights.None, maxMinutes != null).count { it }

    fun toggle(tag: TripTag) = copy(tags = if (tag in tags) tags - tag else tags + tag)

    fun matches(trip: Trip, saved: Set<String>, origin: GeoPoint = Geo.DOWNTOWN): Boolean =
        trip.tags.containsAll(tags) &&
            (season == null || season in trip.seasons) &&
            (nights == null || nights == nightsOf(trip)) &&
            (maxMinutes == null || trip.minutesFrom(origin) <= maxMinutes) &&
            trip.fitsPrice(maxPrice) &&
            (!savedOnly || trip.id in saved)

    companion object {
        /** Shown without opening "More filters". */
        val QUICK_TAGS = listOf(TripTag.CarFree, TripTag.Surf, TripTag.Snow)

        /** [TripTag.DayTrip] is left out because [Nights.None] already covers it. */
        val MORE_TAGS = listOf(TripTag.Hiking, TripTag.Beach, TripTag.Culture, TripTag.Wildlife)
        val TRAVEL_LIMITS = listOf(120, 180, 300)
        val PRICE_CAPS = listOf(50, 150)

        /** Keeps the choices while the reader visits another tab. */
        val Saver: Saver<TripFilter, Any> = listSaver(
            save = { it.toStrings() },
            restore = { fromStrings(it) },
        )

        fun fromStrings(list: List<String>) = TripFilter(
            tags = list[0].split(',').mapNotNull { name -> TripTag.entries.firstOrNull { it.name == name } }.toSet(),
            season = Season.entries.firstOrNull { it.name == list[1] },
            nights = Nights.entries.firstOrNull { it.name == list[2] },
            maxMinutes = list[3].toIntOrNull(),
            maxPrice = list[4].toIntOrNull(),
            savedOnly = list[5].toBoolean(),
        )
    }

    fun toStrings(): List<String> = listOf(
        tags.joinToString(",") { it.name },
        season?.name.orEmpty(),
        nights?.name.orEmpty(),
        maxMinutes?.toString().orEmpty(),
        maxPrice?.toString().orEmpty(),
        savedOnly.toString(),
    )
}

fun nightsOf(trip: Trip): Nights = when (trip.nights) {
    0 -> Nights.None
    1 -> Nights.One
    else -> Nights.TwoOrMore
}

fun seasonOf(date: LocalDate): Season = when (date.month.number) {
    in 3..5 -> Season.Spring
    in 6..8 -> Season.Summer
    in 9..11 -> Season.Autumn
    else -> Season.Winter
}

/** Matching trips: those that suit [now] first, then the nearest first. Ties keep the order of the content file. */
fun List<Trip>.pick(filter: TripFilter, saved: Set<String>, now: Season, origin: GeoPoint = Geo.DOWNTOWN): List<Trip> =
    filter { filter.matches(it, saved, origin) }.sortedWith(compareByDescending<Trip> { now in it.seasons }.thenBy { it.legMinutes() })

/**
 * Minutes from [origin] to downtown, where every trip's legs start: the straight line at about 25 km/h, a fair pace
 * for buses and SkyTrain with a change, to the nearest 5 minutes. Null when the origin is downtown already.
 */
fun minutesToDowntown(origin: GeoPoint): Int? {
    val km = Geo.km(origin, Geo.DOWNTOWN)
    if (km < 1.0) return null
    return ((km / 25.0 * 60 / 5).roundToInt() * 5).coerceAtLeast(5)
}

/** One way from downtown: the legs added up, or the content's own figure for a trip without legs. */
fun Trip.legMinutes(): Int = legs.sumOf { it.minutes }.takeIf { it > 0 } ?: travelMinutes

/** One way from [origin]: getting downtown, then the legs. */
fun Trip.minutesFrom(origin: GeoPoint): Int = legMinutes() + (minutesToDowntown(origin) ?: 0)

/** 100 minutes as 1 hour and 40, for "1 h 40". */
fun hoursAndMinutes(minutes: Int): Pair<Int, Int> = minutes / 60 to minutes % 60

/** Travel time to the nearest half hour, because ferries and traffic make anything finer false. */
fun halfHours(minutes: Int): Int = (minutes + 15) / 30

/** 5 half hours as "2.5", 4 as "2". */
fun hoursText(halfHours: Int): String = if (halfHours % 2 == 0) "${halfHours / 2}" else "${halfHours / 2}.5"

/** One decimal at most: 1.25 as "1.3", 2.0 as "2". */
fun oneDecimal(value: Double): String {
    val tenths = kotlin.math.round(value * 10).toInt()
    val sign = if (tenths < 0) "-" else ""
    val size = kotlin.math.abs(tenths)
    return if (size % 10 == 0) "$sign${size / 10}" else "$sign${size / 10}.${size % 10}"
}
