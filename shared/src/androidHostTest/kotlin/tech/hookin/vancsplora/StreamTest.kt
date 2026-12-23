package tech.hookin.vancsplora

import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import tech.hookin.vancsplora.data.Crew
import tech.hookin.vancsplora.data.Reply
import tech.hookin.vancsplora.model.*

/** The live line over a real connection, with the network code Android uses and the app's own time limits. */
class StreamTest {
    @Test
    fun eventsArriveWhileTheLineIsOpen() {
        val account = Api.json.encodeToString(Session.serializer(), Session("secret", Account(Member("m1", "Kim", MemberKind.Vancouverite))))
        val asked = mutableListOf<String>()
        ServerSocket(0).use { server ->
            thread(isDaemon = true) {
                while (true) {
                    val socket = try { server.accept() } catch (_: Exception) { break }
                    thread(isDaemon = true) {
                        val lines = socket.getInputStream().bufferedReader()
                        val head = generateSequence { lines.readLine()?.ifEmpty { null } }.toList()
                        synchronized(asked) { asked += head.first() }
                        val out = socket.getOutputStream()
                        fun say(text: String) { out.write(text.toByteArray()); out.flush() }
                        if (head.first().startsWith("POST")) {
                            // This server answers once per connection, so the next request must not come on this one.
                            say("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\nContent-Length: ${account.toByteArray().size}\r\n\r\n$account")
                            socket.close()
                        } else {
                            say("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n")
                            // Longer than OkHttp's own ten seconds of patience.
                            for ((wait, text) in listOf(0L to ":\n\n", 300L to "event: li", 300L to "sts\n\n", 10_500L to "event: crew\n\n")) {
                                Thread.sleep(wait)
                                say("${text.length.toString(16)}\r\n$text\r\n")
                            }
                            Thread.sleep(60_000)
                        }
                    }
                }
            }
            runBlocking {
                val crew = Crew(settings = MemorySettings(), vault = MemoryVault(), base = "http://127.0.0.1:${server.localPort}")
                assertIs<Reply.Yes<Account>>(crew.join(CODE, "Kim", Platform.Android, "Pixel"))
                val start = TimeSource.Monotonic.markNow()
                val heard = mutableListOf<Pair<String, Long>>()
                val both = CompletableDeferred<Unit>()
                val line = launch(Dispatchers.Default) { crew.listen { if (it != null) heard += it to start.elapsedNow().inWholeMilliseconds; if (heard.size == 2) both.complete(Unit) } }
                withTimeoutOrNull(20.seconds) { both.await() }
                line.cancel()
                assertEquals(listOf("lists", "crew"), heard.map { it.first })
                // Not all together at the end.
                assertTrue(heard[0].second.milliseconds < 4.seconds, "$heard")
                assertTrue(heard[1].second.milliseconds < 16.seconds, "$heard")
            }
        }
        assertTrue(asked.any { it.startsWith("GET ${MemberApi.LIVE} ") }, "$asked")
    }
}
