package tech.hookin.vancsplora.server

import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.decodeFromStream
import tech.hookin.vancsplora.model.*

/**
 * Finds movies and series with The Movie Database (https://www.themoviedb.org/api-terms-of-use), and where they can be
 * watched in Canada, which TMDB gets from JustWatch once a day. Free for apps that earn nothing, if both are named next
 * to the results. Answers stay in memory for a day; six months would be allowed.
 *
 * Privacy: what someone searches is never written down. As in [Geocoder], failures become a [FetchProblem] without
 * detail, because the HTTP client puts the whole address, with the search and our key, into its own messages.
 */
class Titles(
    private val out: Outbound,
    private val key: String,
    /** How long the titles of one page may take to be looked up. What is late counts as not checked. */
    private val patience: Duration = 2500.milliseconds,
    /** How many searches may run at the same time. */
    private val line: Int = 6,
    time: TimeSource = TimeSource.Monotonic,
) {
    private val running = AtomicInteger()
    /** They allow about 40 requests a second. */
    private val gate = Semaphore(8)
    private val pages = Recent<Pair<String, Int>, TitlePage>(100, 1.days, time)
    private val offers = Recent<String, Offers>(3_000, 1.days, time)
    private val stories = Recent<String, TitleStory>(1_000, 1.days, time)

    /** Up to twenty movies and twenty series a page, the closest names first. Throws [Busy] or [FetchProblem]. */
    suspend fun find(typed: String, page: Int): TitlePage {
        val q = typed.trim().replace(SPACES, " ")
        val name = q.lowercase() to page
        if (running.incrementAndGet() > line) {
            running.decrementAndGet()
            throw Busy()
        }
        try {
            val found = pages[name] ?: search(q, page).also { pages[name] = it }
            return coroutineScope {
                found.copy(items = found.items.map { title -> async { title.copy(offers = withTimeoutOrNull(patience) { offers(title) }) } }.awaitAll())
            }
        } finally {
            running.decrementAndGet()
        }
    }

    /** Movies and series one by one, because their common search also finds people and counts them. */
    private suspend fun search(q: String, page: Int): TitlePage = coroutineScope {
        val (movies, series) = TitleKind.entries.map { kind ->
            async {
                ask("/3/search/${kind.path}", mapOf("query" to q, "language" to "en-CA", "include_adult" to "false", "page" to "$page"), 4.seconds, ::readFound)
            }
        }.awaitAll()
        val items = movies.results.map { it to TitleKind.Movie } + series.results.map { it to TitleKind.Series }
        TitlePage(
            total = movies.total + series.total, page = page, pages = maxOf(movies.pages, series.pages).coerceIn(1, MAX_PAGES),
            items = items.filter { !it.first.adult }.sortedWith(compareBy({ closeness(it.first, q) }, { -it.first.popularity })).mapNotNull { title(it.first, it.second) },
        )
    }

    /** Null when it could not be checked. Then the next one who asks tries again. */
    private suspend fun offers(title: Title): Offers? = offers[title.id] ?: try {
        val id = title.id.substringAfter('-')
        ask("/3/${title.kind.path}/$id/watch/providers", emptyMap(), 3.seconds, ::readOffers).also { offers[title.id] = it }
    } catch (_: FetchProblem) {
        null
    }

    /** What one title is about, and its trailers. [id] is a [Title.id]. Throws [FetchProblem]. */
    suspend fun story(id: String): TitleStory = stories[id] ?: run {
        val kind = TitleKind.entries.first { id.startsWith(it.name.lowercase() + "-") }
        // Without the language of the videos only those marked as Canadian English would come, which is next to none.
        val query = mapOf("language" to "en-CA", "append_to_response" to "videos", "include_video_language" to "en,null")
        ask("/3/${kind.path}/${id.substringAfter('-')}", query, 4.seconds, ::readStory).also { stories[id] = it }
    }

    private suspend fun <T> ask(path: String, query: Map<String, String>, limit: Duration, read: (InputStream) -> T): T = try {
        gate.withPermit { out.fetch(Outbound.TMDB, path, query + ("api_key" to key), maxBytes = 1_000_000, limit = limit, read = read) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        throw FetchProblem("The search for titles failed")
    }

    companion object {
        /** Where TMDB ends. */
        const val MAX_PAGES = 500
        private val SPACES = Regex("\\s+")
    }
}

private val TitleKind.path get() = if (this == TitleKind.Movie) "movie" else "tv"

@Serializable
internal class TmdbFound(
    val results: List<TmdbTitle> = emptyList(),
    @SerialName("total_results") val total: Int = 0,
    @SerialName("total_pages") val pages: Int = 0,
)

/** Movies have a title and a release, series a name and a first broadcast. */
@Serializable
internal class TmdbTitle(
    val id: Long,
    val title: String? = null,
    val name: String? = null,
    @SerialName("release_date") val released: String? = null,
    @SerialName("first_air_date") val aired: String? = null,
    val popularity: Double = 0.0,
    val adult: Boolean = false,
    @SerialName("genre_ids") val genres: List<Int> = emptyList(),
    @SerialName("poster_path") val poster: String? = null,
)

@Serializable internal class TmdbStory(val overview: String? = null, val videos: TmdbVideos = TmdbVideos())
@Serializable internal class TmdbVideos(val results: List<TmdbVideo> = emptyList())
@Serializable
internal class TmdbVideo(
    val key: String, val site: String = "", val type: String = "", val name: String = "", val official: Boolean = false,
    @SerialName("published_at") val published: String? = null,
)

@Serializable internal class TmdbOffers(val results: Map<String, TmdbCountry> = emptyMap())
@Serializable
internal class TmdbCountry(
    val flatrate: List<TmdbService> = emptyList(),
    val free: List<TmdbService> = emptyList(),
    val ads: List<TmdbService> = emptyList(),
    val rent: List<TmdbService> = emptyList(),
    val buy: List<TmdbService> = emptyList(),
)
@Serializable internal class TmdbService(@SerialName("provider_name") val name: String, @SerialName("display_priority") val rank: Int = 0)

@OptIn(ExperimentalSerializationApi::class)
internal fun readFound(from: InputStream): TmdbFound = Api.json.decodeFromStream(from)

@OptIn(ExperimentalSerializationApi::class)
internal fun readStory(from: InputStream): TitleStory {
    val story = Api.json.decodeFromStream<TmdbStory>(from)
    return TitleStory(clean(story.overview, Film.LONGEST_ABOUT), trailers(story.videos.results))
}

/**
 * The real trailer first, then teasers. The oldest one is that of the movie itself or of the first season, not of an
 * anniversary. A red band trailer is only for adults who sign in, and does not play in an app.
 */
internal fun trailers(from: List<TmdbVideo>): List<String> = from
    .filter { it.site == "YouTube" && it.type in KINDS_OF_TRAILER && Api.TRAILER_KEY.matches(it.key) }
    .sortedWith(compareBy({ "red band" in it.name.lowercase() }, { KINDS_OF_TRAILER.indexOf(it.type) }, { !it.official }, { it.published ?: "9" }))
    .map { it.key }.distinct().take(3)

private val KINDS_OF_TRAILER = listOf("Trailer", "Teaser")

/** Only Canada counts here. A title that is missing there is nowhere to be had. */
@OptIn(ExperimentalSerializationApi::class)
internal fun readOffers(from: InputStream): Offers {
    val canada = Api.json.decodeFromStream<TmdbOffers>(from).results["CA"] ?: return Offers()
    return Offers(services(canada.flatrate), services(canada.free), services(canada.ads), services(canada.rent), services(canada.buy))
}

internal fun title(from: TmdbTitle, kind: TitleKind): Title? = Title(
    id = "${kind.name.lowercase()}-${from.id}", kind = kind,
    name = clean(from.title ?: from.name, 200) ?: return null,
    year = (from.released ?: from.aired)?.take(4)?.toIntOrNull(),
    link = "https://www.themoviedb.org/${kind.path}/${from.id}/watch?locale=CA",
    genres = from.genres.mapNotNull(GENRES::get).distinct().map { it.name },
    poster = from.poster?.removePrefix("/")?.takeIf(Api.POSTER_NAME::matches),
)

/** TMDB numbers its genres, some only for movies and some only for series. */
private val GENRES = mapOf(
    28 to Genre.Action, 12 to Genre.Action, 10759 to Genre.Action, 37 to Genre.Action,
    16 to Genre.Animation, 10751 to Genre.Animation, 10762 to Genre.Animation,
    35 to Genre.Comedy, 18 to Genre.Drama, 10766 to Genre.Drama, 10749 to Genre.Romance,
    80 to Genre.Crime, 9648 to Genre.Crime, 53 to Genre.Thriller, 27 to Genre.Horror,
    14 to Genre.Fantasy, 878 to Genre.Fantasy, 10765 to Genre.Fantasy,
    99 to Genre.Documentary, 10402 to Genre.Music, 36 to Genre.History, 10752 to Genre.History, 10768 to Genre.History,
    10770 to Genre.Other, 10763 to Genre.Other, 10764 to Genre.Other, 10767 to Genre.Other,
)

/** 0 for exactly these words, 1 when all of them are in the name, 2 when TMDB knows the title by another name. */
private fun closeness(title: TmdbTitle, typed: String): Int {
    val name = words(title.title ?: title.name.orEmpty())
    val wanted = words(typed)
    return if (name == wanted) 0 else if (wanted.all { w -> name.any { it.startsWith(w) } }) 1 else 2
}

private fun words(text: String): List<String> = plain(text).split(' ').filter { it.isNotEmpty() }

/**
 * JustWatch lists one service up to four times: with and without advertisements, and as an extra inside Amazon and
 * Apple TV. Here it is one [Offer], named as in our own guide, and the way through others only counts without a direct one.
 */
internal fun services(from: List<TmdbService>): List<Offer> = from.sortedBy { it.rank }
    .map { service ->
        val inside = INSIDE.find(service.name)
        serviceName(if (inside == null) service.name else service.name.take(inside.range.first)) to
            inside?.groupValues?.get(1)?.let { if (it.startsWith("am", ignoreCase = true)) "Amazon" else "Apple TV" }
    }
    .groupBy({ it.first }, { it.second })
    .map { (name, ways) -> Offer(name, if (null in ways) emptyList() else ways.filterNotNull().distinct().sorted()) }
    .sortedBy { it.through.isNotEmpty() }

private val INSIDE = Regex("\\s+(Amazon|Apple TV)\\s+Channel\\s*$", RegexOption.IGNORE_CASE)
private val PLANS = Regex("\\s+(Standard with Ads|Basic with Ads|with Ads|Premium|Kids)$", RegexOption.IGNORE_CASE)

private fun serviceName(raw: String): String {
    val name = raw.trim()
    // YouTube Premium is a subscription, YouTube is not.
    val plain = if (name.startsWith("YouTube")) name else name.replace(PLANS, "")
    return when (plain.lowercase()) {
        "amazon prime video" -> "Prime Video"
        "disney plus" -> "Disney+"
        "paramount plus" -> "Paramount+"
        "apple tv plus" -> "Apple TV"
        "amc plus" -> "AMC+"
        "acorntv" -> "Acorn TV"
        "britbox" -> "BritBox"
        else -> plain
    }
}
