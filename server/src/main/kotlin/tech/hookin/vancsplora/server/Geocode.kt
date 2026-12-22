package tech.hookin.vancsplora.server

import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.decodeFromStream
import tech.hookin.vancsplora.model.Api
import tech.hookin.vancsplora.model.GeoMatch
import tech.hookin.vancsplora.model.GeoPoint

/** Too many people are searching at once. Says nothing about what they searched. */
class Busy : Exception("Busy")

/**
 * Turns an address into a point with the BC Address Geocoder, run by the Province of British Columbia
 * (https://www2.gov.bc.ca/gov/content/data/geographic-data-services/location-services/geocoder). Politely: one request
 * a second for the whole server, our own User-Agent, and answers kept in memory so a repeat never goes out again.
 *
 * Privacy: the address someone types is never written down, not to disk and not to the log. Every failure is turned
 * into a [FetchProblem] without detail here, because the HTTP client puts the whole address, query included, into
 * its own error messages.
 */
class Geocoder(
    private val out: Outbound,
    private val config: Config,
    private val metro: Metro = Metro.load(),
    /** Time between two requests to the address service. */
    private val gap: Duration = 1.seconds,
    /** How many may wait in line, the one being asked included. With [gap] at one second, a few seconds of waiting. */
    private val line: Int = 4,
    private val time: TimeSource = TimeSource.Monotonic,
) {
    private val gate = Mutex()
    private val waiting = AtomicInteger()
    private var last: TimeMark? = null
    private val cache = Recent<String, List<GeoMatch>>(CACHE_SIZE, 1.days, time)

    /** Best match first, at most [MAX] and all in Metro Vancouver. Throws [Busy] or [FetchProblem]. */
    suspend fun find(typed: String): List<GeoMatch> {
        val q = withoutCountry(typed)
        val key = plain(q)
        cache[key]?.let { return it }
        if (waiting.incrementAndGet() > line) {
            waiting.decrementAndGet()
            throw Busy()
        }
        try {
            return gate.withLock {
                // Someone else may have asked the same while this one waited.
                cache[key]?.let { return@withLock it }
                last?.let { val wait = gap - it.elapsedNow(); if (wait.isPositive()) delay(wait) }
                try {
                    ask(q).also { cache[key] = it }
                } finally {
                    last = time.markNow()
                }
            }
        } finally {
            waiting.decrementAndGet()
        }
    }

    private suspend fun ask(q: String): List<GeoMatch> {
        val where = config.geocoder ?: throw FetchProblem("Off")
        return try {
            out.fetch(
                where.host, where.path + "/addresses.geojson",
                query = mapOf(
                    "addressString" to q, "maxResults" to "$ASK", "outputSRS" to "4326", "minScore" to "$MIN_SCORE",
                    "autoComplete" to "false", "echo" to "false",
                ),
                maxBytes = 128_000, limit = 10.seconds, agent = config.geocoderAgent,
            ) { readMatches(it, metro) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            throw FetchProblem("Address search failed")
        }
    }

    companion object {
        const val MAX = 5
        const val CACHE_SIZE = 500

        /** The service searches all of BC, so ask for more and keep those in Metro Vancouver. */
        const val ASK = 12

        /** Below this the match is a guess, such as only the town. */
        const val MIN_SCORE = 60
    }
}

/** How a map app may end an address it copies: "Canada", or the country in the reader's own language. */
private val COUNTRY = setOf("canada", "kanada", "ca")

/**
 * "3639 W Broadway, Vancouver, BC V6R 2B8, Kanada" becomes "3639 W Broadway, Vancouver, BC V6R 2B8". The province's
 * service finds nothing at all when the address ends in a country, and every address it knows is in Canada anyway.
 */
internal fun withoutCountry(address: String): String {
    val parts = address.trim().trimEnd(',', '.', ' ').split(',')
    return if (parts.size > 1 && plain(parts.last()) in COUNTRY) parts.dropLast(1).joinToString(",").trim() else address.trim()
}

@Serializable internal class BcAnswer(val features: List<BcFeature> = emptyList())
@Serializable internal class BcFeature(val geometry: BcPoint, val properties: BcAddress)
@Serializable internal class BcPoint(val coordinates: List<Double>)

@Serializable
internal class BcAddress(
    val siteName: String? = null,
    val streetAddress: String? = null,
    val score: Int = 0,
    val matchPrecision: String? = null,
)

/** Too vague to be someone's home: the service found only the town, the province or nothing. */
private val VAGUE = setOf("PROVINCE", "LOCALITY", "NONE")

@OptIn(ExperimentalSerializationApi::class)
internal fun readMatches(from: InputStream, metro: Metro): List<GeoMatch> =
    Api.json.decodeFromStream(BcAnswer.serializer(), from).features
        .filter { it.properties.score >= Geocoder.MIN_SCORE && it.properties.matchPrecision !in VAGUE }
        .mapNotNull { match(it, metro) }
        .distinctBy { it.label }
        .take(Geocoder.MAX)

/**
 * "800 Robson St" in Vancouver becomes "800 Robson St, Vancouver". The city comes from our own municipal borders,
 * which also drop anything outside Metro Vancouver.
 */
internal fun match(feature: BcFeature, metro: Metro): GeoMatch? {
    val (lon, lat) = feature.geometry.coordinates.takeIf { it.size >= 2 } ?: return null
    val city = metro.city(lat, lon) ?: return null
    val name = clean(feature.properties.siteName, 60)
    val street = clean(feature.properties.streetAddress, 80)
    val label = clean(listOfNotNull(name, street, city).distinct().joinToString(", "), 120) ?: return null
    return GeoMatch(label, GeoPoint(lat, lon))
}

/** A small map that forgets the least used entry when full, and anything older than [keep]. */
internal class Recent<K, V>(private val size: Int, private val keep: Duration, private val time: TimeSource) {
    private class Kept<V>(val value: V, val at: TimeMark)

    private val map = object : LinkedHashMap<K, Kept<V>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, Kept<V>>) = this.size > this@Recent.size
    }

    @Synchronized operator fun get(key: K): V? {
        val kept = map[key] ?: return null
        if (kept.at.elapsedNow() > keep) {
            map.remove(key)
            return null
        }
        return kept.value
    }

    @Synchronized operator fun set(key: K, value: V) {
        map[key] = Kept(value, time.markNow())
    }

    @get:Synchronized val count get() = map.size
}
