package tech.hookin.vancsplora

import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeStringUtf8
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import tech.hookin.vancsplora.data.EventReader
import tech.hookin.vancsplora.data.Reply
import tech.hookin.vancsplora.model.MemberApi

class LineTest {
    private val stream = ":\n\nevent: lists\ndata: {}\n\n: still here\r\n\r\nevent:crew\r\rdata: x\n\nevent: caf\u00e9\nid: 7\n\nevent: \n\n"
    private val names = listOf("lists", "crew", "message", "caf\u00e9")

    @Test
    fun eventsAreFoundHoweverTheyAreCut() {
        val bytes = stream.encodeToByteArray()
        assertEquals(names, EventReader().read(bytes))
        for (size in 1..bytes.size) {
            val reader = EventReader()
            assertEquals(names, bytes.toList().chunked(size).flatMap { reader.read(it.toByteArray()) }, "in pieces of $size")
        }
        for (cut in 0..bytes.size) {
            val reader = EventReader()
            assertEquals(names, reader.read(bytes.copyOfRange(0, cut)) + reader.read(bytes.copyOfRange(cut, bytes.size)), "cut at $cut")
        }
    }

    @Test
    fun halfAnEventIsNone() {
        val reader = EventReader()
        assertEquals(emptyList(), reader.read("event: lists\ndata: {}\n".encodeToByteArray()))
        assertEquals(listOf("lists"), reader.read("\n".encodeToByteArray()))
        // A line without an end does not fill the memory, and what comes after it is read as usual.
        repeat(100) { reader.read(ByteArray(1_000) { 'x'.code.toByte() }) }
        assertEquals(listOf("crew"), reader.read("\n\nevent: crew\n\n".encodeToByteArray()))
    }

    private val server = FakeServer()
    private suspend fun joined() = TestPhone(server, TestClock()::now).also { it.join() }.crew
    private val stand = headersOf(HttpHeaders.ContentType, "text/event-stream")

    /** Real time: the network of the tests has a clock of its own. */
    private fun live(work: suspend CoroutineScope.() -> Unit) = runTest { withContext(Dispatchers.Default, work) }

    @Test
    fun whatArrivesIsHeardAtOnceAndSilenceEndsIt() = live {
        val crew = joined()
        val body = ByteChannel(autoFlush = true)
        server.line = { respond(body, HttpStatusCode.OK, stand) }
        val heard = mutableListOf<String>()
        launch {
            for (part in listOf(":\n\n", "event: li", "sts\ndata: {}\n\n", "event: crew\n\n")) { body.writeStringUtf8(part); body.flush(); delay(100.milliseconds) }
            // The line is still open here, and nothing more comes.
            assertEquals(listOf("lists", "crew"), heard)
        }
        assertEquals(Reply.Offline, crew.listen(silence = 1.seconds) { if (it != null) heard += it })
        assertEquals(listOf("lists", "crew"), heard)
        val asked = server.asked.last()
        assertTrue(asked.url.endsWith(MemberApi.LIVE) && "token" !in asked.url)
        assertEquals("Bearer secret-token-1", asked.auth)
    }

    @Test
    fun onlyARealStreamCounts() = live {
        val crew = joined()
        for ((status, headers) in listOf(HttpStatusCode.NotFound to stand, HttpStatusCode.OK to headersOf(HttpHeaders.ContentType, "text/html"), HttpStatusCode.Found to headersOf(HttpHeaders.Location, "http://elsewhere/"))) {
            server.line = { respond("event: lists\n\n", status, headers) }
            val before = server.asked.size
            assertEquals(Reply.Offline, crew.listen { fail("$status") })
            assertEquals(before + 1, server.asked.size)
        }
        assertTrue(crew.joined)
        server.line = { respond("", HttpStatusCode.Unauthorized) }
        assertEquals(Reply.SignedOut, crew.listen { fail() })
        assertFalse(crew.joined)
        assertTrue(crew.thrownOut)
    }
}
