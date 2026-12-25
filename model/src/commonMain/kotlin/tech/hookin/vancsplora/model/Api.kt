package tech.hookin.vancsplora.model

import kotlin.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The whole public API. Everything is GET and read-only.
 *
 * - [EVENTS] `?from=2026-12-20&to=2027-01-20` → List<[CityEvent]>, soonest first
 * - [PLACES] `?q=&kind=Shop&city=Burnaby&offset=0&limit=30` → [PlacePage]
 * - [WEATHER] → [Weather]
 * - [SURF] → List<[SurfReport]>
 * - [GEOCODE] `?q=1234 West 4th Avenue, Vancouver` → List<[GeoMatch]>, best first, Metro Vancouver only.
 *   Only when someone presses Save, never while typing.
 * - [PLACES] also takes `near=49.268,-123.155`: then results are sorted nearest first. The app snaps it to [NEAR_STEP] before sending,
 *   and the server snaps it again, so a home address never leaves the device.
 * - [TITLES] `?q=cinderella&page=1` → [TitlePage]: movies and series, and where they can be watched in Canada
 * - [POSTER]`/abc123.jpg` → the picture on the front of a movie or series, a JPEG. The name is [Title.poster].
 * - [STORY]`/movie-120467` → [TitleStory]: what a movie or series is about, and its trailers. The id is [Title.id].
 * - [CATALOGUE] `?have=3` → [Catalogue], without its lists when the app already has that version or a newer one
 * - [HEALTH] → [Health]
 *
 * Errors use the matching HTTP status and [ApiError].
 */
object Api {
    const val HEALTH = "/v1/health"
    const val EVENTS = "/v1/events"
    const val PLACES = "/v1/places"
    const val WEATHER = "/v1/weather"
    const val SURF = "/v1/surf"
    const val GEOCODE = "/v1/geocode"
    const val TITLES = "/v1/titles"
    const val POSTER = "/v1/poster"
    const val STORY = "/v1/title"
    const val CATALOGUE = "/v1/catalogue"

    /** Degrees. A grid of about 550 m north to south and 360 m east to west: fine for sorting, too coarse to find a house. */
    const val NEAR_STEP = 0.005

    /** Snaps a point to the [NEAR_STEP] grid. */
    fun snap(point: GeoPoint): GeoPoint = GeoPoint(snap(point.lat), snap(point.lon))
    private fun snap(value: Double): Double = kotlin.math.round(value / NEAR_STEP) * NEAR_STEP

    const val MAX_LIMIT = 50
    const val MAX_QUERY = 80
    /** Fewer letters than this are not a search for a movie or series yet. */
    const val MIN_TITLE = 2

    /** What a [Title.poster] looks like. Anything else is never asked for. */
    val POSTER_NAME = Regex("[A-Za-z0-9]{8,64}\\.jpg")
    /** What a [Title.id] looks like. */
    val TITLE_ID = Regex("(movie|series)-[0-9]{1,10}")
    /** What a video at YouTube is called. It goes into a web address, so nothing else is let through. */
    val TRAILER_KEY = Regex("[A-Za-z0-9_-]{11}")

    val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
}

@Serializable data class ApiError(val message: String)
/**
 * Our own ideas and trips. The app ships with a copy and takes the server's when that has a higher [version], so new
 * ones and changed prices arrive without an update of the app.
 */
@Serializable data class Catalogue(val version: Int, val ideas: List<Idea> = emptyList(), val trips: List<Trip> = emptyList())

@Serializable data class GeoMatch(val label: String, val point: GeoPoint)
@Serializable data class PlacePage(val total: Int, val items: List<Place>, val updated: Instant? = null)

@Serializable enum class Sky { Clear, PartlyCloudy, Cloudy, Fog, Drizzle, Rain, Snow, Thunder }

@Serializable
data class Weather(
    val temperature: Double,
    val sky: Sky,
    val high: Double,
    val low: Double,
    /** Percent. */
    val rainChance: Int? = null,
    val updated: Instant,
    val source: String,
    /** Hour by hour from now, up to ten days. */
    val hours: List<HourForecast> = emptyList(),
)

@Serializable
data class SurfReport(
    val spotId: String,
    val waveHeight: Double,
    val wavePeriod: Double? = null,
    val swellFrom: String? = null,
    val windSpeed: Double? = null,
    val windFrom: String? = null,
    val waterTemperature: Double? = null,
    val updated: Instant,
    val source: String,
)

/** One entry per data feed, so a stale feed is easy to spot. */
@Serializable data class Health(val ok: Boolean, val feeds: Map<String, FeedState> = emptyMap())
@Serializable data class FeedState(val items: Int, val updated: Instant? = null, val problem: String? = null)
