package tech.hookin.vancsplora.server

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime
import kotlin.coroutines.cancellation.CancellationException
import kotlin.io.path.deleteIfExists
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaInstant
import kotlin.time.toKotlinInstant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import tech.hookin.vancsplora.model.Api

/**
 * The pictures on the front of movies and series, from TMDB like everything in [Titles]. They pass through here so that
 * no phone ever asks TMDB itself. Copies stay in [folder] for a while; six months would be allowed. A copy says that
 * someone looked at this movie at some time, and not who.
 */
class Posters(private val out: Outbound, private val folder: Path, /** How many copies are kept. Each has about 40 KB. */ private val most: Int = 3_000, private val clock: Clock = Clock.System) {
    private val gate = Semaphore(4)
    /** Whoever wants the same picture stands in the same line, so it is fetched once. */
    private val lines = List(16) { Mutex() }

    /** Null when there is no such picture. [name] has to look like [Api.POSTER_NAME]. Throws [FetchProblem]. */
    suspend fun get(name: String): ByteArray? {
        require(Api.POSTER_NAME.matches(name))
        return withContext(Dispatchers.IO) { kept(name) } ?: lines[name.hashCode().mod(lines.size)].withLock {
            // Someone else may have fetched it while this one stood in line.
            withContext(Dispatchers.IO) { kept(name) } ?: gate.withPermit { fetch(name) }?.also { withContext(Dispatchers.IO) { keep(name, it) } }
        }
    }

    private suspend fun fetch(name: String): ByteArray? {
        val picture = try {
            out.fetch(Outbound.TMDB_IMAGES, "/t/p/w342/$name", maxBytes = MAX_BYTES, limit = 6.seconds) { it.readBytes() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: FetchProblem) {
            if (e.status == 404) return null
            throw FetchProblem("The poster could not be fetched")
        } catch (_: Throwable) {
            throw FetchProblem("The poster could not be fetched")
        }
        // Whatever else they might send is not handed on.
        if (picture.size < 4 || JPEG.indices.any { picture[it] != JPEG[it] }) throw FetchProblem("The source sent something else")
        return picture
    }

    private fun kept(name: String): ByteArray? = try {
        folder.resolve(name).takeIf { Files.isRegularFile(it) && clock.now() - it.getLastModifiedTime().toInstant().toKotlinInstant() < KEEP }?.readBytes()
    } catch (_: IOException) {
        null
    }

    /** A full disk is no reason to show nothing. */
    @Synchronized
    private fun keep(name: String, picture: ByteArray) {
        try {
            Files.createDirectories(folder)
            val part = folder.resolve("$name.part")
            part.writeBytes(picture)
            Files.setLastModifiedTime(part, FileTime.from(clock.now().toJavaInstant()))
            Files.move(part, folder.resolve(name), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            val all = folder.listDirectoryEntries("*.jpg")
            // A few more than needed, so that this does not happen with every picture.
            if (all.size > most) all.sortedBy { it.getLastModifiedTime() }.take(all.size - most + most / 20).forEach { it.deleteIfExists() }
        } catch (_: IOException) {
        }
    }

    companion object {
        const val MAX_BYTES = 600_000L
        val KEEP = 90.days
        private val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
    }
}
