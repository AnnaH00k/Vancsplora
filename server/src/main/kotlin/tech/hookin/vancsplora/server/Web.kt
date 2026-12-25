package tech.hookin.vancsplora.server

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.TextContent
import io.ktor.http.withCharset
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationStopPreparing
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.compression.gzip
import io.ktor.server.plugins.compression.minimumSize
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.method
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import org.slf4j.LoggerFactory
import tech.hookin.vancsplora.model.*

/** What the routes need. [places] and the rest return null when there is nothing to show yet. */
interface Data {
    fun events(): List<CityEvent>
    fun places(): Pair<PlaceIndex, kotlin.time.Instant>?
    fun weather(): Weather?
    fun surf(): List<SurfReport>?
    fun catalogue(): Catalogue
    fun health(): Health
}

/**
 * How many requests one visitor, and everyone together, may make in a minute, and how many address searches one
 * visitor may make in ten minutes. Saving a home address takes one or two. [titles] is the same for movies and series,
 * where every pause while typing is a search.
 *
 * For members: attempts to join in ten minutes, for one visitor and for all, wrong tokens in ten minutes from one
 * visitor, and requests of one member in a minute.
 */
class Limits(
    val perClient: Int = 120, val total: Int = 3_000, val geocode: Int = 10, val titles: Int = 60,
    val joins: Int = 5, val allJoins: Int = 50, val wrongTokens: Int = 30, val perMember: Int = 120,
)

private class BadInput(override val message: String) : Exception(message)

private val JSON = ContentType.Application.Json.withCharset(Charsets.UTF_8)
private val EVERYONE = RateLimitName("everyone")
private val ADDRESSES = RateLimitName("addresses")
private val TITLES = RateLimitName("titles")
private val log = LoggerFactory.getLogger("vancsplora.web")

fun Application.api(
    config: Config,
    data: Data,
    limits: Limits = Limits(),
    clock: Clock = Clock.System,
    /** Null when address search is off. */
    geocoder: Geocoder? = null,
    /** Null when the search for movies and series is off. */
    titles: Titles? = null,
    /** Null when there are no pictures for them. */
    posters: Posters? = null,
    /** Null leaves only the public API. */
    members: Members? = null,
    /** The address of whoever is at the other end of the connection. Tests replace it. */
    peer: (ApplicationCall) -> String = { it.request.local.remoteAddress },
) {
    install(DefaultHeaders) {
        header(HttpHeaders.Server, "vancsplora")
        header("X-Content-Type-Options", "nosniff")
        header("X-Frame-Options", "DENY")
        header("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'")
        header("Referrer-Policy", "no-referrer")
        header(HttpHeaders.StrictTransportSecurity, "max-age=31536000")
    }
    install(Compression) { gzip { minimumSize(1024) } }
    install(StatusPages) {
        exception<BadInput> { call, e -> call.problem(HttpStatusCode.BadRequest, e.message) }
        exception<Refusal> { call, e ->
            e.wait?.let { call.response.header(HttpHeaders.RetryAfter, "${it.inWholeSeconds + 1}") }
            call.problem(e.status, e.message)
        }
        exception<SignedOut> { call, _ ->
            call.response.header(HttpHeaders.WWWAuthenticate, "Bearer")
            call.problem(HttpStatusCode.Unauthorized, "This phone is signed out.")
        }
        exception<BadRequestException> { call, _ -> call.problem(HttpStatusCode.BadRequest, "The request could not be read.") }
        exception<Throwable> { call, e ->
            log.error("A request failed", e)
            call.problem(HttpStatusCode.InternalServerError, "Something went wrong here. Try again later.")
        }
        status(HttpStatusCode.NotFound) { call, code -> call.problem(code, "There is nothing here.") }
        status(HttpStatusCode.Forbidden) { call, code -> call.problem(code, "This website may not use the API.") }
        status(HttpStatusCode.TooManyRequests) { call, code ->
            if (call.request.path() == Api.GEOCODE) call.problem(code, "That was a lot of address searches. Try again in 10 minutes.")
            else if (call.request.path() == Api.TITLES) call.problem(code, "That was a lot of searches. Try again in 10 minutes.")
            else call.problem(code, "Too many requests. Wait a minute.")
        }
    }
    install(RateLimit) {
        // Runs first and for every path, so one visitor cannot use up the shared allowance below.
        global {
            rateLimiter(limit = limits.perClient, refillPeriod = 1.minutes)
            requestKey { clientKey(peer(it), it.request.headers[config.clientHeader], config.trustedProxies, config.clientHeaderIsList) }
        }
        register(EVERYONE) { rateLimiter(limit = limits.total, refillPeriod = 1.minutes) }
        // Each search costs a turn at the address service, which we ask at most once a second.
        register(ADDRESSES) {
            rateLimiter(limit = limits.geocode, refillPeriod = 10.minutes)
            requestKey { clientKey(peer(it), it.request.headers[config.clientHeader], config.trustedProxies, config.clientHeaderIsList) }
        }
        // One search asks the source about forty times: twice for the titles, then once for each of them.
        register(TITLES) {
            rateLimiter(limit = limits.titles, refillPeriod = 10.minutes)
            requestKey { clientKey(peer(it), it.request.headers[config.clientHeader], config.trustedProxies, config.clientHeaderIsList) }
        }
    }
    if (members != null) install(NoWebPages)
    install(CORS) {
        allowHost(config.domain, schemes = listOf("https"), subDomains = listOf("www"))
        config.allowedOrigins.forEach { allowHost(it, schemes = listOf("https")) }
        if (config.development) DEVELOPMENT_HOSTS.forEach { allowHost(it, schemes = listOf("http")) }
        maxAgeInSeconds = 86_400
    }
    install(ReadOnly) { membersMayWrite = members != null }
    if (members != null) monitor.subscribe(ApplicationStopPreparing) { members.accounts.live.stop() }

    routing {
        rateLimit(EVERYONE) {
            read(Api.EVENTS) {
                val from = date("from") ?: clock.today()
                val to = date("to") ?: (from + DatePeriod(days = 60))
                if (to < from) throw BadInput("\"to\" must not be before \"from\".")
                if (from.daysUntil(to) > MAX_DAYS) throw BadInput("Ask for at most $MAX_DAYS days at a time.")
                val found = data.events().filter { event -> event.start?.let { it <= to && (event.end ?: it) >= from } == true }
                call.send(ListSerializer(CityEvent.serializer()), found, 1.minutes)
            }
            read(Api.PLACES) {
                val q = text("q", Api.MAX_QUERY)
                val kind = text("kind", 20)?.let { name ->
                    PlaceKind.entries.firstOrNull { it.name == name }
                        ?: throw BadInput("\"kind\" must be one of ${PlaceKind.entries.joinToString()}.")
                }
                val city = text("city", 40)
                val offset = number("offset", 0..100_000) ?: 0
                val limit = number("limit", 1..Api.MAX_LIMIT) ?: 30
                val near = point("near")
                val (index, updated) = data.places() ?: return@read call.notYet()
                // Even snapped, a point near home is nobody else's business: no shared caches.
                call.send(PlacePage.serializer(), index.search(q.orEmpty(), kind, city, offset, limit, updated, near), 60.minutes, shared = near == null)
            }
            rateLimit(ADDRESSES) {
                read(Api.GEOCODE) {
                    val q = text("q", Api.MAX_QUERY)
                    if (q == null || plain(q).count { it.isLetterOrDigit() } < MIN_ADDRESS) throw BadInput("\"q\" must be an address of at least $MIN_ADDRESS letters or numbers.")
                    val geocoder = geocoder ?: return@read call.problem(HttpStatusCode.ServiceUnavailable, "Address search is switched off.")
                    // Never logged: the problems below carry no detail, and the address stays out of every message.
                    val found = try {
                        geocoder.find(q)
                    } catch (_: Busy) {
                        call.response.header(HttpHeaders.RetryAfter, "5")
                        return@read call.problem(HttpStatusCode.ServiceUnavailable, "Many people are searching right now. Try again in a few seconds.")
                    } catch (_: FetchProblem) {
                        return@read call.problem(HttpStatusCode.BadGateway, "Address search is not answering right now. Try again later.")
                    }
                    call.send(ListSerializer(GeoMatch.serializer()), found, Duration.ZERO)
                }
            }
            rateLimit(TITLES) {
                read(Api.TITLES) {
                    val q = text("q", Api.MAX_QUERY)
                    if (q == null || q.count { it.isLetterOrDigit() } < Api.MIN_TITLE) throw BadInput("\"q\" must have at least ${Api.MIN_TITLE} letters or numbers.")
                    val page = number("page", 1..Titles.MAX_PAGES) ?: 1
                    val titles = titles ?: return@read call.problem(HttpStatusCode.ServiceUnavailable, "The search for movies and series is switched off.")
                    val found = try {
                        titles.find(q, page)
                    } catch (_: Busy) {
                        call.response.header(HttpHeaders.RetryAfter, "5")
                        return@read call.problem(HttpStatusCode.ServiceUnavailable, "Many people are searching right now. Try again in a few seconds.")
                    } catch (_: FetchProblem) {
                        return@read call.problem(HttpStatusCode.BadGateway, "The search for movies and series is not answering right now. Try again later.")
                    }
                    call.send(TitlePage.serializer(), found, Duration.ZERO)
                }
            }
            read("${Api.POSTER}/{name}") {
                val name = call.parameters["name"]?.takeIf(Api.POSTER_NAME::matches) ?: return@read call.problem(HttpStatusCode.NotFound, "There is nothing here.")
                val posters = posters ?: return@read call.problem(HttpStatusCode.ServiceUnavailable, "Posters are switched off.")
                val picture = try {
                    posters.get(name)
                } catch (_: FetchProblem) {
                    return@read call.problem(HttpStatusCode.BadGateway, "The poster could not be fetched. Try again later.")
                } ?: return@read call.problem(HttpStatusCode.NotFound, "There is no such poster.")
                call.picture(picture)
            }
            read("${Api.STORY}/{id}") {
                val id = call.parameters["id"]?.takeIf(Api.TITLE_ID::matches) ?: return@read call.problem(HttpStatusCode.NotFound, "There is nothing here.")
                val titles = titles ?: return@read call.problem(HttpStatusCode.ServiceUnavailable, "The search for movies and series is switched off.")
                val story = try {
                    titles.story(id)
                } catch (_: FetchProblem) {
                    return@read call.problem(HttpStatusCode.BadGateway, "What it is about could not be fetched. Try again later.")
                }
                call.send(TitleStory.serializer(), story, 60.minutes)
            }
            read(Api.CATALOGUE) {
                val have = number("have", 0..1_000_000) ?: 0
                val all = data.catalogue()
                call.send(Catalogue.serializer(), if (all.version > have) all else Catalogue(all.version), 60.minutes)
            }
            read(Api.WEATHER) { call.send(Weather.serializer(), data.weather() ?: return@read call.notYet(), 5.minutes) }
            read(Api.SURF) {
                call.send(ListSerializer(SurfReport.serializer()), data.surf() ?: return@read call.notYet(), 10.minutes)
            }
            read(Api.HEALTH) { call.send(Health.serializer(), data.health(), Duration.ZERO) }
            if (members != null) memberRoutes(members, limits, clock) {
                clientKey(peer(it), it.request.headers[config.clientHeader], config.trustedProxies, config.clientHeaderIsList)
            }
        }
    }
}

private const val MAX_DAYS = 366
private const val MIN_ADDRESS = 3

/** Wide enough for anyone in Metro Vancouver, and for the app's default point downtown. */
private val NEAR_LAT = 48.0..51.0
private val NEAR_LON = -125.0..-121.0
private val NUMBER = Regex("-?\\d{1,3}(\\.\\d{1,10})?")
private val DEVELOPMENT_HOSTS = listOf("localhost:8765", "localhost:8081")

private class ReadOnlyConfig { var membersMayWrite = false }

/**
 * Only GET and HEAD, and no bodies, except on the paths for members, which look after themselves. CORS has already
 * answered the browser's own OPTIONS questions.
 */
private val ReadOnly = createApplicationPlugin("ReadOnly", ::ReadOnlyConfig) {
    val membersMayWrite = pluginConfig.membersMayWrite
    onCall { call ->
        if (membersMayWrite && mayWrite(call)) return@onCall
        val headers = call.request.headers
        val length = headers[HttpHeaders.ContentLength]
        if (call.request.httpMethod != HttpMethod.Get && call.request.httpMethod != HttpMethod.Head) {
            call.response.header(HttpHeaders.Allow, "GET, HEAD")
            call.problem(HttpStatusCode.MethodNotAllowed, "This API is read-only.")
        } else if ((length != null && length != "0") || headers[HttpHeaders.TransferEncoding] != null) {
            call.problem(HttpStatusCode.PayloadTooLarge, "Send no body.")
        }
    }
}

private fun Route.read(path: String, handle: suspend RoutingContext.() -> Unit) {
    for (verb in listOf(HttpMethod.Get, HttpMethod.Head)) route(path) { method(verb) { handle(handle) } }
}

/**
 * Who to count a request for. The header is only believed when it comes through our own tunnel; anyone else could write
 * anything in it. With [list] (X-Forwarded-For) only the last entry counts: our proxy adds the real address at the end,
 * after whatever the visitor sent. One home gets a whole block of IPv6 addresses, so those count by their first half.
 */
internal fun clientKey(peer: String, header: String?, trusted: Set<String>, list: Boolean = false): String {
    val direct = canonicalAddress(peer) ?: peer
    val written = if (list) header?.substringAfterLast(',') else header
    val address = if (direct in trusted) written?.trim()?.let(::canonicalAddress) ?: direct else direct
    return if (':' in address) address.split(':').take(4).joinToString(":") else address
}

// ---- Reading parameters ----

/** Null when absent or blank. */
private fun RoutingContext.text(name: String, max: Int): String? {
    val all = call.request.queryParameters.getAll(name) ?: return null
    val value = all.singleOrNull() ?: throw BadInput("\"$name\" may appear only once.")
    if (value.length > max) throw BadInput("\"$name\" may have at most $max characters.")
    if (value.any { it.isISOControl() }) throw BadInput("\"$name\" has characters that are not allowed.")
    return value.trim().takeIf { it.isNotEmpty() }
}

private fun RoutingContext.number(name: String, range: IntRange): Int? = text(name, 9)?.let { value ->
    value.toIntOrNull()?.takeIf { it in range } ?: throw BadInput("\"$name\" must be a number from ${range.first} to ${range.last}.")
}

private fun RoutingContext.date(name: String): LocalDate? = text(name, 10)?.let { value ->
    LocalDate.Formats.ISO.parseOrNull(value)?.takeIf { it.year in 2020..2100 } ?: throw BadInput("\"$name\" must be a date such as 2026-12-31.")
}

/** "49.268,-123.155", snapped to the [Api.NEAR_STEP] grid in case the app did not. */
private fun RoutingContext.point(name: String): GeoPoint? = text(name, 40)?.let { value ->
    val parts = value.split(',').map { it.trim() }
    val lat = parts.getOrNull(0)?.takeIf(NUMBER::matches)?.toDoubleOrNull()
    val lon = parts.getOrNull(1)?.takeIf(NUMBER::matches)?.toDoubleOrNull()
    val point = if (parts.size == 2 && lat != null && lon != null) GeoPoint(lat, lon) else null
    if (point == null || !isNear(point)) throw BadInput("\"$name\" must be a point in Metro Vancouver such as 49.27,-123.12.")
    Api.snap(point)
}

internal fun isNear(point: GeoPoint): Boolean = point.lat in NEAR_LAT && point.lon in NEAR_LON

// ---- Answering ----

internal suspend fun <T> ApplicationCall.send(type: KSerializer<T>, value: T, keep: Duration, shared: Boolean = true) {
    val who = if (shared) "public" else "private"
    response.header(HttpHeaders.CacheControl, if (keep > Duration.ZERO) "$who, max-age=${keep.inWholeSeconds}" else "no-store")
    body(Api.json.encodeToString(type, value), HttpStatusCode.OK)
}

/** The same name is always the same picture, so whoever has it need not ask again. */
private suspend fun ApplicationCall.picture(jpeg: ByteArray) {
    response.header(HttpHeaders.CacheControl, "public, max-age=${30.days.inWholeSeconds}, immutable")
    if (request.httpMethod != HttpMethod.Head) return respondBytes(jpeg, ContentType.Image.JPEG)
    respond(object : OutgoingContent.NoContent() {
        override val contentType = ContentType.Image.JPEG
        override val status = HttpStatusCode.OK
        override val contentLength = jpeg.size.toLong()
    })
}

private suspend fun ApplicationCall.notYet() {
    response.header(HttpHeaders.RetryAfter, "${60.seconds.inWholeSeconds}")
    problem(HttpStatusCode.ServiceUnavailable, "This is not ready yet. Try again in a minute.")
}

internal suspend fun ApplicationCall.problem(code: HttpStatusCode, message: String) {
    response.headers.append(HttpHeaders.CacheControl, "no-store", safeOnly = false)
    body(Api.json.encodeToString(ApiError.serializer(), ApiError(message)), code)
}

/** HEAD gets the same headers as GET, and nothing after them. */
internal suspend fun ApplicationCall.body(json: String, code: HttpStatusCode) {
    if (request.httpMethod != HttpMethod.Head) return respond(TextContent(json, JSON, code))
    respond(object : OutgoingContent.NoContent() {
        override val contentType = JSON
        override val status = code
        override val contentLength = json.encodeToByteArray().size.toLong()
    })
}
