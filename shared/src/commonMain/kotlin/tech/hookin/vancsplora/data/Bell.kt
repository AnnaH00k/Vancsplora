package tech.hookin.vancsplora.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.russhwolf.settings.Settings
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tech.hookin.vancsplora.Arrivals
import tech.hookin.vancsplora.Phone
import tech.hookin.vancsplora.model.PushTarget

/**
 * Whether this phone rings when there is news. Nobody is asked before they have done something that can bring news, and
 * whoever says no is never asked again: from then on it is a switch in the settings.
 */
class Bell(private val crew: Crew, private val phone: Phone, private val settings: Settings = Settings(), private val clock: () -> Instant = { Clock.System.now() }) {
    enum class State { Off, On, /** Wanted, but the phone's own settings do not let it through. */ Blocked }

    /** Null until someone has decided. */
    private var wanted by mutableStateOf(settings.getBooleanOrNull(WANTED))
    private var allowed by mutableStateOf(true)
    private val one = Mutex()
    /** When the server last heard the address, as long as the app is open. */
    private var toldAt: Instant? = null

    val state: State get() = if (wanted != true) State.Off else if (allowed) State.On else State.Blocked
    val possible: Boolean get() = phone.canNotify
    /** True while our own question is on the screen. */
    var asking by mutableStateOf(false); private set

    /** After something that can bring news. Does nothing when the question has been answered before. */
    fun offer() { if (possible && crew.joined && wanted == null) asking = true }

    /** Puts the question away without an answer. It comes back the next time there is a reason. */
    fun later() { asking = false }

    suspend fun turnOn() {
        want(true)
        allowed = phone.askForNotifications()
        settle()
    }

    suspend fun turnOff() {
        want(false)
        settle()
    }

    private fun want(value: Boolean) {
        asking = false
        wanted = value
        try { settings.putBoolean(WANTED, value) } catch (_: Throwable) { }
    }

    /**
     * Makes the server know this phone's address exactly as long as someone wants that. What fails now, for lack of a
     * connection, is done the next time this is called: on start, on coming to the front and when an address arrives.
     */
    suspend fun settle() = one.withLock {
        if (!possible) return@withLock
        if (wanted == true) allowed = phone.allowsNotifications()
        val on = crew.joined && state == State.On
        // The server forgets the address together with the device, so after signing out there is nothing to take back.
        val told = settings.getStringOrNull(TOLD)?.takeIf { it.startsWith("${crew.session} ") }?.substringAfter(' ')
        if (on) {
            phone.listen()
            val address = Arrivals.address.value ?: return@withLock
            // Said again at every start and once a day: the server drops an address that Apple or Google turned down, or
            // forgets it with an older copy of its database, and has no way to ask.
            val fresh = toldAt?.let { clock() - it < 1.days } == true
            if ((address != told || !fresh) && crew.tellAddress(PushTarget(phone.platform, address)) is Reply.Yes) { toldAt = clock(); remember("${crew.session} $address") }
        } else {
            if (told != null && crew.joined && crew.forgetAddress() !is Reply.Yes) return@withLock
            if (settings.hasKey(TOLD)) { phone.stopListening(); Arrivals.address.value = null; settings.remove(TOLD) }
        }
    }

    private fun remember(told: String) = try { settings.putString(TOLD, told) } catch (_: Throwable) { }

    private companion object {
        const val WANTED = "push.wanted"
        const val TOLD = "push.told"
    }
}
