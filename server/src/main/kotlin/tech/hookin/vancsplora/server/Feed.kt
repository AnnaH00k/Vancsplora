package tech.hookin.vancsplora.server

import java.io.IOException
import java.nio.channels.UnresolvedAddressException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlin.coroutines.cancellation.CancellationException
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.inputStream
import kotlin.io.path.outputStream
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalTime
import kotlinx.datetime.atTime
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import org.slf4j.LoggerFactory
import tech.hookin.vancsplora.model.Api
import tech.hookin.vancsplora.model.FeedState

/** A good result and when we got it. Also the format of the saved copy. */
@Serializable
data class Kept<T>(val at: Instant, val value: T)

/**
 * One source of data. Holds the last good result in memory and in a file, and replaces it only with another good one.
 *
 * @param keepFor how old a result may get before we stop showing it
 * @param at clock times in Vancouver to refresh at, instead of [every]. One that was missed is caught up at once.
 * @param off why this feed is switched off, or null when it runs
 * @param onChange called with every new result before it is shown
 * @param load fetches a fresh result, or throws. It gets the old one to compare with.
 */
class Feed<T>(
    val name: String,
    type: KSerializer<T>,
    folder: Path,
    private val every: Duration,
    private val keepFor: Duration = Duration.INFINITE,
    private val at: List<LocalTime> = emptyList(),
    private val off: String? = null,
    private val clock: Clock = Clock.System,
    private val count: (T) -> Int = { 1 },
    private val onChange: (T) -> Unit = {},
    private val load: suspend (old: T?) -> T,
) {
    private val log = LoggerFactory.getLogger("feed.$name")
    private val file = folder.resolve("$name.json")
    private val format = Kept.serializer(type)

    @Volatile private var kept: Kept<T>? = null
    @Volatile private var problem: String? = null
    /** When the last attempt ended, good or bad. */
    @Volatile private var tried: Instant? = null

    val isOn: Boolean get() = off == null
    private val turn = Mutex()

    /** The last good result, unless it is too old to show. */
    fun current(): Kept<T>? = kept?.takeIf { age(it) <= keepFor }

    fun state(): FeedState {
        val now = current()
        return FeedState(now?.let { count(it.value) } ?: 0, now?.at, off ?: problem ?: "No data yet".takeIf { now == null })
    }

    /** True when switched off, or when there is data that is not much older than it should be. */
    fun healthy(): Boolean = off != null || current()?.let { age(it) <= every * 3 } == true

    /** Whether it has answered or failed since [moment], so that waiting any longer for it is no use. */
    fun settled(moment: Instant): Boolean = off != null || listOfNotNull(tried, kept?.at).any { it >= moment }

    /** Runs until cancelled. */
    suspend fun run() {
        if (off != null) {
            // A source we no longer use should not leave its data behind.
            withContext(Dispatchers.IO) { file.deleteIfExists() }
            return
        }
        restore()
        // A short wait, so that a server which keeps restarting does not hammer the source.
        delay(Random.nextLong(2_000, 8_000))
        var failures = 0
        while (true) {
            val wait = if (failures > 0) pause(failures) else kept?.let { due(it.at) - clock.now() } ?: Duration.ZERO
            delay(wait)
            failures = if (refresh()) 0 else failures + 1
            dropExpired()
        }
    }

    /** When the next refresh after [last] should run. */
    internal fun due(last: Instant): Instant {
        if (at.isEmpty()) return last + every
        val day = last.toLocalDateTime(VANCOUVER).date
        return (0..1).flatMap { offset -> at.map { day.plus(offset, DateTimeUnit.DAY).atTime(it).toInstant(VANCOUVER) } }.filter { it > last }.min()
    }

    /** One attempt. When it fails, returns false and keeps what we had. */
    suspend fun refresh(): Boolean = turn.withLock { attempt() }

    private suspend fun attempt(): Boolean = try {
        val fresh = Kept(clock.now(), load(current()?.value))
        onChange(fresh.value)
        kept = fresh
        problem = null
        save(fresh)
        log.info("Refreshed, {} items", count(fresh.value))
        true
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        problem = describe(e)
        // Only our own words and the kind of error. Messages from libraries can hold the address, and with it the key.
        log.warn("Refresh failed: {} ({})", problem, e.javaClass.simpleName)
        false
    } finally {
        tried = clock.now()
    }

    /** Puts the saved copy back after a restart. */
    suspend fun restore() = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext
        try {
            @OptIn(ExperimentalSerializationApi::class)
            val saved = file.inputStream().buffered().use { Api.json.decodeFromStream(format, it) }
            // A clock that was wrong when we saved must not stop refreshes for years.
            if (saved.at > clock.now() + 5.minutes) return@withContext
            onChange(saved.value)
            kept = saved
            dropExpired()
            log.info("Restored the copy from {}", saved.at)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            log.warn("The saved copy cannot be read ({})", e.javaClass.simpleName)
        }
    }

    private fun age(of: Kept<T>): Duration = clock.now() - of.at

    private fun dropExpired() {
        if (kept != null && current() == null) {
            kept = null
            file.deleteIfExists()
        }
    }

    /** Writes a new file and then swaps it in, so a power cut always leaves one whole file. */
    @OptIn(ExperimentalSerializationApi::class)
    private suspend fun save(fresh: Kept<T>) = withContext(Dispatchers.IO) {
        try {
            file.toAbsolutePath().parent.createDirectories()
            val next = file.resolveSibling("$name.json.new")
            next.outputStream().buffered().use { Api.json.encodeToStream(format, fresh, it) }
            Files.move(next, file, ATOMIC_MOVE, REPLACE_EXISTING)
        } catch (e: IOException) {
            log.warn("The copy could not be saved ({})", e.javaClass.simpleName)
        }
    }

    private fun describe(e: Exception): String = when {
        e is FetchProblem -> e.message
        // Broken JSON arrives as one of its subclasses.
        e is IllegalArgumentException -> "The source sent something unreadable"
        "Timeout" in e.javaClass.simpleName -> "The source took too long"
        e is IOException || e is UnresolvedAddressException -> "The source could not be reached"
        else -> "Unexpected error"
    }

    companion object {
        /** Waits 1, 2, 4 and so on minutes, up to an hour, with some chance so that many servers do not move in step. */
        internal fun pause(failures: Int): Duration =
            minOf(1.minutes * (1 shl (failures - 1).coerceIn(0, 6)), 60.minutes) * Random.nextDouble(0.8, 1.3)
    }
}
