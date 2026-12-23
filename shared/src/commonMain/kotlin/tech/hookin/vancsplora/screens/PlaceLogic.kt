package tech.hookin.vancsplora.screens

import tech.hookin.vancsplora.appleMaps
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.number
import kotlinx.datetime.plus
import tech.hookin.vancsplora.model.Geo
import tech.hookin.vancsplora.model.GeoPoint
import tech.hookin.vancsplora.model.OpeningHours
import tech.hookin.vancsplora.model.Place
import tech.hookin.vancsplora.model.PlaceKind

/** Sent to our server as they are, so they are names and not translated text. */
val metroCities = listOf(
    "Vancouver", "Burnaby", "Richmond", "North Vancouver", "West Vancouver", "New Westminster", "Surrey", "Coquitlam",
    "Port Coquitlam", "Port Moody", "Delta", "Langley", "White Rock", "Maple Ridge", "Pitt Meadows",
)

private fun words(text: String) = text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

/** Every word typed has to begin a word of the place, in any order: "pool kits" finds Kitsilano Pool. */
fun Place.matches(query: String): Boolean {
    val own = words(listOfNotNull(name, kind.name, category, area, city, address).joinToString(" "))
    return words(query).all { typed -> own.any { it.startsWith(typed) } }
}

/** Our own notes come first. The same place from the live search is left out. */
fun mergePlaces(bundled: List<Place>, live: List<Place>): List<Place> {
    fun key(place: Place) = words(place.name).joinToString(" ") to place.city.lowercase()
    val known = bundled.map(::key).toSet()
    return (bundled + live.filter { key(it) !in known }).distinctBy { it.id }
}

/** [mayDiffer] is true around holidays, when posted weekly hours are often wrong. */
data class PlaceStatus(val open: Boolean, val changes: LocalDateTime?, val mayDiffer: Boolean)

/** Null when the hours are missing or not fully understood. */
fun statusAt(hours: OpeningHours?, now: LocalDateTime): PlaceStatus? {
    if (hours == null) return null
    val open = hours.isOpen(now)
    val changes = if (open) hours.closesAt(now) else hours.opensAt(now)
    val days = listOfNotNull(now.date, changes?.date)
    // Christmas week is full of short days that are not public holidays.
    val always = open && changes == null
    return PlaceStatus(open, changes, mayDiffer = days.any(hours::mayDiffer) || (!always && days.any(::inChristmasWeek)))
}

private fun inChristmasWeek(date: LocalDate) = (date.month.number == 12 && date.day >= 24) || (date.month.number == 1 && date.day <= 2)

/** With nothing typed, the server is only asked about kinds the app does not already cover well. */
fun wantsLive(query: String, kind: PlaceKind?): Boolean =
    query.length >= 2 || (kind != null && kind != PlaceKind.Pool && kind != PlaceKind.Rink)

/** Map data holds "www.shop.ca", empty text and worse. Only web addresses become links. */
fun webAddress(raw: String?): String? {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty() || text.any { it.isWhitespace() }) return null
    return when {
        text.startsWith("https://", ignoreCase = true) || text.startsWith("http://", ignoreCase = true) -> text
        ':' in text || '.' !in text -> null
        else -> "https://$text"
    }
}

/** "604-555-0100;604-555-0199 ext 2" gives the first number, ready to show and to dial. */
fun phoneNumber(raw: String?): Pair<String, String>? {
    val shown = raw?.split(';', ',')?.first()?.trim().orEmpty()
    val number = shown.lowercase().substringBefore("ext").substringBefore('x')
    val digits = number.filter { it in '0'..'9' }
    if (digits.length !in 7..15) return null
    val dial = if (number.trimStart().startsWith("+")) "+$digits" else if (digits.length == 10) "+1$digits" else digits
    return shown to "tel:$dial"
}

/** Where the place is, or null when the data has no coordinates. */
val Place.point: GeoPoint? get() {
    val lat = lat ?: return null
    val lon = lon ?: return null
    return GeoPoint(lat, lon)
}

/** Nearest to [origin] first, with the distance in km. Places without coordinates keep their order at the end. */
fun nearestFirst(places: List<Place>, origin: GeoPoint): List<Pair<Place, Double?>> =
    places.map { it to it.point?.let { p -> Geo.km(origin, p) } }.sortedWith(compareBy(nullsLast()) { it.second })

/** The figure for a distance in km: "0.8" up close, "12" further out. Never "0.0", so nothing looks like it is here. */
fun kmFigure(km: Double): String {
    val tenths = kotlin.math.round(km * 10).toLong().coerceAtLeast(1)
    return if (tenths >= 100) "${kotlin.math.round(km).toLong()}" else "${tenths / 10}.${tenths % 10}"
}

/** Minutes on foot, or null past [WALK_LIMIT] minutes, where a walking time stops being useful. */
fun walkMinutesUpTo(km: Double): Int? = Geo.walkMinutes(km).takeIf { it <= WALK_LIMIT }

const val WALK_LIMIT = 45

/** The short status at the end of a row. [soon] is true when it closes within the hour. */
sealed interface Trail {
    data object Open : Trail
    data class Until(val time: LocalTime, val soon: Boolean) : Trail
    data class Opens(val time: LocalTime) : Trail
    data object Closed : Trail
}

/** Null when the hours are unknown. "Until" only for closing tonight (or in the small hours), "Opens" only for later today. */
fun trailOf(status: PlaceStatus?, now: LocalDateTime): Trail? {
    status ?: return null
    val at = status.changes ?: return if (status.open) Trail.Open else Trail.Closed
    val tomorrow = now.date.plus(1, DateTimeUnit.DAY)
    return when {
        status.open && (at.date == now.date || (at.date == tomorrow && at.hour < 6)) -> {
            val minutes = (at.time.toSecondOfDay() - now.time.toSecondOfDay()) / 60 + if (at.date == tomorrow) 24 * 60 else 0
            Trail.Until(at.time, soon = minutes <= 60)
        }
        status.open -> Trail.Open
        at.date == now.date -> Trail.Opens(at.time)
        else -> Trail.Closed
    }
}

/** The way to [to] in the phone's own map app, or in Google Maps in a browser. */
fun directionsTo(to: GeoPoint, apple: Boolean = appleMaps): String =
    if (apple) "https://maps.apple.com/?daddr=${to.lat},${to.lon}" else "https://www.google.com/maps/dir/?api=1&destination=${to.lat},${to.lon}"
