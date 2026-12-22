package tech.hookin.vancsplora.screens

import kotlin.math.roundToInt
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import tech.hookin.vancsplora.model.*

// Logic behind Today and the home screen, kept free of Compose so it can be tested. seasonOf lives in TripFilter.

/** Short enough to decide on Friday and still enjoy: about two and a half hours each way at most. */
const val NEAR_TRIP_MINUTES = 150

/**
 * A different trip each week, the same for everyone: among trips that suit the season, those close to town first,
 * so the suggestion is one people can actually do this weekend. Far trips only when nothing near fits.
 */
fun weeklyTrip(trips: List<Trip>, today: LocalDate): Trip? {
    val season = seasonOf(today)
    val inSeason = trips.filter { season in it.seasons && it.legs.isNotEmpty() }.ifEmpty { trips }
    val pool = inSeason.filter { it.travelMinutes <= NEAR_TRIP_MINUTES }.ifEmpty { inSeason }
    if (pool.isEmpty()) return null
    val ordered = pool.sortedWith(compareBy({ it.nights }, { it.travelMinutes }, { it.id }))
    return ordered[today.dayOfYear / 7 % ordered.size]
}

/** "Bus 257 to Horseshoe Bay" gives "Horseshoe Bay". Null when the label names no place. */
fun stopName(legLabel: String): String? {
    val at = legLabel.lastIndexOf(" to ")
    if (at < 0) return null
    val name = legLabel.substring(at + 4).trim().removePrefix("the ").trim()
    return name.takeIf { it.isNotEmpty() }
}

/**
 * Names for the stops that matter on a small map: where each sailing leaves from, and the trip itself at the end.
 * Walks and bus changes are left out so the labels do not pile up.
 */
fun routeStops(trip: Trip): List<Pair<GeoPoint, String>> = buildList {
    trip.legs.forEachIndexed { i, leg ->
        val sailing = leg.mode == TravelMode.Ferry || leg.mode == TravelMode.SeaBus
        if (sailing && i > 0) {
            val at = leg.path.firstOrNull()
            val name = stopName(trip.legs[i - 1].label)
            if (at != null && name != null) add(at to name)
        }
    }
    (trip.point ?: trip.legs.lastOrNull()?.path?.lastOrNull())?.let { add(it to trip.name) }
}.distinctBy { it.second }

/** "25" or "19–20", whole dollars. */
fun priceRange(price: PriceEstimate): String = if (price.low == price.high) "${price.low}" else "${price.low}–${price.high}"

/** "1 h 05" or "45 min": the parts, so the words can stay in the strings file. Null hours means minutes only. */
fun travelParts(minutes: Int): Pair<Int?, String> =
    if (minutes < 60) null to "$minutes" else minutes / 60 to (minutes % 60).toString().padStart(2, '0')

data class NearPlace(val place: Place, val km: Double, val status: PlaceStatus)

/** The [count] nearest places with known hours and a location, nearest first. Open or not: the status says which. */
fun openNear(places: List<Place>, origin: GeoPoint, now: LocalDateTime, count: Int = 3): List<NearPlace> =
    places.mapNotNull { place ->
        val lat = place.lat ?: return@mapNotNull null
        val lon = place.lon ?: return@mapNotNull null
        val status = statusAt(place.openingHours?.let(OpeningHours::parse), now) ?: return@mapNotNull null
        NearPlace(place, Geo.km(origin, GeoPoint(lat, lon)), status)
    }.sortedBy { it.km }.take(count)

/** Closing within the hour: worth a different word and colour. */
fun closingSoon(status: PlaceStatus, now: LocalDateTime): Boolean {
    val at = status.changes ?: return false
    if (!status.open) return false
    val minutes = (at.date.toEpochDays() - now.date.toEpochDays()) * 24 * 60 +
        (at.hour * 60 + at.minute) - (now.hour * 60 + now.minute)
    return minutes in 0L..60L
}

private fun words(text: String) = text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

/** Every typed word has to begin a word of the name or city: "kits" finds Kitsilano, "north van" the North Shore. */
fun Neighbourhood.matches(query: String): Boolean {
    val own = words("$name $city")
    return words(query).all { typed -> own.any { it.startsWith(typed) } }
}

/** Vancouver first, as most readers start there, then the other cities; names in order within each. */
fun sortNeighbourhoods(list: List<Neighbourhood>): List<Neighbourhood> =
    list.sortedWith(compareBy({ it.city != "Vancouver" }, { it.city }, { it.name }))
