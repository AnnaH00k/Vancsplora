package tech.hookin.vancsplora.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.delay
import tech.hookin.vancsplora.model.Hunt

/** Searches that members ask the server for. There is one for everybody, so this may also show one from another phone. */
class Hunter(private val crew: Crew, private val now: () -> Instant = Clock.System::now) {
    /** Null until the server has answered. */
    var hunt by mutableStateOf<Hunt?>(null); private set
    /** When another search is possible, by the clock of this phone. */
    var again by mutableStateOf<Instant?>(null); private set
    var trouble by mutableStateOf<Reply.No?>(null); private set

    /** When the last search ended, if it found something and that is not long ago. Lists of events load again when it changes. */
    val news: Instant? get() = hunt?.takeIf { it.fresh.isNotEmpty() }?.finished?.takeIf { now() - it < 1.hours }
    /** Ids of what the last search found. */
    val fresh: Set<String> get() = if (news == null) emptySet() else hunt?.fresh.orEmpty().toSet()

    /** Follows a search that is running until it ends. With [start] it asks for one. */
    suspend fun follow(start: Boolean) {
        var asking = start
        var missed = 0
        while (true) {
            when (val reply = crew.hunt(asking)) {
                is Reply.Yes -> { missed = 0; trouble = null; hunt = reply.value; again = now() + reply.value.wait.seconds }
                is Reply.No -> {
                    // The server goes on searching while the phone is in a tunnel.
                    if (hunt?.running != true || ++missed > 5) { if (start) trouble = reply; hunt = hunt?.takeIf { !it.running }; return }
                }
            }
            asking = false
            if (hunt?.running != true) return
            delay(LOOK)
        }
    }

    private companion object { val LOOK = 1_500.milliseconds }
}
