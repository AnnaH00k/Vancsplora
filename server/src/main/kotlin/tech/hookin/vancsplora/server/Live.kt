package tech.hookin.vancsplora.server

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import tech.hookin.vancsplora.model.LiveEvent

/** One phone that listens. It only remembers that there is news, not how often, so a slow phone costs nothing. */
class Line internal constructor(val member: String, val device: String) {
    internal val lists = AtomicBoolean()
    internal val crew = AtomicBoolean()
    /** Holds one signal at most, and giving it never waits. */
    internal val wake = Channel<Unit>(Channel.CONFLATED)
    internal val ended: CompletableJob = Job()
}

/**
 * The open lines of [tech.hookin.vancsplora.model.MemberApi.LIVE]. Nothing here waits for a phone: whoever has news
 * leaves a mark and goes on, and each line looks at its marks in its own time.
 *
 * @param pulse how often a quiet line shows that it still stands
 * @param longest after this a phone has to ask anew, and with that show that it is still signed in
 * @param pause between two [LiveEvent.CREW] on one line. Someone in a car moves all the time.
 */
class Live(private val pulse: Duration = 20.seconds, private val longest: Duration = 30.minutes, private val pause: Duration = 5.seconds, private val most: Int = MOST) {
    /** The oldest first. */
    private val lines = mutableListOf<Line>()
    private var stopped = false

    val open: Int get() = synchronized(this) { lines.size }

    /** Null when there are too many. A phone that asks again and again pushes out its own oldest line, never another's. */
    @Synchronized fun open(member: String, device: String): Line? {
        if (stopped) return null
        lines.filter { it.device == device }.dropLast(PER_DEVICE - 1).forEach(::end)
        if (lines.size >= most) return null
        return Line(member, device).also { lines += it }
    }

    @Synchronized fun end(line: Line) {
        lines.remove(line)
        line.ended.complete()
    }

    /** For phones that were signed out. */
    @Synchronized fun end(devices: Collection<String>) = lines.filter { it.device in devices }.forEach(::end)

    /** Before the server stops, or it would wait for the phones. */
    @Synchronized fun stop() {
        stopped = true
        lines.toList().forEach(::end)
    }

    /** [except] is the phone that made the change and knows about it. */
    @Synchronized fun tell(event: String, members: Collection<String>, except: String? = null) {
        for (line in lines) if (line.member in members && line.device != except) {
            (if (event == LiveEvent.LISTS) line.lists else line.crew).set(true)
            line.wake.trySend(Unit)
        }
    }

    /** Writes to one phone until [line] ends or gets too old, also when [write] hangs because the phone does not read. */
    suspend fun talk(line: Line, write: suspend (String) -> Unit) = coroutineScope {
        val talking = launch { talkOn(line, write) }
        val ending = line.ended.invokeOnCompletion { talking.cancel() }
        talking.join()
        ending.dispose()
    }

    private suspend fun talkOn(line: Line, write: suspend (String) -> Unit) {
        val start = TimeSource.Monotonic.markNow()
        var wrote = start
        var crewTold: TimeMark? = null
        // Right away, or the phone would not know for a while whether it got through.
        write(COMMENT)
        while (start.elapsedNow() < longest) {
            val crewIn = if (line.crew.get()) crewTold?.let { pause - it.elapsedNow() } ?: Duration.ZERO else Duration.INFINITE
            val wait = minOf(crewIn, pulse - wrote.elapsedNow(), longest - start.elapsedNow())
            if (wait > Duration.ZERO && !line.lists.get()) withTimeoutOrNull(wait) { line.wake.receive() }
            val news = buildString {
                if (line.lists.getAndSet(false)) append(event(LiveEvent.LISTS))
                if ((crewTold?.elapsedNow() ?: Duration.INFINITE) >= pause && line.crew.getAndSet(false)) {
                    append(event(LiveEvent.CREW))
                    crewTold = TimeSource.Monotonic.markNow()
                }
                if (isEmpty() && wrote.elapsedNow() >= pulse) append(COMMENT)
            }
            if (news.isEmpty()) continue
            write(news)
            wrote = TimeSource.Monotonic.markNow()
        }
    }

    private fun event(name: String) = "event: $name\ndata: {}\n\n"

    companion object {
        const val PER_DEVICE = 2
        /** Far more than a family needs, and each costs only a few kilobytes. */
        const val MOST = 60
        private const val COMMENT = ":\n\n"
    }
}
