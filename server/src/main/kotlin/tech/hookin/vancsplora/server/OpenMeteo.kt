package tech.hookin.vancsplora.server

import java.io.InputStream
import kotlin.math.roundToInt
import kotlin.time.Instant
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.decodeFromStream
import tech.hookin.vancsplora.model.Api
import tech.hookin.vancsplora.model.HourForecast
import tech.hookin.vancsplora.model.Sky
import tech.hookin.vancsplora.model.SurfReport
import tech.hookin.vancsplora.model.Weather

/**
 * Weather and waves from Open-Meteo. Free for apps without adverts or subscriptions, data under CC BY 4.0:
 * https://open-meteo.com/en/terms. Their licence asks for a link beside the data, so screens must show `source`.
 */
class OpenMeteo(private val out: Outbound) {
    suspend fun weather(): Weather = out.fetch(
        Outbound.OPEN_METEO, "/v1/forecast",
        mapOf(
            "latitude" to "49.26", "longitude" to "-123.12",
            "current" to "temperature_2m,weather_code",
            "hourly" to "temperature_2m,weather_code,precipitation_probability,precipitation",
            "daily" to "temperature_2m_max,temperature_2m_min,precipitation_probability_max",
            "forecast_days" to "10", "timeformat" to "unixtime",
            // UTC-7 all year, see [VANCOUVER]. The sign is the other way round in these names.
            "timezone" to "Etc/GMT+7",
        ),
        maxBytes = 100_000, read = ::readWeather,
    )

    suspend fun surf(): List<SurfReport> {
        val points = mapOf(
            "latitude" to SPOTS.joinToString(",") { "${it.lat}" },
            "longitude" to SPOTS.joinToString(",") { "${it.lon}" },
            "timeformat" to "unixtime", "cell_selection" to "sea",
        )
        val waves = out.fetch(
            Outbound.OPEN_METEO_MARINE, "/v1/marine",
            points + ("current" to "wave_height,wave_period,swell_wave_direction,sea_surface_temperature"),
            maxBytes = 100_000, read = ::readSeaPoints,
        )
        val wind = out.fetch(
            Outbound.OPEN_METEO, "/v1/forecast",
            points + mapOf("current" to "wind_speed_10m,wind_direction_10m", "wind_speed_unit" to "kmh"),
            maxBytes = 100_000, read = ::readSeaPoints,
        )
        return surfReports(waves, wind)
    }
}

/** A point on the water just off a beach. The ids match `Trip.surf.spotId` in the app. */
internal class Spot(val id: String, val lat: Double, val lon: Double)

internal val SPOTS = listOf(
    Spot("tofino", 49.10, -125.89),
    Spot("ucluelet", 48.93, -125.56),
    Spot("jordan-river", 48.41, -124.06),
    Spot("sombrio", 48.49, -124.30),
)

private const val WEATHER_SOURCE = "Weather data by Open-Meteo.com (CC BY 4.0)"
private const val SURF_SOURCE =
    "Marine forecast by Open-Meteo.com (CC BY 4.0), from Météo-France, Copernicus Marine, ECMWF, DWD and NOAA models"

@Serializable
internal data class Forecast(val current: Current, val daily: Daily, val hourly: Hourly = Hourly()) {
    @Serializable
    data class Current(
        val time: Long,
        @SerialName("temperature_2m") val temperature: Double,
        @SerialName("weather_code") val code: Int,
    )

    @Serializable
    data class Daily(
        @SerialName("temperature_2m_max") val high: List<Double>,
        @SerialName("temperature_2m_min") val low: List<Double>,
        @SerialName("precipitation_probability_max") val rain: List<Int?> = emptyList(),
    )

    @Serializable
    data class Hourly(
        val time: List<Long> = emptyList(),
        @SerialName("temperature_2m") val temperature: List<Double?> = emptyList(),
        @SerialName("weather_code") val code: List<Int?> = emptyList(),
        @SerialName("precipitation_probability") val chance: List<Int?> = emptyList(),
        @SerialName("precipitation") val rain: List<Double?> = emptyList(),
    )
}

/** Hours that are over, or without a temperature, are left out. */
private fun hours(from: Forecast.Hourly, now: Long): List<HourForecast> = from.time.mapIndexedNotNull { i, at ->
    if (at + 3600 <= now) return@mapIndexedNotNull null
    HourForecast(
        at = Instant.fromEpochSeconds(at),
        temperature = from.temperature.getOrNull(i)?.takeIf { it in -50.0..55.0 } ?: return@mapIndexedNotNull null,
        sky = sky(from.code.getOrNull(i) ?: return@mapIndexedNotNull null),
        rainChance = from.chance.getOrNull(i)?.coerceIn(0, 100),
        rain = from.rain.getOrNull(i)?.takeIf { it in 0.0..500.0 },
    )
}

@Serializable
internal data class SeaPoint(val current: Current) {
    @Serializable
    data class Current(
        val time: Long,
        @SerialName("wave_height") val height: Double? = null,
        @SerialName("wave_period") val period: Double? = null,
        @SerialName("swell_wave_direction") val swellFrom: Double? = null,
        @SerialName("sea_surface_temperature") val water: Double? = null,
        @SerialName("wind_speed_10m") val wind: Double? = null,
        @SerialName("wind_direction_10m") val windFrom: Double? = null,
    )
}

@OptIn(ExperimentalSerializationApi::class)
internal fun readWeather(from: InputStream): Weather {
    val answer = Api.json.decodeFromStream(Forecast.serializer(), from)
    val now = answer.current
    val high = answer.daily.high.firstOrNull() ?: throw FetchProblem("The source left out today")
    val low = answer.daily.low.firstOrNull() ?: throw FetchProblem("The source left out today")
    if (listOf(now.temperature, high, low).any { it !in -50.0..55.0 }) throw FetchProblem("The source sent odd numbers")
    return Weather(
        temperature = now.temperature,
        sky = sky(now.code),
        // It can be a little warmer or colder now than the day's forecast says.
        high = maxOf(high, now.temperature),
        low = minOf(low, now.temperature),
        rainChance = answer.daily.rain.firstOrNull()?.coerceIn(0, 100),
        hours = hours(answer.hourly, now.time),
        updated = Instant.fromEpochSeconds(now.time),
        source = WEATHER_SOURCE,
    )
}

/** The WMO weather codes Open-Meteo uses. */
internal fun sky(code: Int): Sky = when (code) {
    0, 1 -> Sky.Clear
    2 -> Sky.PartlyCloudy
    45, 48 -> Sky.Fog
    in 51..57 -> Sky.Drizzle
    in 61..67, in 80..82 -> Sky.Rain
    in 71..77, 85, 86 -> Sky.Snow
    in 95..99 -> Sky.Thunder
    else -> Sky.Cloudy
}

@OptIn(ExperimentalSerializationApi::class)
internal fun readSeaPoints(from: InputStream): List<SeaPoint> = Api.json.decodeFromStream(from)

/** Answers come back in the order of [SPOTS]. A beach without a wave height is left out. */
internal fun surfReports(waves: List<SeaPoint>, wind: List<SeaPoint>): List<SurfReport> {
    if (waves.size != SPOTS.size || wind.size != SPOTS.size) throw FetchProblem("The source left out some beaches")
    return SPOTS.mapIndexedNotNull { i, spot ->
        val sea = waves[i].current
        val air = wind[i].current
        SurfReport(
            spotId = spot.id,
            waveHeight = sea.height?.takeIf { it in 0.0..30.0 } ?: return@mapIndexedNotNull null,
            wavePeriod = sea.period?.takeIf { it in 0.0..40.0 },
            swellFrom = sea.swellFrom?.let(::compass),
            windSpeed = air.wind?.takeIf { it in 0.0..300.0 },
            windFrom = air.windFrom?.let(::compass),
            waterTemperature = sea.water?.takeIf { it in -3.0..35.0 },
            updated = Instant.fromEpochSeconds(minOf(sea.time, air.time)),
            source = SURF_SOURCE,
        )
    }.ifEmpty { throw FetchProblem("The source sent no wave heights") }
}

private val POINTS = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")

internal fun compass(degrees: Double): String = POINTS[(degrees / 45).roundToInt().mod(8)]
