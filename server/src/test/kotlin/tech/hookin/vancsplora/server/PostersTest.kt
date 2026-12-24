package tech.hookin.vancsplora.server

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.request.head
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.test.*
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking

class PostersTest {
    private val folder: Path = Files.createTempDirectory("posters")
    private val asked: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1, 2, 3)
    private var picture = jpeg
    private var status = HttpStatusCode.OK
    private val clock = object : Clock {
        var at = Instant.parse("2027-01-13T20:00:00Z")
        override fun now() = at
    }
    private val out = Outbound(MockEngine { asked += "${it.url.host}${it.url.encodedPath}"; respond(picture, status) })
    private fun posters(most: Int = 3_000) = Posters(out, folder.resolve("posters"), most, clock)

    @AfterTest fun clean() { folder.toFile().deleteRecursively() }

    private fun api(posters: Posters?, test: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { api(Config(), SomeEvents(), clock = FixedClock(), posters = posters) { "127.0.0.1" } }
        test()
    }

    @Test
    fun aPosterIsFetchedOnce() = runBlocking<Unit> {
        val posters = posters()
        List(5) { async { posters.get("abcdefgh1.jpg") } }.awaitAll().forEach { assertContentEquals(jpeg, it) }
        assertContentEquals(jpeg, posters().get("abcdefgh1.jpg"))
        assertEquals(listOf("image.tmdb.org/t/p/w342/abcdefgh1.jpg"), asked)
        clock.at += 91.days
        posters.get("abcdefgh1.jpg")
        assertEquals(2, asked.size)
    }

    @Test
    fun onlyPicturesComeThrough() = runBlocking<Unit> {
        picture = "<html>".encodeToByteArray()
        assertFailsWith<FetchProblem> { posters().get("abcdefgh1.jpg") }
        picture = jpeg + ByteArray(Posters.MAX_BYTES.toInt())
        assertFailsWith<FetchProblem> { posters().get("abcdefgh1.jpg") }
        assertFalse(folder.resolve("posters/abcdefgh1.jpg").exists())
        status = HttpStatusCode.NotFound
        assertNull(posters().get("abcdefgh1.jpg"))
        assertFailsWith<IllegalArgumentException> { posters().get("../secret.jpg") }
    }

    @Test
    fun theOldestMakeRoom() = runBlocking<Unit> {
        val posters = posters(most = 3)
        for (i in 1..5) { clock.at += 1.days; posters.get("abcdefgh$i.jpg") }
        assertEquals(listOf("abcdefgh3.jpg", "abcdefgh4.jpg", "abcdefgh5.jpg"), folder.resolve("posters").listDirectoryEntries().map { "${it.fileName}" }.sorted())
    }

    @Test
    fun theRouteAnswers() = api(posters()) {
        val answer = client.get("/v1/poster/abcdefgh1.jpg")
        assertEquals("image/jpeg", answer.headers[HttpHeaders.ContentType])
        assertTrue("immutable" in answer.headers[HttpHeaders.CacheControl].orEmpty())
        assertContentEquals(jpeg, answer.bodyAsBytes())
        assertEquals("6", client.head("/v1/poster/abcdefgh1.jpg").headers[HttpHeaders.ContentLength])
        for (bad in listOf("abc.jpg", "abcdefgh1.png", "..%2F..%2Fvancsplora.db", "abcdefgh%2Fx.jpg", "")) assertEquals(HttpStatusCode.NotFound, client.get("/v1/poster/$bad").status, bad)
        status = HttpStatusCode.InternalServerError
        val broken = client.get("/v1/poster/abcdefgh2.jpg")
        assertEquals(HttpStatusCode.BadGateway, broken.status)
        assertEquals("no-store", broken.headers[HttpHeaders.CacheControl])
    }

    @Test
    fun withoutAKeyThereAreNone() = api(null) { assertEquals(HttpStatusCode.ServiceUnavailable, client.get("/v1/poster/abcdefgh1.jpg").status) }
}
