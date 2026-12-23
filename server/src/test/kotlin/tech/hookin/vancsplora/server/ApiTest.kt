package tech.hookin.vancsplora.server

import io.ktor.client.request.get
import io.ktor.client.request.head
import io.ktor.client.request.header
import io.ktor.client.request.options
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import tech.hookin.vancsplora.model.*

internal val NOW = Instant.parse("2026-12-20T20:00:00Z")

internal class FixedClock(var now: Instant = NOW) : Clock {
    override fun now() = now
}

private fun event(id: String, start: String, end: String? = null) = CityEvent(
    id, "Event $id", "Show", setOf(Topic.Music), LocalDate.parse(start), end?.let(LocalDate::parse),
    url = "https://www.ticketmaster.ca/event/$id", source = "Ticketmaster",
)

private class Fake(val ready: Boolean = true) : Data {
    override fun events() = listOf(event("a", "2026-12-21"), event("b", "2026-12-01", "2026-12-24"), event("c", "2027-06-01"))
    override fun places() = if (ready) PlaceIndex(listOf(shop("1", "Café Één"), shop("2", "Bike Barn", "Burnaby"))) to NOW else null
    override fun weather() = if (ready) Weather(4.8, Sky.Cloudy, 5.7, 0.5, 10, NOW, "Test") else null
    override fun surf() = if (ready) listOf(SurfReport("tofino", 3.2, updated = NOW, source = "Test")) else null
    override fun catalogue() = Catalogue(3, trips = emptyList(), ideas = emptyList())
    override fun health() = Health(ready, mapOf("places" to FeedState(2, NOW)))
    private fun shop(id: String, name: String, city: String = "Vancouver") =
        Place(id, name, PlaceKind.Shop, "Shop", city = city, source = "OpenStreetMap")
}

class ApiTest {
    private fun api(
        config: Config = Config(), data: Data = Fake(), limits: Limits = Limits(), peer: String = "127.0.0.1",
        test: suspend ApplicationTestBuilder.() -> Unit,
    ) = testApplication {
        application { api(config, data, limits, FixedClock()) { peer } }
        test()
    }

    private suspend fun HttpResponse.error() = Api.json.decodeFromString<ApiError>(bodyAsText()).message

    @Test
    fun answersFollowTheContract() = api {
        val page = Api.json.decodeFromString<PlacePage>(client.get("/v1/places?q=cafe").bodyAsText())
        assertEquals(listOf("1"), page.items.map { it.id })
        assertEquals(NOW, page.updated)
        assertEquals(4.8, Api.json.decodeFromString<Weather>(client.get("/v1/weather").bodyAsText()).temperature)
        assertEquals("tofino", Api.json.decodeFromString<List<SurfReport>>(client.get("/v1/surf").bodyAsText()).single().spotId)
        assertTrue(Api.json.decodeFromString<Health>(client.get("/v1/health").bodyAsText()).ok)
    }

    @Test
    fun theCatalogueIsOnlySentWhenItIsNewer() = api {
        suspend fun get(query: String) = client.get("/v1/catalogue$query")
        assertEquals(3, Api.json.decodeFromString<Catalogue>(get("").bodyAsText()).version)
        assertFalse("ideas" in get("?have=3").bodyAsText())
        assertEquals(HttpStatusCode.BadRequest, get("?have=x").status)
        val shipped = shippedCatalogue()
        assertTrue(shipped.version > 0 && shipped.trips.isNotEmpty())
    }

    @Test
    fun eventsCoverTheAskedDaysIncludingOnesThatAlreadyStarted() = api {
        suspend fun ids(query: String) =
            Api.json.decodeFromString<List<CityEvent>>(client.get("/v1/events$query").bodyAsText()).map { it.id }
        assertEquals(listOf("a", "b"), ids(""))
        assertEquals(listOf("c"), ids("?from=2027-05-01&to=2027-06-01"))
        assertEquals(emptyList(), ids("?from=2027-01-01&to=2027-01-02"))
    }

    @Test
    fun badParametersGetA400WithAReason() = api {
        for (bad in listOf(
            "/v1/events?from=tomorrow", "/v1/events?from=2026-02-30", "/v1/events?from=1999-01-01",
            "/v1/events?from=2026-12-20&to=2026-12-19", "/v1/events?from=2026-01-01&to=2027-06-01",
            "/v1/places?q=${"x".repeat(81)}", "/v1/places?q=%00", "/v1/places?kind=shop", "/v1/places?kind=Casino",
            "/v1/places?limit=0", "/v1/places?limit=51", "/v1/places?limit=ten", "/v1/places?offset=-1",
            "/v1/places?offset=99999999999", "/v1/places?city=${"x".repeat(41)}", "/v1/places?q=a&q=b",
        )) {
            val answer = client.get(bad)
            assertEquals(HttpStatusCode.BadRequest, answer.status, bad)
            assertTrue(answer.error().isNotBlank(), bad)
            assertEquals("no-store", answer.headers[HttpHeaders.CacheControl], bad)
        }
        assertEquals(HttpStatusCode.OK, client.get("/v1/places?q=${"x".repeat(80)}&limit=50&kind=&city=").status)
    }

    @Test
    fun unknownPathsAndFailuresStayPolite() = api(data = object : Data by Fake() {
        override fun weather(): Weather = error("secret detail")
    }) {
        val missing = client.get("/admin")
        assertEquals(HttpStatusCode.NotFound, missing.status)
        assertTrue(missing.error().isNotBlank())
        val broken = client.get("/v1/weather")
        assertEquals(HttpStatusCode.InternalServerError, broken.status)
        assertFalse("secret" in broken.bodyAsText() || "Exception" in broken.bodyAsText())
    }

    @Test
    fun nothingToShowYetIsA503() = api(data = Fake(ready = false)) {
        for (path in listOf("/v1/places", "/v1/weather", "/v1/surf")) {
            assertEquals(HttpStatusCode.ServiceUnavailable, client.get(path).status, path)
        }
        assertEquals(HttpStatusCode.OK, client.get("/v1/health").status)
    }

    @Test
    fun onlyReadingIsAllowed() = api {
        assertEquals(HttpStatusCode.MethodNotAllowed, client.post("/v1/places").status)
        assertEquals(HttpStatusCode.MethodNotAllowed, client.options("/v1/places").status)
        assertEquals(HttpStatusCode.PayloadTooLarge, client.get("/v1/places") { setBody("hello") }.status)
        val head = client.head("/v1/weather")
        assertEquals(HttpStatusCode.OK, head.status)
        assertEquals("", head.bodyAsText())
        assertEquals("public, max-age=300", head.headers[HttpHeaders.CacheControl])
    }

    @Test
    fun answersCarrySecurityHeaders() = api {
        val headers = client.get("/v1/weather").headers
        assertEquals("nosniff", headers["X-Content-Type-Options"])
        assertEquals("vancsplora", headers[HttpHeaders.Server])
        assertTrue("default-src 'none'" in headers["Content-Security-Policy"].orEmpty())
        assertEquals("no-store", client.get("/v1/health").headers[HttpHeaders.CacheControl])
    }

    @Test
    fun onlyOurWebsitesMayCallFromABrowser() {
        suspend fun ApplicationTestBuilder.allowed(origin: String) =
            client.get("/v1/weather") { header(HttpHeaders.Origin, origin) }.headers[HttpHeaders.AccessControlAllowOrigin]

        api {
            assertEquals("https://vancsplora.fyi", allowed("https://vancsplora.fyi"))
            assertEquals("https://www.vancsplora.fyi", allowed("https://www.vancsplora.fyi"))
            for (other in listOf(
                "http://vancsplora.fyi", "https://evil.example", "https://vancsplora.fyi.evil.example",
                "https://evil.vancsplora.fyi", "http://localhost:8765", "null",
            )) assertNull(allowed(other), other)
        }
        api(Config(development = true, domain = "example.ca")) {
            assertEquals("http://localhost:8765", allowed("http://localhost:8765"))
            assertEquals("http://localhost:8081", allowed("http://localhost:8081"))
            assertEquals("https://example.ca", allowed("https://example.ca"))
            assertNull(allowed("https://vancsplora.fyi"))
            assertNull(allowed("http://localhost:9999"))
        }
        // The website on GitHub Pages, named in the settings.
        api(Config(allowedOrigins = setOf("annah00k.github.io"))) {
            assertEquals("https://annah00k.github.io", allowed("https://annah00k.github.io"))
            assertEquals("https://vancsplora.fyi", allowed("https://vancsplora.fyi"))
            for (other in listOf("http://annah00k.github.io", "https://evil.github.io", "https://annah00k.github.io.evil.example")) {
                assertNull(allowed(other), other)
            }
        }
    }

    private suspend fun ApplicationTestBuilder.ask(client: String? = null, path: String = "/v1/health") =
        this.client.get(path) { client?.let { header("CF-Connecting-IP", it) } }.status

    @Test
    fun visitorsBehindTheTunnelAreCountedApart() = api(limits = Limits(perClient = 2)) {
        repeat(2) { assertEquals(HttpStatusCode.OK, ask("203.0.113.5")) }
        assertEquals(HttpStatusCode.TooManyRequests, ask("203.0.113.5"))
        assertEquals(HttpStatusCode.OK, ask("203.0.113.6"))
        assertEquals("Too many requests. Wait a minute.", client.get("/v1/health") { header("CF-Connecting-IP", "203.0.113.5") }.error())
    }

    @Test
    fun aForgedHeaderFromOutsideTheTunnelDoesNotHelp() = api(limits = Limits(perClient = 2), peer = "192.0.2.9") {
        repeat(2) { assertEquals(HttpStatusCode.OK, ask("203.0.113.$it")) }
        assertEquals(HttpStatusCode.TooManyRequests, ask("203.0.113.77"))
    }

    @Test
    fun visitorsBehindTailscaleFunnelAreCountedByTheLastForwardedAddress() =
        api(Config(clientHeader = Config.FORWARDED_FOR), limits = Limits(perClient = 2)) {
            suspend fun forwarded(value: String) = client.get("/v1/health") { header("X-Forwarded-For", value) }.status
            repeat(2) { assertEquals(HttpStatusCode.OK, forwarded("203.0.113.5")) }
            assertEquals(HttpStatusCode.TooManyRequests, forwarded("203.0.113.5"))
            // Making up earlier entries does not give a fresh allowance: the proxy adds the real address last.
            assertEquals(HttpStatusCode.TooManyRequests, forwarded("198.51.100.1, 203.0.113.5"))
            assertEquals(HttpStatusCode.OK, forwarded("203.0.113.6"))
        }

    @Test
    fun wrongPathsCountForTheVisitorButNotForEveryone() = api(limits = Limits(perClient = 5, total = 3)) {
        repeat(5) { assertEquals(HttpStatusCode.NotFound, ask("203.0.113.1", "/nothing")) }
        assertEquals(HttpStatusCode.TooManyRequests, ask("203.0.113.1", "/nothing"))
        repeat(3) { assertEquals(HttpStatusCode.OK, ask("203.0.113.2$it")) }
        assertEquals(HttpStatusCode.TooManyRequests, ask("203.0.113.30"))
    }

    @Test
    fun clientKeys() {
        val trusted = Config().trustedProxies
        assertEquals("203.0.113.5", clientKey("127.0.0.1", "203.0.113.5", trusted))
        assertEquals("203.0.113.5", clientKey("::1", " 203.0.113.5 ", trusted))
        assertEquals("192.0.2.9", clientKey("192.0.2.9", "203.0.113.5", trusted))
        // Rubbish, names and lists are never believed.
        for (bad in listOf("", "localhost", "example.com", "1.2.3", "999.1.1.1", "203.0.113.5, 1.1.1.1", "a".repeat(500))) {
            assertEquals("127.0.0.1", clientKey("127.0.0.1", bad, trusted), bad)
        }
        // X-Forwarded-For: the last entry, and still only from our own proxy.
        assertEquals("203.0.113.5", clientKey("127.0.0.1", "198.51.100.1, 203.0.113.5", trusted, list = true))
        assertEquals("203.0.113.5", clientKey("127.0.0.1", "203.0.113.5", trusted, list = true))
        assertEquals("192.0.2.9", clientKey("192.0.2.9", "203.0.113.5", trusted, list = true))
        assertEquals("127.0.0.1", clientKey("127.0.0.1", "203.0.113.5, rubbish", trusted, list = true))
        // One home, two addresses.
        assertEquals(clientKey("127.0.0.1", "2001:db8:1:2::1", trusted), clientKey("127.0.0.1", "2001:db8:1:2:ffff::9", trusted))
        assertNotEquals(clientKey("127.0.0.1", "2001:db8:1:2::1", trusted), clientKey("127.0.0.1", "2001:db8:1:3::1", trusted))
    }

    @Test
    fun settings() {
        val default = Config.from(emptyMap())
        assertEquals("127.0.0.1" to 8080, default.host to default.port)
        assertFalse(default.development)
        val set = Config.from(mapOf("TICKETMASTER_API_KEY" to " k3y ", "TRUSTED_PROXIES" to "::1, 172.30.80.1", "PORT" to "8090"))
        assertEquals("k3y", set.ticketmasterKey)
        assertEquals(setOf("0:0:0:0:0:0:0:1", "172.30.80.1"), set.trustedProxies)
        assertFalse("k3y" in "$set")
        assertEquals("CF-Connecting-IP", default.clientHeader)
        assertEquals(emptySet(), default.allowedOrigins)
        val funnel = Config.from(mapOf("ALLOWED_ORIGINS" to "https://annah00k.github.io, https://x.example/", "CLIENT_IP_HEADER" to "x-forwarded-for"))
        assertEquals(setOf("annah00k.github.io", "x.example"), funnel.allowedOrigins)
        assertEquals("X-Forwarded-For", funnel.clientHeader)
        assertTrue(funnel.clientHeaderIsList)
        for (bad in listOf(
            "PORT" to "0", "PORT" to "web", "DOMAIN" to "https://x.y", "TRUSTED_PROXIES" to "example.com",
            "ALLOWED_ORIGINS" to "http://x.example", "ALLOWED_ORIGINS" to "https://x.example/app", "ALLOWED_ORIGINS" to "https://1.2.3.4",
            "ALLOWED_ORIGINS" to "x.example", "CLIENT_IP_HEADER" to "X-Real-IP",
        )) {
            assertTrue(runCatching { Config.from(mapOf(bad)) }.exceptionOrNull() is IllegalArgumentException, "$bad")
        }
    }
}
