package tech.hookin.vancsplora.server

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.io.IOException
import java.util.Collections
import kotlin.test.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.slf4j.LoggerFactory
import tech.hookin.vancsplora.model.*

private const val KEY = "0123456789abcdef0123456789abcdef"

private const val MOVIES = """{"page":1,"total_pages":18,"total_results":360,"results":[
    {"id":921,"title":"Cinderella Man","release_date":"2005-06-02","popularity":30.6},
    {"id":8703,"title":"Three Wishes for Aschenbrödel","release_date":"1973-11-16","popularity":44.3},
    {"id":11224,"title":"Cinderella","release_date":"1950-02-22","popularity":11.3},
    {"id":150689,"title":"Cinderella","release_date":"2015-03-06","popularity":14.7,"genre_ids":[18,14,10749,878,424242],"poster_path":"/j91LJmcWo16CArFOoapsz84bwxb.jpg"},
    {"id":5,"title":"Cinderella","release_date":"","popularity":0.1},
    {"id":6,"title":"Cinderella After Dark","adult":true,"popularity":99.0}]}"""
private const val SERIES = """{"page":1,"total_pages":4,"total_results":61,"results":[{"id":81732,"name":"Cinderella","first_air_date":"2011-10-30","popularity":2.3,"genre_ids":[10765],"poster_path":"/../x.jpg"}]}"""

class TitlesTest {
    /** Stands in for TMDB. [offers] answers for one title, by its path. */
    private class Tmdb(
        var search: (HttpRequestData) -> String = { if ("/tv" in it.url.encodedPath) SERIES else MOVIES },
        var offers: suspend (String) -> String? = { """{"results":{}}""" },
    ) {
        val asked: MutableList<HttpRequestData> = Collections.synchronizedList(mutableListOf())
        val outbound = Outbound(MockEngine { request ->
            asked += request
            val path = request.url.encodedPath
            val text = if (path.startsWith("/3/search/")) search(request) else offers(path)
            if (text == null) respond("", HttpStatusCode.InternalServerError) else respond(text)
        })
        val searches get() = asked.count { it.url.encodedPath.startsWith("/3/search/") }
    }

    private fun titles(tmdb: Tmdb, patience: Duration = 5.seconds, line: Int = 6) = Titles(tmdb.outbound, KEY, patience, line)

    private fun api(titles: Titles?, limits: Limits = Limits(), test: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { api(Config(), SomeEvents(), limits, FixedClock(), titles = titles) { "127.0.0.1" } }
        test()
    }

    private fun flat(vararg names: String) = services(names.mapIndexed { i, name -> TmdbService(name, i) })

    // ---- What is found ----

    @Test
    fun moviesAndSeriesComeTogetherWithTheClosestNamesFirst() = runBlocking<Unit> {
        val tmdb = Tmdb()
        val page = titles(tmdb).find("  Cinderella ", 1)
        assertEquals(listOf("movie-150689", "movie-11224", "series-81732", "movie-5", "movie-921", "movie-8703"), page.items.map { it.id })
        assertEquals(listOf(2015, 1950, 2011, null, 2005, 1973), page.items.map { it.year })
        assertEquals(listOf(421, 1, 18), listOf(page.total, page.page, page.pages))
        assertEquals("https://www.themoviedb.org/tv/81732/watch?locale=CA", page.items[2].link)
        val query = tmdb.asked.first().url.parameters
        assertEquals(listOf("Cinderella", "en-CA", "false", "1"), listOf("query", "language", "include_adult", "page").map { query[it] })
    }

    @Test
    fun titlesKnowTheirShelfAndTheirPoster() = runBlocking<Unit> {
        val items = titles(Tmdb()).find("cinderella", 1).items.associateBy { it.id }
        assertEquals(listOf("Drama", "Fantasy", "Romance"), items.getValue("movie-150689").genres)
        assertEquals("j91LJmcWo16CArFOoapsz84bwxb.jpg", items.getValue("movie-150689").poster)
        assertEquals(listOf("Fantasy"), items.getValue("series-81732").genres)
        assertNull(items.getValue("series-81732").poster)
        assertEquals(emptyList(), items.getValue("movie-5").genres)
    }

    @Test
    fun aStoryHasItsWordsAndTheRealTrailerFirst() = runBlocking<Unit> {
        fun video(key: String, type: String, name: String = "", official: Boolean = true, site: String = "YouTube", day: String = "2014-01-01") =
            "{\"key\":\"$key\",\"site\":\"$site\",\"type\":\"$type\",\"name\":\"$name\",\"official\":$official,\"published_at\":\"$day\"}"
        val videos = listOf(
            video("teaser00001", "Teaser"), video("vimeo000001", "Trailer", site = "Vimeo"), video("redband0001", "Trailer", name = "Official Red Band Trailer"),
            video("anniversary", "Trailer", day = "2025-01-01"), video("thetrailer1", "Trailer"), video("fanmade0001", "Trailer", official = false),
            video("behindscene", "Featurette"), video("x\\\"><script>", "Trailer"),
        )
        val tmdb = Tmdb(offers = { "{\"overview\":\" A hotel\\nand its concierge. \",\"videos\":{\"results\":[${videos.joinToString(",")}]}}" })
        val titles = titles(tmdb)
        assertEquals(TitleStory("A hotel and its concierge.", listOf("thetrailer1", "anniversary", "fanmade0001")), titles.story("movie-120467"))
        titles.story("movie-120467")
        assertEquals("/3/movie/120467", tmdb.asked.single().url.encodedPath)
        titles.story("series-7")
        assertEquals("/3/tv/7", tmdb.asked.last().url.encodedPath)
        assertEquals(TitleStory(), titles(Tmdb(offers = { "{\"overview\":\"\"}" })).story("movie-1"))
    }

    @Test
    fun onlyARealIdIsAskedFor() {
        val tmdb = Tmdb(offers = { if ("404" in it) null else "{\"overview\":\"Words.\"}" })
        api(titles(tmdb)) {
            assertEquals(TitleStory("Words."), Api.json.decodeFromString(client.get("${Api.STORY}/movie-1").bodyAsText()))
            for (bad in listOf("movie-", "person-1", "movie-1x", "movie-1%2F..%2F2", "movie-12345678901")) assertEquals(HttpStatusCode.NotFound, client.get("${Api.STORY}/$bad").status, bad)
            val failed = client.get("${Api.STORY}/movie-404")
            assertEquals(HttpStatusCode.BadGateway, failed.status)
            assertFalse(KEY in failed.bodyAsText())
        }
        assertEquals(2, tmdb.asked.size)
        api(null) { assertEquals(HttpStatusCode.ServiceUnavailable, client.get("${Api.STORY}/movie-1").status) }
    }

    @Test
    fun onlyCanadaCounts() = runBlocking<Unit> {
        val tmdb = Tmdb(offers = { path ->
            when (path) {
                "/3/movie/150689/watch/providers" -> """{"results":{"US":{"flatrate":[{"provider_name":"Hulu"}]},"CA":{"link":"x","flatrate":[{"provider_name":"Disney Plus","display_priority":1}],"rent":[{"provider_name":"Apple TV Store"}]}}}"""
                "/3/movie/11224/watch/providers" -> """{"results":{"US":{"flatrate":[{"provider_name":"Hulu"}]}}}"""
                else -> null
            }
        })
        val items = titles(tmdb).find("cinderella", 1).items.associateBy { it.id }
        assertEquals(Offers(stream = listOf(Offer("Disney+")), rent = listOf(Offer("Apple TV Store"))), items.getValue("movie-150689").offers)
        // Nowhere in Canada, and not known, are different things.
        assertEquals(true, items.getValue("movie-11224").offers?.none)
        assertNull(items.getValue("series-81732").offers)
    }

    @Test
    fun aServiceIsNamedOnce() {
        // What TMDB really says about "A Discovery of Witches" in Canada.
        assertEquals(
            listOf(Offer("AMC+"), Offer("Sundance Now", listOf("Amazon", "Apple TV")), Offer("Shudder", listOf("Amazon", "Apple TV"))),
            flat("Sundance Now Amazon Channel", "Shudder Amazon Channel", "AMC+ Amazon Channel", "AMC+", "AMC Plus Apple TV channel", "Sundance Now Apple TV channel", "Shudder Apple TV channel"),
        )
        assertEquals(listOf(Offer("Netflix"), Offer("Prime Video"), Offer("Paramount+")), flat("Netflix", "Netflix Standard with Ads", "Netflix Kids", "Amazon Prime Video", "Amazon Prime Video with Ads", "Paramount Plus Basic with Ads", "Paramount Plus Premium"))
        assertEquals(listOf("YouTube", "YouTube Premium"), flat("YouTube", "YouTube Premium").map { it.name })
        assertEquals(listOf(Offer("Apple TV"), Offer("Apple TV Store")), flat("Apple TV", "Apple TV Store", "Apple TV Amazon Channel"))
    }

    @Test
    fun repeatsComeFromMemoryButFailuresAreAskedAgain() = runBlocking<Unit> {
        var broken = true
        val tmdb = Tmdb(offers = { if (broken) null else """{"results":{}}""" })
        val titles = titles(tmdb)
        assertTrue(titles.find("cinderella", 1).items.all { it.offers == null })
        broken = false
        assertTrue(titles.find("CINDERELLA", 1).items.all { it.offers?.none == true })
        assertEquals(2, tmdb.searches)
        val before = tmdb.asked.size
        titles.find("cinderella", 1)
        assertEquals(before, tmdb.asked.size)
        titles.find("cinderella", 2)
        assertEquals("2", tmdb.asked.last { it.url.encodedPath.startsWith("/3/search/") }.url.parameters["page"])
    }

    @Test
    fun slowAnswersDoNotHoldUpTheOthers() = runBlocking<Unit> {
        val tmdb = Tmdb(offers = { path -> if ("150689" in path) delay(30.seconds); """{"results":{}}""" })
        val items = titles(tmdb, patience = 700.milliseconds).find("cinderella", 1).items
        assertEquals(listOf("movie-150689"), items.filter { it.offers == null }.map { it.id })
    }

    @Test
    fun aLongLineIsBusyInsteadOfSlow() = runBlocking<Unit> {
        val release = CompletableDeferred<Unit>()
        val tmdb = Tmdb(offers = { release.await(); """{"results":{}}""" })
        val titles = titles(tmdb, line = 1)
        val first = async { titles.find("cinderella", 1) }
        while (tmdb.asked.isEmpty()) yield()
        assertFailsWith<Busy> { titles.find("moana", 1) }
        release.complete(Unit)
        first.await()
        titles.find("moana", 1)
    }

    // ---- Secrets ----

    @Test
    fun neitherTheSearchNorTheKeyIsWrittenAnywhere() {
        val log = (LoggerFactory.getILoggerFactory() as LoggerContext).getLogger("ROOT")
        val heard = ListAppender<ILoggingEvent>().apply { start() }
        val level = log.level
        log.level = Level.DEBUG
        log.addAppender(heard)
        try {
            val tmdb = Tmdb(search = { throw IOException("Connect failed for ${it.url}") })
            val problem = assertFailsWith<FetchProblem> { runBlocking { titles(tmdb).find("Zqxv", 1) } }
            assertNull(problem.cause)
            assertFalse("Zqxv" in problem.message || KEY in problem.message)
            api(titles(tmdb)) {
                val answer = client.get("/v1/titles?q=Zqxv")
                assertEquals(HttpStatusCode.BadGateway, answer.status)
                assertFalse("Zqxv" in answer.bodyAsText() || KEY in answer.bodyAsText())
            }
            // Libraries may name the address. What reaches the log file goes through redact.
            val written = heard.list.toList().joinToString("\n") { redact("${it.formattedMessage} ${it.throwableProxy?.message}") }
            assertFalse("Zqxv" in written || KEY in written, written)
        } finally {
            log.detachAppender(heard)
            log.level = level
        }
    }

    @Test
    fun theKeyIsChecked() {
        assertNull(Config.from(emptyMap()).tmdbKey)
        assertEquals(KEY, Config.from(mapOf("TMDB_API_KEY" to " $KEY ")).tmdbKey)
        val problem = assertFailsWith<IllegalArgumentException> { Config.from(mapOf("TMDB_API_KEY" to "eyJhbGciOi.secret")) }
        assertFalse("secret" in problem.message.orEmpty())
    }

    // ---- The route ----

    @Test
    fun titlesAnswer() = api(titles(Tmdb())) {
        val answer = client.get("/v1/titles?q=cinderella")
        assertEquals(HttpStatusCode.OK, answer.status)
        assertEquals("no-store", answer.headers[HttpHeaders.CacheControl])
        assertEquals(6, Api.json.decodeFromString<TitlePage>(answer.bodyAsText()).items.size)
        for (bad in listOf("", "?q=", "?q=a", "?q=%2C%2C%2C", "?q=${"x".repeat(81)}", "?q=abc&page=0", "?q=abc&page=501", "?q=abc&page=x")) {
            assertEquals(HttpStatusCode.BadRequest, client.get("/v1/titles$bad").status, bad)
        }
    }

    @Test
    fun withoutAKeyTheSearchIsOff() = api(null) {
        assertEquals(HttpStatusCode.ServiceUnavailable, client.get("/v1/titles?q=cinderella").status)
    }

    @Test
    fun titlesHaveTheirOwnLimit() = api(titles(Tmdb()), Limits(titles = 2)) {
        suspend fun ask(visitor: String) = client.get("/v1/titles?q=cinderella") { header("CF-Connecting-IP", visitor) }
        repeat(2) { assertEquals(HttpStatusCode.OK, ask("203.0.113.5").status) }
        val refused = ask("203.0.113.5")
        assertEquals(HttpStatusCode.TooManyRequests, refused.status)
        assertTrue("10 minutes" in refused.bodyAsText())
        assertEquals(HttpStatusCode.OK, ask("203.0.113.6").status)
    }
}
