package tech.hookin.vancsplora.data

import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tech.hookin.vancsplora.model.LiveEvent

/** Hears from the server as soon as something is new, for as long as the app is in front. What it is has to be asked for. */
class Line(private val crew: Crew, private val board: Pinboard) {
    /** Set from whichever thread the network runs on. */
    @Volatile
    private var stands = false

    /** Runs until it is cancelled or this phone is signed out. */
    suspend fun hold() = coroutineScope {
        // However many events come while something is being asked for, asking once more is enough.
        val lists = Channel<Unit>(Channel.CONFLATED)
        val people = Channel<Unit>(Channel.CONFLATED)
        fun everything() { lists.trySend(Unit); people.trySend(Unit) }
        launch { for (news in lists) board.sync() }
        launch { for (news in people) { crew.refresh(); crew.loadSeen() } }
        launch { askNowAndThen() }
        everything()
        var pause = SHORTEST
        while (true) {
            val since = TimeSource.Monotonic.markNow()
            val end = crew.listen { event ->
                // Whatever happened before the line stood was not heard.
                if (!stands) { stands = true; everything() }
                when (event) {
                    LiveEvent.LISTS -> lists.trySend(Unit)
                    LiveEvent.CREW -> people.trySend(Unit)
                }
            }
            stands = false
            if (end == Reply.SignedOut) break
            // The server ends every line after half an hour. But one that breaks right away is no better than none.
            if (since.elapsedNow() > 1.minutes) { pause = SHORTEST; continue }
            if (end == Reply.TooMany) pause = maxOf(pause, 1.minutes)
            delay(pause)
            pause = minOf(pause * 2, LONGEST)
        }
        coroutineContext.cancelChildren()
    }

    /** Without a line, someone who looks at a list still sees what the others do on it. */
    private suspend fun askNowAndThen() {
        var pause = POLL
        while (true) {
            delay(pause)
            pause = if (stands || !board.watched || board.sync() is Reply.Yes) POLL else minOf(pause * 2, 1.minutes)
        }
    }

    private companion object {
        val SHORTEST = 2.seconds
        val LONGEST = 2.minutes
        val POLL = 5.seconds
    }
}
