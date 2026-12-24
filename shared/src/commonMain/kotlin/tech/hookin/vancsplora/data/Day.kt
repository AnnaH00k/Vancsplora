package tech.hookin.vancsplora.data

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.plus
import tech.hookin.vancsplora.VancouverTime
import tech.hookin.vancsplora.model.*

/** The minute on Vancouver's clock while the app is showing. Coming back to the app updates it at once. */
@Composable
fun currentMinute(): LocalDateTime {
    var now by remember { mutableStateOf(VancouverTime.now()) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = VancouverTime.now()
                delay((60 - now.second).seconds)
            }
        }
    }
    return now
}

/** Everything Today needs for its plans. [day] is null until the first plan is made. */
class DayState(private val saved: Saved) {
    var planner by mutableStateOf<DayPlanner?>(null); internal set
    val day: PlannedDay? get() = saved.day?.takeIf { planner != null }

    fun roll() { planner?.let { p -> day?.let { saved.keepDay(it.rolled(p, VancouverTime.now())) } } }
    fun begin(id: String) { day?.let { saved.keepDay(it.copy(begun = it.begun + id)) } }
    fun stop(id: String) { day?.let { saved.keepDay(it.copy(begun = it.begun - id)) } }

    /** With [done], [plan] goes into the logbook; without, it did not happen. */
    fun settle(plan: DayPlan, done: Done?) {
        done?.let(saved::enter)
        day?.let { saved.keepDay(it.settled(plan, happened = done != null)) }
    }
}

/** Plans the day with what is known, and looks at it again every minute and whenever something new arrives. */
@Composable
fun rememberDay(saved: Saved, live: Live, atlas: Atlas, now: LocalDateTime, weather: Answer<Weather>?, events: List<CityEvent>?): DayState {
    val state = remember(saved) { DayState(saved) }
    val catalogue = atlas.current()
    val hoods = Bundled.neighbourhoods.current()
    val origin = saved.origin
    // The first plan of a day waits a moment for the forecast, because rain would change it straight away.
    val patient by produceState(false, live) { delay(4.seconds); value = true }
    // Made together with [ready], so nothing is ever planned with less than what we say has arrived.
    val likes = saved.likes
    val lately = remember(saved.log, now.date) { doneLately(saved.log, now.date) }
    val planner = remember(catalogue, hoods, origin, weather, events, likes, lately) {
        if (catalogue == null || hoods == null) null else DayPlanner(
            catalogue.ideas, catalogue.trips, events.orEmpty(), weather?.value?.hours.orEmpty(), origin, likes, lately,
            areas = DISTRICTS + hoods.filter { it.city == "Vancouver" }.associate { it.name.lowercase() to it.point },
        )
    }
    SideEffect { state.planner = planner }
    val ready = patient || (weather != null && events != null)
    LaunchedEffect(planner, now, ready) {
        if (planner == null || !ready) return@LaunchedEffect
        val old = saved.day
        val next = withContext(Dispatchers.Default) { old.next(planner, now) }
        // Someone may have rolled the dice while this was being worked out.
        if (next != old && saved.day == old) saved.keepDay(next)
    }
    return state
}

/** An answer that has arrived. [value] is null when nobody answered and nothing was kept. */
class Asked<T>(val value: T?)

/**
 * Asks for something the server changes during the day: at once, then every [every] while the app shows, and when it
 * comes back after longer than that. Null until the first answer. A failed attempt never replaces a good answer.
 */
@Composable
fun <T> asked(vararg keys: Any?, every: Duration, ask: suspend () -> T?): State<Asked<T>?> {
    val owner = LocalLifecycleOwner.current
    return produceState<Asked<T>?>(null, owner, *keys) {
        var last: Instant? = null
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                last?.let { delay(every - (Clock.System.now() - it)) }
                val answer = ask()
                last = Clock.System.now()
                if (answer != null || value == null) value = Asked(answer)
            }
        }
    }
}

/** Every event we know: our own notes at once, joined by what the server lists for the next three months. */
class EventNews(val events: List<CityEvent>?, val live: Asked<Answer<List<CityEvent>>>?)

@Composable
fun rememberEvents(live: Live, today: LocalDate): EventNews {
    val bundled = Bundled.events.current()
    val searched = LocalMembers.current?.hunter?.news
    val listed by asked(live, today, searched, every = 1.hours) { live.events(today, today.plus(LIVE_DAYS, DateTimeUnit.DAY), searched) }
    // Off the drawing thread: a thousand names to compare take a while.
    val merged by produceState<EventNews?>(null, bundled, listed) {
        value = bundled?.let { ours -> EventNews(withContext(Dispatchers.Default) { mergeEvents(ours, listed?.value?.value.orEmpty()) }, listed) }
    }
    return merged ?: EventNews(null, null)
}

/** How far ahead to ask for live listings. Later events come from the app itself. */
const val LIVE_DAYS = 90
