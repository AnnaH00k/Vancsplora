package tech.hookin.vancsplora.model

import kotlin.math.roundToInt
import kotlinx.datetime.LocalDate
import kotlinx.datetime.number

fun seasonOf(date: LocalDate): Season = when (date.month.number) {
    in 3..5 -> Season.Spring
    in 6..8 -> Season.Summer
    in 9..11 -> Season.Autumn
    else -> Season.Winter
}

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

/** Between two stops in town, to the nearest 5 minutes: on foot when it is close, otherwise by bus or SkyTrain with a wait. */
fun minutesBetween(a: GeoPoint, b: GeoPoint): Int {
    val km = Geo.km(a, b)
    val minutes = if (km <= WALKABLE_KM) Geo.walkMinutes(km).toDouble() else 12 + km / 25.0 * 60
    return ((minutes / 5).roundToInt() * 5).coerceAtLeast(5)
}

const val WALKABLE_KM = 1.3

private val DOLLARS = Regex("\\$\\s?(\\d{1,5})(?:\\.(\\d{2}))?")

private val FREE_FOR_ALL = Regex("^\\s*free\\b", RegexOption.IGNORE_CASE)
private val PARTLY_FREE = Regex("\\b(some|mostly)( \\w+)? free\\b", RegexOption.IGNORE_CASE)

/**
 * The lowest and highest figure in a price such as "$15 to $30". "Free entry" is 0 to 0. Null when it does not say:
 * "Ticket needed, children are free" is not free.
 */
fun priceIn(text: String?): IntRange? {
    text ?: return null
    // Rounded up: a ticket for $19.50 does not fit a budget of $19.
    val found = DOLLARS.findAll(text).map { it.groupValues[1].toInt() + if ((it.groupValues[2].toIntOrNull() ?: 0) > 0) 1 else 0 }.toList()
    val free = FREE_FOR_ALL.containsMatchIn(text)
    if (found.isEmpty()) return if (free) 0..0 else null
    return (if (free || PARTLY_FREE.containsMatchIn(text)) 0 else found.min())..found.max()
}
