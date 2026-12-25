package tech.hookin.vancsplora.data

import com.russhwolf.settings.Settings
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import tech.hookin.vancsplora.AppConfig
import tech.hookin.vancsplora.model.*

/** [fetched] is when the server last answered. [saved] is true when this is a kept copy because it did not answer now. */
data class Answer<T>(val value: T, val fetched: Instant, val saved: Boolean)

/** Live data from our server. Every call returns null rather than failing, so screens fall back to [Bundled]. */
class Live(
    private val http: HttpClient = HttpClient {
        install(HttpTimeout) { requestTimeoutMillis = 8_000; connectTimeoutMillis = 4_000 }
    },
    private val settings: Settings = Settings(),
    private val base: String = AppConfig.apiUrl,
) {
    suspend fun weather(): Answer<Weather>? = keep(Api.WEATHER, Weather.serializer())
    suspend fun surf(): Answer<List<SurfReport>>? = keep(Api.SURF, ListSerializer(SurfReport.serializer()))
    /** [after] is when a search found something: the phone then asks anew instead of using an answer from before it. */
    suspend fun events(from: LocalDate, to: LocalDate, after: Instant? = null): Answer<List<CityEvent>>? =
        keep(Api.EVENTS, ListSerializer(CityEvent.serializer()), "from" to "$from", "to" to "$to", "after" to after?.epochSeconds?.toString())

    /** The server's ideas and trips as text, or only their version when [have] is as new. [Atlas] keeps them. */
    suspend fun catalogue(have: Int): String? = fetch(Api.CATALOGUE, "have" to "$have")

    /**
     * Searches are not kept on the device. With [near], nearest first. Only the point snapped to [Api.NEAR_STEP]
     * is sent, so the server never learns more than the part of town.
     */
    suspend fun places(
        q: String, kind: PlaceKind?, city: String?, offset: Int = 0, limit: Int = 30, near: GeoPoint? = null,
    ): PlacePage? =
        fetch(
            Api.PLACES, "q" to q.take(Api.MAX_QUERY), "kind" to kind?.name, "city" to city, "offset" to "$offset", "limit" to "$limit",
            "near" to near?.let(Api::snap)?.let { "${coordinate(it.lat)},${coordinate(it.lon)}" },
        )?.let { decode(PlacePage.serializer(), it) }

    /** Address to point, Metro Vancouver only. Call it when someone presses Save, never while they type. Not kept. */
    suspend fun geocode(q: String): List<GeoMatch>? {
        val text = q.trim().take(Api.MAX_QUERY).takeIf { it.isNotEmpty() } ?: return null
        return fetch(Api.GEOCODE, "q" to text)?.let { decode(ListSerializer(GeoMatch.serializer()), it) }
    }

    /** Movies and series, and where to watch them in Canada. Not kept on the device. */
    suspend fun titles(q: String, page: Int = 1): TitlePage? =
        fetch(Api.TITLES, "q" to q.trim().take(Api.MAX_QUERY), "page" to "$page")?.let { decode(TitlePage.serializer(), it) }

    /** The picture on the front of a movie or series, a JPEG. */
    suspend fun poster(name: String): ByteArray? = if (!Api.POSTER_NAME.matches(name)) null else ask("${Api.POSTER}/$name") { it.bodyAsBytes() }

    /** What a movie or series is about, and its trailers. Null when the server does not answer. */
    suspend fun story(id: String): TitleStory? = if (!Api.TITLE_ID.matches(id)) null else fetch("${Api.STORY}/$id")?.let { decode(TitleStory.serializer(), it) }

    private suspend fun <T> keep(path: String, type: KSerializer<T>, vararg query: Pair<String, String?>): Answer<T>? {
        val text = fetch(path, *query)
        val fresh = text?.let { decode(type, it) }
        if (text != null && fresh != null) {
            val now = Clock.System.now()
            // Browsers cap storage. Not keeping a copy is fine; failing is not.
            try {
                settings.putString("live$path", text)
                settings.putString("live$path.at", "$now")
            } catch (_: Throwable) {
            }
            return Answer(fresh, now, saved = false)
        }
        val old = settings.getStringOrNull("live$path")?.let { decode(type, it) } ?: return null
        val at = settings.getStringOrNull("live$path.at")?.let(Instant::parseOrNull) ?: return null
        return Answer(old, at, saved = true)
    }

    private suspend fun fetch(path: String, vararg query: Pair<String, String?>): String? = ask(path, *query) { it.bodyAsText() }

    private suspend fun <T> ask(path: String, vararg query: Pair<String, String?>, read: suspend (HttpResponse) -> T): T? = try {
        val response = http.get(base + path) { query.forEach { (key, value) -> if (!value.isNullOrEmpty()) parameter(key, value) } }
        if (response.status.isSuccess()) read(response) else null
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }

    /** Three decimals are enough for the grid, and leave out the rounding noise of doubles such as 49.26999999. */
    private fun coordinate(value: Double): String {
        val thousandths = kotlin.math.round(value * 1000).toLong()
        val sign = if (thousandths < 0) "-" else ""
        val whole = kotlin.math.abs(thousandths)
        return "$sign${whole / 1000}.${(whole % 1000).toString().padStart(3, '0')}"
    }

    private fun <T> decode(type: KSerializer<T>, text: String): T? = runCatching { Api.json.decodeFromString(type, text) }.getOrNull()
}
