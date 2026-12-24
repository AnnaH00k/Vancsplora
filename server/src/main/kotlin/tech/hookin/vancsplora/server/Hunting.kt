package tech.hookin.vancsplora.server

import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import tech.hookin.vancsplora.model.Hunt

/**
 * Asks every source of events right now, because a member wants to. There is one search at a time for everybody, and then
 * none for [PAUSE]: the sites let us read them, and would stop doing so if we came all the time.
 *
 * @param sources each asks one source and says whether it answered
 * @param ids the ids of all events we have at this moment
 */
class Hunting(private val sources: List<suspend () -> Boolean>, private val ids: () -> Set<String>, private val scope: CoroutineScope, private val clock: Clock = Clock.System) {
    private val log = LoggerFactory.getLogger("vancsplora.hunting")
    private val done = AtomicInteger()
    private val failed = AtomicInteger()
    private var running = false
    private var finished: Instant? = null
    private var fresh = emptyList<String>()

    @Synchronized fun state(): Hunt =
        if (running) Hunt(true, done.get(), sources.size) else Hunt(
            false, if (finished == null) 0 else sources.size, sources.size, failed.get(), finished, fresh,
            finished?.let { (it + PAUSE - clock.now()).inWholeSeconds.toInt() }?.takeIf { it > 0 } ?: 0,
        )

    /** Joins the search that is running, and does nothing during the pause. The answer says which it was. */
    @Synchronized fun start(): Hunt {
        if (running || state().wait > 0) return state()
        running = true
        done.set(0)
        failed.set(0)
        scope.launch {
            var found = emptyList<String>()
            try {
                val before = ids()
                withTimeoutOrNull(LONGEST) {
                    coroutineScope { sources.forEach { ask -> launch { if (!ask()) failed.incrementAndGet(); done.incrementAndGet() } } }
                } ?: failed.addAndGet(sources.size - done.get())
                found = (ids() - before).take(Hunt.MAX_FRESH)
                log.info("Searched on request, {} new events, {} sources failed", found.size, failed.get())
            } finally {
                finish(found)
            }
        }
        return state()
    }

    @Synchronized private fun finish(found: List<String>) {
        running = false
        finished = clock.now()
        fresh = found
    }

    companion object {
        val PAUSE = 30.minutes
        private val LONGEST = 4.minutes
    }
}
