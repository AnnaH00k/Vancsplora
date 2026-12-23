package tech.hookin.vancsplora.server

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.Appender
import ch.qos.logback.core.read.ListAppender
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.io.IOException
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.slf4j.LoggerFactory
import tech.hookin.vancsplora.model.*

private class Places(private val places: List<Place>) : Data {
    override fun events() = emptyList<CityEvent>()
    override fun places() = PlaceIndex(places) to NOW
    override fun weather(): Weather? = null
    override fun surf(): List<SurfReport>? = null
    override fun catalogue() = Catalogue(1)
    override fun health() = Health(true)
}

private fun place(id: String, name: String, lat: Double?, lon: Double?, city: String = "Vancouver") =
    Place(id, name, PlaceKind.Shop, "Supermarket", city = city, lat = lat, lon = lon, source = "OpenStreetMap")

/** Kitsilano, Downtown, Burnaby, and one without a point. */
private val SHOPS = listOf(
    place("kits", "Kits Market", 49.2684, -123.1550),
    place("down", "Downtown Market", 49.2827, -123.1207),
    place("burn", "Burnaby Market", 49.2276, -123.0076, "Burnaby"),
    place("none", "Somewhere Market", null, null),
)

private const val ROBSON = """{"features":[{"geometry":{"coordinates":[-123.1204584,49.2828744]},"properties":{"siteName":"","streetAddress":"800 Robson St","score":99,"matchPrecision":"CIVIC_NUMBER"}}]}"""

class GeocodeTest {
    private val metro = Metro.load()

    /** Every request that reached the address service, and an answer for it. */
    private class Upstream(var answer: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) {
        val asked: MutableList<HttpRequestData> = Collections.synchronizedList(mutableListOf())
        val outbound = Outbound(MockEngine { asked += it; answer(it) })
    }

    private fun json(text: String): suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData =
        { respond(text, headers = headersOf(HttpHeaders.ContentType, "application/json")) }

    private fun geocoder(upstream: Upstream, config: Config = Config(), gap: Duration = Duration.ZERO, line: Int = 4) =
        Geocoder(upstream.outbound, config, metro, gap, line)

    private fun api(
        geocoder: Geocoder?, limits: Limits = Limits(), data: Data = Places(SHOPS),
        test: suspend ApplicationTestBuilder.() -> Unit,
    ) = testApplication {
        application { api(Config(), data, limits, FixedClock(), geocoder) { "127.0.0.1" } }
        test()
    }

    private suspend fun HttpResponse.error() = Api.json.decodeFromString<ApiError>(bodyAsText()).message

    // ---- Labels ----

    @Test
    fun labelsAreShortAndStayInMetroVancouver() {
        // A real answer: the exact address first, then two whole streets.
        val found = readMatches(sample("bc-geocoder.json").byteInputStream(), metro)
        assertEquals(listOf("800 Robson St, Vancouver", "Robson St, Vancouver", "Robson Crt, Richmond"), found.map { it.label })
        assertEquals(49.2828744, found.first().point.lat)
        assertEquals("800 Robson St, Vancouver", readMatches(ROBSON.byteInputStream(), metro).single().label)
        val whistler = """{"features":[{"geometry":{"coordinates":[-122.9574,50.1163]},"properties":{"siteName":"","streetAddress":"4010 Whistler Way","score":99,"matchPrecision":"CIVIC_NUMBER"}}]}"""
        assertEquals(emptyList(), readMatches(whistler.byteInputStream(), metro))
        val vague = """{"features":[{"geometry":{"coordinates":[-123.1,49.26]},"properties":{"siteName":"","streetAddress":"Vancouver","score":99,"matchPrecision":"LOCALITY"}},{"geometry":{"coordinates":[-123.1,49.26]},"properties":{"siteName":"","streetAddress":"12 Main St","score":40,"matchPrecision":"CIVIC_NUMBER"}}]}"""
        assertEquals(emptyList(), readMatches(vague.byteInputStream(), metro))
        val park = """{"features":[{"geometry":{"coordinates":[-123.1036,49.2734]},"properties":{"siteName":"Science World","streetAddress":"1455 Quebec St","score":99,"matchPrecision":"CIVIC_NUMBER"}}]}"""
        assertEquals("Science World, 1455 Quebec St, Vancouver", readMatches(park.byteInputStream(), metro).single().label)
    }

    // ---- How the service is asked ----

    @Test
    fun asksTheProvinceTheWayItAsks() = runBlocking<Unit> {
        val upstream = Upstream(json(ROBSON))
        assertEquals(1, geocoder(upstream).find("800 Robson Street").size)
        val request = upstream.asked.single()
        assertEquals("https", request.url.protocol.name)
        assertEquals(Outbound.BC_GEOCODER, request.url.host)
        assertEquals("/addresses.geojson", request.url.encodedPath)
        val query = request.url.parameters
        assertEquals("800 Robson Street", query["addressString"])
        assertEquals(mapOf("outputSRS" to "4326", "autoComplete" to "false", "echo" to "false", "maxResults" to "12", "minScore" to "60"),
            listOf("outputSRS", "autoComplete", "echo", "maxResults", "minScore").associateWith { query[it] })
        assertEquals("Vancsplora/1.0 (+https://vancsplora.fyi)", request.headers[HttpHeaders.UserAgent])
    }

    @Test
    fun theCountryIsLeftOffBecauseTheServiceFindsNothingWithIt() = runBlocking<Unit> {
        // As copied from a map app set to German. The province answers no matches at all when the country is there.
        assertEquals("3639 W Broadway, Vancouver, BC V6R 2B8", withoutCountry("3639 W Broadway, Vancouver, BC V6R 2B8, Kanada"))
        assertEquals("800 Robson St, Vancouver, BC", withoutCountry(" 800 Robson St, Vancouver, BC, Canada. "))
        assertEquals("800 Robson St, Vancouver", withoutCountry("800 Robson St, Vancouver, Canadá"))
        assertEquals("800 Robson St, Vancouver, BC V6Z 3B7", withoutCountry("800 Robson St, Vancouver, BC V6Z 3B7, CA"))
        // Nothing else is touched: no comma, or a last part that only starts like a country.
        assertEquals("800 Robson St Vancouver Canada", withoutCountry("800 Robson St Vancouver Canada"))
        assertEquals("Canada Place", withoutCountry("Canada Place"))
        assertEquals("999 Canada Pl, Vancouver", withoutCountry("999 Canada Pl, Vancouver"))

        val upstream = Upstream(json(ROBSON))
        val geocoder = geocoder(upstream)
        geocoder.find("800 Robson St, Vancouver, BC, Kanada")
        assertEquals("800 Robson St, Vancouver, BC", upstream.asked.single().url.parameters["addressString"])
        geocoder.find("800 Robson St, Vancouver, BC")
        assertEquals(1, upstream.asked.size)
    }

    @Test
    fun repeatsComeFromMemory() = runBlocking<Unit> {
        val upstream = Upstream(json(ROBSON))
        val geocoder = geocoder(upstream)
        geocoder.find("800 Robson Street")
        assertEquals("800 Robson St, Vancouver", geocoder.find("800 robson street ").single().label)
        assertEquals(1, upstream.asked.size)
        geocoder.find("801 Robson Street")
        assertEquals(2, upstream.asked.size)
    }

    @Test
    fun theCacheForgetsTheOldestAndTheStale() {
        val time = kotlin.time.TestTimeSource()
        val recent = Recent<String, Int>(2, 10.milliseconds, time)
        recent["a"] = 1; recent["b"] = 2
        recent["a"]
        recent["c"] = 3
        assertNull(recent["b"])
        assertEquals(1, recent["a"])
        time += 11.milliseconds
        assertNull(recent["a"])
        assertTrue(recent.count <= 2)
    }

    @Test
    fun oneRequestASecondForEveryone() = runBlocking<Unit> {
        val upstream = Upstream(json(ROBSON))
        val geocoder = geocoder(upstream, gap = 300.milliseconds)
        val start = TimeSource.Monotonic.markNow()
        listOf("1 Main Street", "2 Main Street", "3 Main Street").map { async { geocoder.find(it) } }.forEach { it.await() }
        assertEquals(3, upstream.asked.size)
        assertTrue(start.elapsedNow() >= 600.milliseconds, "${start.elapsedNow()}")
    }

    @Test
    fun aLongLineIsBusyInsteadOfSlow() = runBlocking<Unit> {
        val release = CompletableDeferred<Unit>()
        val upstream = Upstream { release.await(); respond(ROBSON) }
        val geocoder = geocoder(upstream, line = 1)
        val first = async { geocoder.find("1 Main Street") }
        while (upstream.asked.isEmpty()) yield()
        assertFailsWith<Busy> { geocoder.find("2 Main Street") }
        release.complete(Unit)
        assertEquals(1, first.await().size)
    }

    @Test
    fun failuresSayNothingAboutTheAddress() = runBlocking<Unit> {
        val upstream = Upstream { throw IOException("Connect failed for https://geocoder.api.gov.bc.ca/addresses.geojson?addressString=Zqxv") }
        val problem = assertFailsWith<FetchProblem> { geocoder(upstream).find("Zqxv Street") }
        assertFalse("Zqxv" in problem.message)
        assertNull(problem.cause)
        upstream.answer = { respond("", HttpStatusCode.TooManyRequests) }
        assertFailsWith<FetchProblem> { geocoder(upstream).find("Zqxv Street") }
        upstream.answer = json("<html>")
        assertFailsWith<FetchProblem> { geocoder(upstream).find("Zqxv Street") }
    }

    // ---- The route ----

    @Test
    fun geocodeAnswers() = api(geocoder(Upstream(json(ROBSON)))) {
        val answer = client.get("/v1/geocode?q=800%20Robson%20Street")
        assertEquals(HttpStatusCode.OK, answer.status)
        assertEquals("no-store", answer.headers[HttpHeaders.CacheControl])
        assertEquals(GeoPoint(49.2828744, -123.1204584), Api.json.decodeFromString<List<GeoMatch>>(answer.bodyAsText()).single().point)
    }

    @Test
    fun geocodeChecksTheQuery() {
        val upstream = Upstream(json(ROBSON))
        api(geocoder(upstream)) {
            for (bad in listOf("", "?q=", "?q=ab", "?q=a%20b", "?q=%2C%2C%2C%2C", "?q=${"x".repeat(81)}", "?q=abc&q=def", "?q=abc%00")) {
                val answer = client.get("/v1/geocode$bad")
                assertEquals(HttpStatusCode.BadRequest, answer.status, bad)
                assertTrue(answer.error().isNotBlank(), bad)
            }
            assertEquals(HttpStatusCode.OK, client.get("/v1/geocode?q=abc").status)
            assertEquals(1, upstream.asked.size)
        }
    }

    @Test
    fun geocodeHasItsOwnStricterLimit() = api(geocoder(Upstream(json(ROBSON))), Limits(geocode = 2)) {
        suspend fun ask(visitor: String) = client.get("/v1/geocode?q=800%20Robson") { header("CF-Connecting-IP", visitor) }
        repeat(2) { assertEquals(HttpStatusCode.OK, ask("203.0.113.5").status) }
        val refused = ask("203.0.113.5")
        assertEquals(HttpStatusCode.TooManyRequests, refused.status)
        assertTrue("10 minutes" in refused.error())
        assertEquals(HttpStatusCode.OK, ask("203.0.113.6").status)
        // Other routes are not affected.
        assertEquals(HttpStatusCode.OK, client.get("/v1/health") { header("CF-Connecting-IP", "203.0.113.5") }.status)
    }

    @Test
    fun geocodeProblemsArePolite() {
        api(geocoder(Upstream { respond("", HttpStatusCode.InternalServerError) })) {
            val answer = client.get("/v1/geocode?q=800%20Robson")
            assertEquals(HttpStatusCode.BadGateway, answer.status)
            assertTrue(answer.error().isNotBlank())
            assertEquals("no-store", answer.headers[HttpHeaders.CacheControl])
        }
        api(null) {
            assertEquals(HttpStatusCode.ServiceUnavailable, client.get("/v1/geocode?q=800%20Robson").status)
        }
        val release = CompletableDeferred<Unit>()
        val slow = Upstream { release.await(); respond(ROBSON) }
        api(geocoder(slow, line = 1)) { coroutineScope {
            val first = async { client.get("/v1/geocode?q=1%20Main%20Street") }
            while (slow.asked.isEmpty()) yield()
            val busy = client.get("/v1/geocode?q=2%20Main%20Street")
            assertEquals(HttpStatusCode.ServiceUnavailable, busy.status)
            assertEquals("5", busy.headers[HttpHeaders.RetryAfter])
            assertTrue(busy.error().isNotBlank())
            release.complete(Unit)
            assertEquals(HttpStatusCode.OK, first.await().status)
        } }
    }

    // ---- Places near a point ----

    private suspend fun ApplicationTestBuilder.ids(query: String) =
        Api.json.decodeFromString<PlacePage>(client.get("/v1/places$query").bodyAsText()).items.map { it.id }

    @Test
    fun placesNearAPointComeNearestFirst() = api(null) {
        assertEquals(listOf("kits", "down", "burn", "none"), ids("?near=49.268,-123.155"))
        assertEquals(listOf("burn", "down", "kits", "none"), ids("?near=49.23,-123.0"))
        assertEquals(listOf("down", "kits"), ids("?near=49.283,-123.12&city=Vancouver&limit=2"))
        assertEquals(listOf("kits", "none"), ids("?near=49.283,-123.12&city=Vancouver&offset=1"))
        assertEquals(listOf("down", "kits"), ids("?near=49.283,-123.12&q=market&offset=0&limit=2"))
        assertEquals(listOf("burn"), ids("?near=49.283,-123.12&q=burnaby"))
        // Without a point, the order is by name as before.
        assertEquals(listOf("burn", "down", "kits", "none"), ids(""))
        assertEquals("private, max-age=3600", client.get("/v1/places?near=49.268,-123.155").headers[HttpHeaders.CacheControl])
        assertEquals("public, max-age=3600", client.get("/v1/places").headers[HttpHeaders.CacheControl])
    }

    @Test
    fun theServerSnapsThePointToo() {
        // Two points in the same grid cell get the same answer, however close a place is to one of them.
        val near = listOf(place("a", "A", 49.2701, -123.1551), place("b", "B", 49.2699, -123.1549))
        api(null, data = Places(near)) {
            assertEquals(ids("?near=49.2702,-123.1552"), ids("?near=49.2698,-123.1548"))
        }
    }

    @Test
    fun badPointsGetA400() = api(null) {
        for (bad in listOf(
            "49.2", "49.2,", ",-123.1", "49.2,-123.1,5", "abc,def", "49.2;-123.1", "1e2,-123", "NaN,-123.1", "Infinity,-123",
            "47.9,-123.1", "51.1,-123.1", "49.2,-120.9", "49.2,-125.1", "0x31,-123", "49.2 -123.1", "4.92e1,-123.1",
            "49.2,-123.1&near=49.2,-123.1", "49.${"1".repeat(40)},-123",
        )) {
            val answer = client.get("/v1/places?near=$bad")
            assertEquals(HttpStatusCode.BadRequest, answer.status, bad)
            assertTrue(answer.error().isNotBlank(), bad)
        }
        assertEquals(HttpStatusCode.OK, client.get("/v1/places?near=49,-123").status)
        assertEquals(HttpStatusCode.OK, client.get("/v1/places?near=%2049.2%20,%20-123.1%20").status)
    }

    // ---- Settings ----

    @Test
    fun geocoderSettings() {
        val default = Config.from(emptyMap())
        assertEquals(Outbound.BC_GEOCODER, default.geocoder?.host)
        assertNull(Config.from(mapOf("GEOCODER_URL" to "off")).geocoder)
        val own = Config.from(mapOf("GEOCODER_URL" to "https://geo.example.org/geocoder/", "GEOCODER_USER_AGENT" to "Test/2"))
        assertEquals("geo.example.org" to "/geocoder", own.geocoder?.host to own.geocoder?.path)
        assertEquals("Test/2", own.geocoderAgent)
        for (bad in listOf(
            "GEOCODER_URL" to "http://geo.example.org", "GEOCODER_URL" to "https://user@geo.example.org",
            "GEOCODER_URL" to "https://geo.example.org:8443", "GEOCODER_URL" to "https://geo.example.org/?x=1",
            "GEOCODER_URL" to "https://192.168.1.2", "GEOCODER_URL" to "geo.example.org", "GEOCODER_USER_AGENT" to "a\nb",
        )) {
            assertTrue(runCatching { Config.from(mapOf(bad)) }.exceptionOrNull() is IllegalArgumentException, "$bad")
        }
    }

    @Test
    fun anotherServiceMustBeAllowedOutFirst() = runBlocking<Unit> {
        val config = Config(geocoder = Endpoint("geo.example.org", "/geocoder"))
        val asked = mutableListOf<HttpRequestData>()
        val engine = MockEngine { asked += it; respond(ROBSON) }
        assertFailsWith<FetchProblem> { Geocoder(Outbound(engine), config, metro, Duration.ZERO).find("800 Robson") }
        assertEquals(0, asked.size)
        Geocoder(Outbound(engine, Outbound.HOSTS + "geo.example.org"), config, metro, Duration.ZERO).find("800 Robson")
        assertEquals("https://geo.example.org/geocoder/addresses.geojson", asked.single().url.toString().substringBefore('?'))
    }

    // ---- The log ----

    @Test
    fun addressesNeverReachTheLog() {
        val context = LoggerFactory.getILoggerFactory() as LoggerContext
        val root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)
        @Suppress("UNCHECKED_CAST")
        val console = root.getAppender("console") as ch.qos.logback.core.OutputStreamAppender<ILoggingEvent>
        val events = ListAppender<ILoggingEvent>().apply { this.context = context; start() }
        root.addAppender(events as Appender<ILoggingEvent>)
        /** Exactly what the console, and so systemd's journal, would get. */
        fun written() = events.list.joinToString("") { console.encoder.encode(it).decodeToString() }
        fun told() = events.list.joinToString("\n") { "${it.formattedMessage} ${it.throwableProxy?.message}" }
        val secret = "Zqxv"
        suspend fun ApplicationTestBuilder.search() {
            client.get("/v1/geocode?q=1234%20${secret}%20Street")
            client.get("/v1/geocode?q=${secret}${"x".repeat(80)}")
            client.get("/v1/places?near=49.2,-123.1&q=$secret")
        }
        val levels = context.loggerList.associateWith { it.level }
        try {
            // As configured.
            api(geocoder(Upstream { throw IOException("Failed: https://geocoder.api.gov.bc.ca/addresses.geojson?addressString=1234+$secret+Street") })) { search() }
            api(geocoder(Upstream(json(ROBSON)))) { search() }
            assertFalse(secret in told(), told())
            assertFalse(secret in written(), written())

            // Even with every logger at its most talkative, nothing written holds it.
            context.loggerList.forEach { it.level = Level.TRACE }
            api(geocoder(Upstream { throw IOException("Failed: https://geocoder.api.gov.bc.ca/addresses.geojson?addressString=1234+$secret+Street") })) { search() }
            api(geocoder(Upstream(json(ROBSON)))) { search() }
            // And if a library ever logs a whole address, the pattern removes the query.
            LoggerFactory.getLogger("io.ktor.test").error(
                "GET https://api.vancsplora.fyi/v1/geocode?q=1234+$secret+Street failed",
                IOException("url=https://geocoder.api.gov.bc.ca/addresses.geojson?echo=false&addressString=1234%20$secret, timeout"),
            )
            assertTrue("removed" in written())
            assertFalse(secret in written(), written())
        } finally {
            levels.forEach { (logger, level) -> logger.level = level }
            root.detachAppender(events)
        }
    }

    @Test
    fun redaction() {
        assertEquals("GET /v1/geocode?(removed) failed", redact("GET /v1/geocode?q=1234+West+4th failed"))
        assertEquals("[url=https://h/search?(removed) timeout=1]", redact("[url=https://h/search?q=a,b&c=d, timeout=1]"))
        assertEquals("Is it ready? Yes.", redact("Is it ready? Yes."))
    }
}
