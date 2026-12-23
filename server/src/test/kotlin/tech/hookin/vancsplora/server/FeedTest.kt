package tech.hookin.vancsplora.server

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPOutputStream
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.serializer
import org.slf4j.LoggerFactory
import tech.hookin.vancsplora.model.Api
import tech.hookin.vancsplora.model.Health

class FeedTest {
    private val folder: Path = Files.createTempDirectory("feeds")
    private val clock = FixedClock()

    @AfterTest
    fun tidy() {
        folder.toFile().deleteRecursively()
    }

    private fun feed(load: suspend (Int?) -> Int) =
        Feed("number", Int.serializer(), folder, every = 1.hours, keepFor = 2.days, clock = clock, load = load)

    @Test
    fun aFailureKeepsTheOldResultAndSaysSo() = runBlocking {
        var answer: () -> Int = { 7 }
        val feed = feed { answer() }
        assertEquals("No data yet", feed.state().problem)
        assertTrue(feed.refresh())
        answer = { throw IOException("https://example.com/?apikey=secret") }
        clock.now += 1.hours
        assertFalse(feed.refresh())
        assertEquals(7, feed.current()?.value)
        assertEquals(NOW, feed.state().updated)
        assertEquals("The source could not be reached", feed.state().problem)
        assertTrue(feed.healthy())
        clock.now += 3.hours
        assertFalse(feed.healthy())
        answer = { 8 }
        assertTrue(feed.refresh())
        assertNull(feed.state().problem)
    }

    @Test
    fun theSavedCopySurvivesARestart() = runBlocking {
        feed { 7 }.refresh()
        assertEquals(listOf("number.json"), folder.listDirectoryEntries().map { "${it.fileName}" })
        val next = feed { throw FetchProblem("down") }
        next.restore()
        assertEquals(7, next.current()?.value)
        assertFalse(next.refresh())
        assertEquals(7, next.current()?.value)
    }

    @Test
    fun oldOrBrokenCopiesAreNotShown() = runBlocking {
        feed { 7 }.refresh()
        clock.now += 3.days
        val late = feed { 8 }
        late.restore()
        assertNull(late.current())
        assertFalse(folder.resolve("number.json").exists())

        folder.resolve("number.json").writeText("{\"at\":")
        val broken = feed { 8 }
        broken.restore()
        assertNull(broken.current())
        // Saved while the clock was years ahead.
        folder.resolve("number.json").writeText("""{"at":"2040-01-01T00:00:00Z","value":1}""")
        broken.restore()
        assertNull(broken.current())
    }

    @Test
    fun aFeedThatIsOffLeavesNothingBehind() = runBlocking {
        feed { 7 }.refresh()
        val off = Feed("number", Int.serializer(), folder, every = 1.hours, off = "Off", clock = clock) { error("never") }
        off.run()
        assertFalse(folder.resolve("number.json").exists())
        assertTrue(off.healthy())
    }

    @Test
    fun waitsGrowButNotForever() {
        assertTrue(Feed.pause(1) in 48.seconds..78.seconds)
        assertTrue(Feed.pause(4) in 6.4.minutes..10.4.minutes)
        assertTrue(Feed.pause(50) in 48.minutes..78.minutes)
    }

    // ---- The way out ----

    private fun outbound(answer: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) = Outbound(MockEngine { answer(it) })

    private suspend fun Outbound.text(host: String = Outbound.OPEN_METEO, max: Long = 1_000) =
        fetch(host, "/v1/forecast", mapOf("a" to "b c"), maxBytes = max) { it.readBytes().decodeToString() }

    @Test
    fun onlyKnownHostsOverHttps() = runBlocking {
        var asked: HttpRequestData? = null
        val out = outbound { asked = it; respond("fine") }
        assertEquals("fine", out.text())
        assertEquals("https://api.open-meteo.com/v1/forecast?a=b+c", "${asked?.url}".replace("%20", "+"))
        assertEquals(Outbound.USER_AGENT, asked?.headers?.get(HttpHeaders.UserAgent))
        assertFailsWith<FetchProblem> { out.text(host = "192.168.1.1") }
        Unit
    }

    @Test
    fun redirectsAreNotFollowed() = runBlocking {
        var calls = 0
        val out = outbound { calls++; respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://192.168.1.1/")) }
        assertEquals("The source answered 302", assertFailsWith<FetchProblem> { out.text() }.message)
        assertEquals(1, calls)
    }

    @Test
    fun hugeAnswersAreCutOffAlsoWhenZipped() = runBlocking {
        val big = ByteArray(100_000)
        val zipped = ByteArrayOutputStream().also { bytes -> GZIPOutputStream(bytes).use { it.write(big) } }.toByteArray()
        assertTrue(zipped.size < 1_000)
        assertFailsWith<FetchProblem> { outbound { respond(big) }.text() }
        assertFailsWith<FetchProblem> { outbound { respond(zipped, headers = headersOf(HttpHeaders.ContentEncoding, "gzip")) }.text() }
        assertEquals(100_000, outbound { respond(zipped, headers = headersOf(HttpHeaders.ContentEncoding, "gzip")) }.text(max = 100_000).length)
    }

    // ---- The key ----

    @Test
    fun theKeyNeverLeaks() = runBlocking {
        val key = "SECRETKEY123"
        val log = ListAppender<ILoggingEvent>().apply { start() }
        val root = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
        root.addAppender(log)
        try {
            var answer: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { respond(sample("ticketmaster.json")) }
            var asked = ""
            val feeds = Feeds(Config(dataDir = folder, ticketmasterKey = key), outbound { asked = "${it.url}"; answer(it) }, clock)
            assertTrue(feeds.events.refresh())
            // The test only means something if the key was really sent.
            assertTrue(key in asked)
            assertTrue(feeds.events().isNotEmpty())
            answer = { respond("Invalid ApiKey $key", HttpStatusCode.Unauthorized) }
            assertFalse(feeds.events.refresh())
            answer = { throw IOException("Cannot reach ${it.url}") }
            assertFalse(feeds.events.refresh())
            answer = { respond("<html>$key</html>") }
            assertFalse(feeds.events.refresh())
            val shown = Api.json.encodeToString(Health.serializer(), feeds.health()) + feeds.events()
            val saved = folder.listDirectoryEntries().joinToString { it.readText() }
            val logged = log.list.joinToString { "${it.formattedMessage} ${it.throwableProxy?.message}" }
            assertTrue("Refresh failed" in logged)
            for ((where, text) in mapOf("health" to shown, "files" to saved, "log" to logged)) assertFalse(key in text, where)
        } finally {
            root.detachAppender(log)
        }
    }

    @Test
    fun withoutAKeyEventsAreOffAndHealthy() {
        val feeds = Feeds(Config(dataDir = folder), outbound { error("must not be called") }, clock)
        assertEquals(emptyList(), feeds.events())
        assertNotNull(feeds.health().feeds.getValue("events").problem)
        assertTrue(feeds.events.healthy())
    }

    @Test
    fun hiddenEventsDisappear() = runBlocking {
        val feeds = Feeds(
            Config(dataDir = folder, ticketmasterKey = "k", hiddenEvents = setOf("G5vYZ9concert")),
            outbound { respond(sample("ticketmaster.json")) }, clock,
        )
        feeds.events.refresh()
        assertTrue(feeds.events().isNotEmpty())
        assertTrue(feeds.events().none { "concert" in it.id })
        // Ids change when an event moves, so its address works too.
        val one = feeds.events().first()
        assertTrue(tidyEvents(listOf(one), emptySet()).isNotEmpty())
        assertTrue(tidyEvents(listOf(one, one.copy(id = "moved", startTime = "23:00")), setOf(one.url)).isEmpty())
    }
}

internal fun sample(name: String): String =
    checkNotNull(FeedTest::class.java.getResourceAsStream("/samples/$name")) { name }.use { it.readBytes().decodeToString() }
