package tech.hookin.vancsplora.model

import kotlinx.datetime.LocalDate
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.serialization.Serializable

@Serializable
data class Link(val label: String, val url: String)

// ---- Trips ----

@Serializable enum class TripTag { Surf, CarFree, DayTrip, Snow, Hiking, Beach, Culture, Wildlife }
@Serializable enum class Season { Spring, Summer, Autumn, Winter }
/** Rough cost per person, transport and a bed included. */
@Serializable enum class Budget { Low, Medium, High }

@Serializable
data class Trip(
    val id: String,
    val name: String,
    /** One or two sentences for the card. */
    val summary: String,
    val region: String,
    /** One way from downtown Vancouver, ferry sailing and a usual wait included. */
    val travelMinutes: Int,
    /** One line for the card, such as "Bus to Horseshoe Bay, then a 20 minute ferry". */
    val travelSummary: String,
    /** The journey in order, with operators named. */
    val travelSteps: List<String>,
    /** Nights to plan for. 0 is a day trip. */
    val nights: Int,
    val tags: Set<TripTag>,
    val seasons: Set<Season>,
    val budget: Budget,
    val highlights: List<String>,
    val tips: List<String> = emptyList(),
    val surf: SurfInfo? = null,
    val links: List<Link>,
    /** The day the facts were last compared with [links]. */
    val checked: LocalDate,
    /** The destination, for the map. */
    val point: GeoPoint? = null,
    /** The journey from [Geo.DOWNTOWN], leg by leg, for the route map and its animation. */
    val legs: List<Leg> = emptyList(),
    val price: PriceEstimate? = null,
)

// ---- Maps and prices ----

/** WGS 84, the same as OpenStreetMap. */
@Serializable data class GeoPoint(val lat: Double, val lon: Double)

@Serializable enum class TravelMode { Walk, Bus, Train, SeaBus, Ferry, Car, Shuttle }

@Serializable
data class Leg(
    val mode: TravelMode,
    /** Short, such as "Bus 257 to Horseshoe Bay" or "BC Ferries to Snug Cove". */
    val label: String,
    /** Usual time for this leg, a wait for a ferry included. */
    val minutes: Int,
    /** From start to end along the real road, rail or sailing line: 2 to about 30 points, enough to look right on a regional map. */
    val path: List<GeoPoint>,
)

/** Whole Canadian dollars, taxes included where the source shows them. */
@Serializable data class PriceLine(val label: String, val low: Int, val high: Int)

@Serializable
data class PriceEstimate(
    val lines: List<PriceLine>,
    /** True when the trip is clearly made for two, such as a cabin: then every line is for two people. Otherwise per person. */
    val forTwo: Boolean = false,
    /** Which lines are rough guides and where the fares come from. */
    val note: String? = null,
    val checked: LocalDate,
) {
    val low: Int get() = lines.sumOf { it.low }
    val high: Int get() = lines.sumOf { it.high }
}

/** Land and lakes for the drawn maps: rings of [lon, lat] pairs, land filled even-odd. From files/maps/region.json. */
@Serializable
class RegionOutline(val land: List<List<List<Double>>>, val lakes: List<Lake> = emptyList()) {
    @Serializable class Lake(val name: String? = null, val rings: List<List<List<Double>>>)
}

/** A part of Metro Vancouver someone can pick instead of giving an address. */
@Serializable data class Neighbourhood(val id: String, val name: String, val city: String, val point: GeoPoint)

object Geo {
    /** Waterfront Station: where trip legs start and distances fall back to when no home is set. */
    val DOWNTOWN = GeoPoint(49.2856, -123.1115)

    /** Straight-line distance in kilometres. */
    fun km(a: GeoPoint, b: GeoPoint): Double {
        val r = 6371.0
        val dLat = (b.lat - a.lat).rad
        val dLon = (b.lon - a.lon).rad
        val h = sin(dLat / 2).pow(2) + cos(a.lat.rad) * cos(b.lat.rad) * sin(dLon / 2).pow(2)
        return 2 * r * asin(sqrt(h))
    }

    /** Minutes on foot, allowing for streets not being straight: 1.3 times the line at 4.8 km/h. */
    fun walkMinutes(km: Double): Int = (km * 1.3 / 4.8 * 60).roundToInt().coerceAtLeast(1)

    private val Double.rad get() = this * PI / 180
}

/**
 * Where distances are measured from. Kept on the device only.
 * [Exact] came from an address or a tap on the map; [Area] is a neighbourhood's centre.
 */
@Serializable
data class Home(val kind: Kind, val label: String, val point: GeoPoint) {
    @Serializable enum class Kind { Exact, Area }
}

@Serializable
data class SurfInfo(
    /** Matches [SurfReport.spotId]. */
    val spotId: String,
    val level: String,
    val bestMonths: String,
    val gear: String,
    val lessons: String,
    val safety: String,
)

// ---- Events ----

@Serializable enum class Topic { Music, Food, Outdoors, Arts, Family, Sports, Free, Seasonal }

@Serializable
data class CityEvent(
    val id: String,
    val name: String,
    val summary: String,
    val topics: Set<Topic>,
    /** Null until the organiser confirms dates. Then [whenText] says when it usually runs. */
    val start: LocalDate? = null,
    val end: LocalDate? = null,
    /** "19:30", Vancouver time. */
    val startTime: String? = null,
    val whenText: String? = null,
    /** Months (1 to 12) it usually runs in, for events without confirmed dates. */
    val months: Set<Int> = emptySet(),
    val venue: String? = null,
    val area: String? = null,
    val price: String? = null,
    val url: String,
    val source: String,
    val checked: LocalDate? = null,
    /** Written like [startTime]. Earlier than it when the event runs past midnight. */
    val endTime: String? = null,
    val point: GeoPoint? = null,
)

// ---- Places ----

@Serializable enum class PlaceKind { Pool, Rink, Shop, Food, Library, Community }

@Serializable
data class Place(
    val id: String,
    val name: String,
    val kind: PlaceKind,
    /** Plain words, such as "Bicycle shop". */
    val category: String? = null,
    val address: String? = null,
    val area: String? = null,
    val city: String,
    val lat: Double? = null,
    val lon: Double? = null,
    /** OpenStreetMap opening_hours syntax, such as "Mo-Fr 09:00-18:00; Sa 10:00-17:00; PH off". */
    val openingHours: String? = null,
    val note: String? = null,
    val phone: String? = null,
    val url: String? = null,
    /** The timetable page, where it differs from [url]. */
    val scheduleUrl: String? = null,
    val source: String,
    val checked: LocalDate? = null,
)

// ---- Streaming ----

@Serializable
data class StreamingService(
    val id: String,
    val name: String,
    val bestFor: String,
    /** Shows, brands or catalogues a newcomer may search for, such as "HBO". */
    val carries: List<String>,
    val cost: String,
    val howToGet: String,
    val url: String,
    val checked: LocalDate,
)

/** One page of a search for movies and series. [total] counts those on all [pages]. */
@Serializable data class TitlePage(val total: Int, val page: Int, val pages: Int, val items: List<Title>)

@Serializable enum class TitleKind { Movie, Series }

@Serializable
data class Title(
    val id: String,
    val kind: TitleKind,
    val name: String,
    val year: Int? = null,
    /** A page that shows where to watch it, or what it is when nobody in Canada has it. */
    val link: String,
    /** Null when it could not be checked, which is not the same as [Offers.none]. */
    val offers: Offers? = null,
    /** Names of [Genre], the most fitting first. */
    val genres: List<String> = emptyList(),
    /** The file name of its poster, for [Api.POSTER]. */
    val poster: String? = null,
)

/** What the open case of a movie or series shows. */
@Serializable
data class TitleStory(
    /** A few sentences in English. */
    val about: String? = null,
    /** Videos at YouTube, the best one first. The others are for when that one may not be shown in an app. */
    val trailers: List<String> = emptyList(),
)

/** Where a title can be watched in Canada. */
@Serializable
data class Offers(
    /** Part of a subscription. */
    val stream: List<Offer> = emptyList(),
    val free: List<Offer> = emptyList(),
    /** Free, with advertisements. */
    val ads: List<Offer> = emptyList(),
    val rent: List<Offer> = emptyList(),
    val buy: List<Offer> = emptyList(),
) {
    val none: Boolean get() = listOf(stream, free, ads, rent, buy).all { it.isEmpty() }
}

/** A service by [name]. [through] is set when it is only to be had as an extra inside others, such as Amazon. */
@Serializable data class Offer(val name: String, val through: List<String> = emptyList())
