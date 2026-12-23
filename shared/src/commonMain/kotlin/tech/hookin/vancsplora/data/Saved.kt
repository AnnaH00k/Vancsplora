package tech.hookin.vancsplora.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.russhwolf.settings.Settings
import kotlinx.serialization.builtins.ListSerializer
import tech.hookin.vancsplora.model.Api
import tech.hookin.vancsplora.model.Geo
import tech.hookin.vancsplora.model.GeoPoint
import tech.hookin.vancsplora.model.Home
import tech.hookin.vancsplora.model.PlannedDay
import tech.hookin.vancsplora.model.Wish

/** What the reader keeps, where they live, and whether they have seen the intro. It stays on this device and is never sent anywhere. */
class Saved(private val settings: Settings = Settings()) {
    /** False until the intro tutorial is finished or skipped. */
    var introSeen by mutableStateOf(settings.getBoolean(INTRO, false)); private set
    var trips by mutableStateOf(read(TRIPS)); private set

    /** Null until someone chooses. Never sent anywhere: the server only ever gets [Api.snap] of it. */
    var home by mutableStateOf(readHome()); private set

    /** Where distances and trip times start: home, or downtown when none is set. */
    val origin: GeoPoint get() = home?.point ?: Geo.DOWNTOWN

    fun chooseHome(value: Home?) {
        home = value
        if (value == null) settings.remove(HOME) else settings.putString(HOME, Api.json.encodeToString(Home.serializer(), value))
    }

    /** What Today suggested last, so it stays the same all day. */
    var day by mutableStateOf(readDay()); private set

    fun keepDay(value: PlannedDay) {
        day = value
        try {
            settings.putString(DAY, Api.json.encodeToString(PlannedDay.serializer(), value))
        } catch (_: Throwable) {
            // Browsers cap storage. Then the day lasts as long as the page is open.
        }
    }

    private fun readDay(): PlannedDay? = settings.getStringOrNull(DAY)?.let {
        try { Api.json.decodeFromString(PlannedDay.serializer(), it) } catch (_: Exception) { null }
    }

    init {
        // Ticks from the old settling-in checklist, which is gone.
        settings.remove("steps.done")
    }

    /** Searches to repeat whenever something new arrives. */
    var wishes by mutableStateOf(readWishes()); private set

    /** Adds [wish], or replaces the one with the same id. */
    fun keepWish(wish: Wish) {
        if (wish in wishes) return
        wishes = if (wishes.any { it.id == wish.id }) wishes.map { if (it.id == wish.id) wish else it } else wishes + wish
        writeWishes()
    }

    fun dropWish(id: String) { wishes = wishes.filter { it.id != id }; writeWishes() }

    private fun writeWishes() = try {
        settings.putString(WISHES, Api.json.encodeToString(ListSerializer(Wish.serializer()), wishes))
    } catch (_: Throwable) {
        // Browsers cap storage. Then they last as long as the page is open.
    }

    private fun readWishes(): List<Wish> = settings.getStringOrNull(WISHES)?.let {
        try { Api.json.decodeFromString(ListSerializer(Wish.serializer()), it) } catch (_: Exception) { null }
    }.orEmpty()

    private fun readHome(): Home? = settings.getStringOrNull(HOME)?.let {
        try { Api.json.decodeFromString(Home.serializer(), it) } catch (_: Exception) { null }
    }

    fun finishIntro() { introSeen = true; settings.putBoolean(INTRO, true) }

    /** "How it works": shows the intro again. */
    fun replayIntro() { introSeen = false; settings.remove(INTRO) }

    fun toggleTrip(id: String) { trips = trips.toggled(id).also { write(TRIPS, it) } }

    private fun Set<String>.toggled(id: String) = if (id in this) this - id else this + id
    private fun read(key: String) = settings.getString(key, "").split(',').filter { it.isNotEmpty() }.toSet()
    private fun write(key: String, ids: Set<String>) = settings.putString(key, ids.joinToString(","))

    private companion object {
        const val INTRO = "intro.seen"
        const val TRIPS = "trips.saved"
        const val HOME = "home"
        const val DAY = "day"
        const val WISHES = "wishes"
    }
}
