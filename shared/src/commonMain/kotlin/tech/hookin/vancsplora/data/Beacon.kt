package tech.hookin.vancsplora.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.russhwolf.settings.Settings
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import tech.hookin.vancsplora.model.*

/** How this phone finds out where it is. Nothing here asks anybody or looks anywhere before [Beacon] says so. */
interface Compass {
    /** What someone allowed in the phone's own question. */
    enum class Leave { None, WhileOpen, Always }

    val leave: Leave
    /** False when the phone itself only tells the rough area. */
    val precise: Boolean

    /** The system's question. It answers for itself when it may not be shown again. */
    suspend fun ask(showing: Showing): Leave
    /** The same for while the app is closed. Only after [ask] got a yes. */
    suspend fun askAlways(): Leave
    /** Where someone can change their answers. */
    fun openSettings()

    /** Where the phone is now, and again when it has moved, as long as someone collects it. [Showing.About] asks for no more than the rough area. */
    fun follow(showing: Showing): Flow<GeoPoint>
    /** From now on the phone also says where it is while the app is closed. [Showing.Off] ends that. Safe to call again. */
    fun wake(showing: Showing)
    /** Has [Beacon.settle] called once there is a connection, also with the app closed, where the phone can do that. */
    fun whenConnected()
}

/**
 * Shows the crew where this member is, exactly as long as they want that. Nothing is sent before a yes, and nothing
 * after a stop, whether or not the server has heard of it yet.
 *
 * On the phone is only what was last sent, to tell whether someone has moved. Every position overwrites the one before.
 */
class Beacon(val crew: Crew, private val compass: Compass, private val settings: Settings = Settings(), private val clock: () -> Instant = { Clock.System.now() }) {
    enum class State {
        Unasked, Off,
        /** This phone tells. */
        Here,
        /** Another phone of the same member does. */
        Elsewhere,
    }

    private val one = Mutex()
    /** The end of a stop the server has not confirmed. It counts from the moment someone taps it. */
    private var stop by mutableStateOf(settings.getStringOrNull(STOP))
    /** Counts the stops, to notice one that comes while something is on its way. */
    private var stops = 0
    /** Not sent for lack of a connection. Only in memory. */
    private var missed: Missed? = null
    private class Missed(val point: GeoPoint, val at: Instant)

    /** Counts what the server took in. It tells the other phones about it, but not this one. */
    var told by mutableStateOf(0); private set

    var leave by mutableStateOf(compass.leave); private set
    var precise by mutableStateOf(compass.precise); private set

    val sharing: Sharing get() = crew.account?.sharing ?: Sharing()
    /** True while the server still has to hear of a stop, so that others may still see the last position. */
    val untold: Boolean get() = crew.joined && stop?.substringBefore(' ') == crew.session

    val state: State get() = when {
        crew.account == null || untold -> State.Off
        sharing.showing == null -> State.Unasked
        sharing.showing == Showing.Off -> State.Off
        sharing.fromHere -> State.Here
        else -> State.Elsewhere
    }

    /** What goes out from this phone. [Showing.Off] also when the phone does not allow it. */
    val sending: Showing get() = sharing.showing?.takeIf { state == State.Here && leave != Compass.Leave.None } ?: Showing.Off

    /** Someone wants to be seen from this phone. First the phone has to allow it, and only then does the server hear of it. */
    suspend fun start(showing: Showing): Reply<Account> {
        val before = stops
        look(compass.ask(showing))
        if (leave == Compass.Leave.None) {
            // They have been asked, and what came of it is that nothing is shown.
            if (state == State.Unasked) stop()
            return Reply.NoLeave
        }
        return one.withLock {
            // The words "yes" and "stop" can overtake each other while the system asks. The last one counts.
            if (stops != before) return@withLock Reply.Offline
            // Someone may have been hidden on another phone since this one last heard anything.
            crew.refresh().let { if (it is Reply.No) return@withLock it }
            if (stops != before) return@withLock Reply.Offline
            crew.share(Sharing(showing, sharing.hiddenFrom, fromHere = true)).also { if (it is Reply.Yes) { if (stops == before) forget(); arrange() } }
        }
    }

    /** Also the "no" to our question. Works without a connection: from here on nothing leaves this phone. */
    fun stop() {
        if (!crew.joined) return
        // A phone that is told by mistake to stop later on must not end what another one started in the meantime.
        val how = if (state == State.Elsewhere) EVERYWHERE else HERE
        stops++
        forget()
        stop = "${crew.session} $how"
        keep { settings.putString(STOP, stop!!) }
        compass.wake(Showing.Off)
        compass.whenConnected()
    }

    /**
     * How closely. When another phone tells, it goes on doing so, and this one need not know where it is. Nor does it to
     * show less: the server makes the last position rougher by itself, also when the phone no longer says where it is.
     */
    suspend fun change(showing: Showing): Reply<Account> =
        if (state == State.Elsewhere || state == State.Here && showing == Showing.About && sharing.showing == Showing.Exact) one.withLock { decide { it.copy(showing = showing) } }
        else start(showing)

    /** Who does not see it. */
    suspend fun hideFrom(members: Set<String>): Reply<Account> {
        val (more, less) = (members - sharing.hiddenFrom) to (sharing.hiddenFrom - members)
        return one.withLock { decide { it.copy(hiddenFrom = it.hiddenFrom - less + more) } }
    }

    /**
     * From any phone of the member, and whichever tells stays the one that tells. The server takes the whole of it, so
     * this starts from what holds now: an old account would undo a stop from another phone.
     */
    private suspend fun decide(next: (Sharing) -> Sharing): Reply<Account> {
        val now = when (val reply = crew.refresh()) { is Reply.Yes -> reply.value.sharing; is Reply.No -> return reply }
        val off = untold || now.showing == null || now.showing == Showing.Off
        return crew.share(next(now).let { if (off) it.copy(showing = Showing.Off, fromHere = false) else it }).also { arrange() }
    }

    private var answer by mutableStateOf(settings.getStringOrNull(ALWAYS))
    /**
     * What someone answered to being shown while the app is closed, null before that. It takes this yes and the phone's:
     * the phone may still have one from whoever was signed in before, and older Androids do not even ask.
     */
    val always: Boolean? get() = answer?.takeIf { it.substringBefore(' ') == crew.session }?.endsWith(YES)
    /** Whether the phone tells while the app is closed. */
    val awake: Boolean get() = always == true && leave == Compass.Leave.Always

    private fun answer(words: String) {
        answer = "${crew.session} $words"
        keep { settings.putString(ALWAYS, answer!!) }
    }

    fun notAlways() {
        answer(NO)
        arrange()
    }

    /** Also while the app is closed. */
    suspend fun allowAlways() {
        answer(YES)
        look(compass.askAlways())
        settle()
    }

    fun openSettings() {
        compass.openSettings()
        look()
    }

    private fun look(found: Compass.Leave = compass.leave) { leave = found; precise = compass.precise }

    /** Tells the server what it missed. Called on start, on coming to the front, now and then, and when the phone wakes the app. */
    suspend fun settle() = one.withLock {
        look()
        if (!crew.joined) { forget(); answer = null; settings.remove(ALWAYS); compass.wake(Showing.Off); return@withLock }
        tellStop()
        arrange()
        missed?.let { old ->
            // The server puts its own time on it. An old place would then count as this moment's, and someone who has just
            // landed as faster than any plane.
            val here = if (clock() - old.at < FRESH) old.point else sending.takeIf { it != Showing.Off }?.let { withTimeoutOrNull(10.seconds) { compass.follow(it).firstOrNull() } }
            here?.let { tell(it) }
        }
    }

    private suspend fun tellStop() {
        if (!untold) return
        val before = stops
        if (stop?.substringAfter(' ') == HERE) {
            val now = when (val reply = crew.refresh()) { is Reply.Yes -> reply.value.sharing; is Reply.No -> return }
            if (now.showing == Showing.Off || now.showing != null && !now.fromHere) { if (stops == before) forget(); return }
        }
        if (crew.share(Sharing(Showing.Off, sharing.hiddenFrom)) is Reply.Yes && stops == before) forget()
    }

    private fun arrange() = compass.wake(if (awake) sending else Showing.Off)

    /** Says where this phone is for as long as the app is in front. */
    suspend fun follow(): Unit = snapshotFlow { sending }.collectLatest { showing -> if (showing != Showing.Off) compass.follow(showing).collect { report(it) } }

    /** The phone woke the app without a screen. [point] is where it is, if it said so. */
    suspend fun awake(point: GeoPoint? = null) {
        if (point != null) missed = null
        settle()
        val showing = sending
        if (showing == Showing.Off || !awake) return
        (point ?: withTimeoutOrNull(30.seconds) { compass.follow(showing).first() })?.let { report(it) }
    }

    /** The phone is at [point]. Most of the time there is nothing to tell. */
    suspend fun report(point: GeoPoint) = one.withLock { tell(point) }

    private suspend fun tell(point: GeoPoint) {
        missed = null
        val showing = sending
        if (showing == Showing.Off) return
        val now = clock()
        val last = last()
        // Measured from what was sent. For the rough area that is the middle of a square, so nobody flips to and fro on its edge.
        if (last != null && last.showing == showing && Geo.km(last.point, point) < (if (showing == Showing.Exact) 0.1 else 0.5) && now - last.at < STALE) return
        val place = if (showing == Showing.Exact) point else Api.snap(point)
        val before = stops
        when (crew.tell(Position(place))) {
            is Reply.Yes -> { this.told++; if (stops == before) remember(Last(showing, place, now)) }
            Reply.Offline, Reply.TooMany -> if (stops == before) missed = Missed(point, now)
            // It says no more than "not from here". Whether that is because of a stop or of another phone is in the account.
            Reply.NotFromHere -> { if (stops == before) forget(); crew.refresh(); arrange() }
            else -> {}
        }
    }

    // ---- What stays on the phone ----

    private class Last(val showing: Showing, val point: GeoPoint, val at: Instant)

    private fun last(): Last? = settings.getStringOrNull(LAST)?.split(' ')?.takeIf { it.size == 5 && it[0] == crew.session }?.let { (_, showing, lat, lon, at) ->
        try { Last(Showing.valueOf(showing), GeoPoint(lat.toDouble(), lon.toDouble()), Instant.fromEpochSeconds(at.toLong())) } catch (_: IllegalArgumentException) { null }
    }

    private fun remember(last: Last) = keep { settings.putString(LAST, "${crew.session} ${last.showing.name} ${last.point.lat} ${last.point.lon} ${last.at.epochSeconds}") }

    /** The last position and a stop that is done with. */
    private fun forget() {
        missed = null
        stop = null
        settings.remove(STOP)
        settings.remove(LAST)
    }

    private fun keep(write: () -> Unit) = try { write() } catch (_: Throwable) { }

    private companion object {
        const val STOP = "where.stop"
        const val LAST = "where.last"
        const val ALWAYS = "where.closed"
        const val YES = "yes"
        const val NO = "no"
        const val HERE = "here"
        const val EVERYWHERE = "everywhere"
        /** Someone who sits still is told again after this, so that friends see it is not old news. */
        val STALE = 4.hours
        /** For so long a position is still where the phone is. */
        val FRESH = 1.minutes
    }
}

/**
 * What also works without a screen, because the phone may wake the app in the background. There is one for the whole app:
 * two would not know what the other one does with the token.
 */
object Post {
    private var made: Beacon? = null
    fun beacon(compass: Compass): Beacon = made ?: Beacon(Crew(), compass).also { made = it }
}
