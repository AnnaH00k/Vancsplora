package tech.hookin.vancsplora.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.russhwolf.settings.Settings
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.jsonArray
import tech.hookin.vancsplora.model.*

/** What the reader keeps, where they live, and whether they have seen the intro. It stays on this device and is never sent anywhere. */
class Saved(private val settings: Settings = Settings()) {
    /** False until the intro tutorial is finished or skipped. */
    var introSeen by mutableStateOf(settings.getBoolean(INTRO, false)); private set
    var trips by mutableStateOf(read(TRIPS)); private set

    /** Null until someone chooses. Never sent anywhere: the server only ever gets [Api.snap] of it. */
    var home by mutableStateOf(load(HOME, Home.serializer())); private set

    /** Where distances and trip times start: home, or downtown when none is set. */
    val origin: GeoPoint get() = home?.point ?: Geo.DOWNTOWN

    fun chooseHome(value: Home?) {
        home = value
        if (value == null) settings.remove(HOME) else settings.putString(HOME, Api.json.encodeToString(Home.serializer(), value))
    }

    /** What Today suggested last, so it stays the same all day. */
    var day by mutableStateOf(load(DAY, PlannedDay.serializer())); private set

    fun keepDay(value: PlannedDay) {
        day = value
        store(DAY, PlannedDay.serializer(), value)
    }

    init {
        // Ticks from the old settling-in checklist, which is gone.
        settings.remove("steps.done")
    }

    /** Searches to repeat whenever something new arrives. */
    var wishes by mutableStateOf(loadAll(WISHES, Wish.serializer())); private set

    /** Adds [wish], or replaces the one with the same id. */
    fun keepWish(wish: Wish) {
        if (wish in wishes) return
        wishes = if (wishes.any { it.id == wish.id }) wishes.map { if (it.id == wish.id) wish else it } else wishes + wish
        storeAll(WISHES, Wish.serializer(), wishes)
    }

    fun dropWish(id: String) { wishes = wishes.filter { it.id != id }; storeAll(WISHES, Wish.serializer(), wishes) }

    /** Ideas kept for later, by id. */
    var ideas by mutableStateOf(read(IDEAS)); private set
    fun toggleIdea(id: String) { ideas = ideas.toggled(id); write(IDEAS, ideas) }

    /** Whole day plans kept for later. Their times belong to the day they were made for. */
    var plans by mutableStateOf(loadAll(PLANS, DayPlan.serializer())); private set
    operator fun contains(plan: DayPlan): Boolean = plans.any { it.key == plan.key }
    fun togglePlan(plan: DayPlan) {
        plans = if (plan in this) plans.filter { it.key != plan.key } else plans + plan
        storeAll(PLANS, DayPlan.serializer(), plans)
    }

    /** What the reader likes doing. The day planner leans towards it. */
    var likes by mutableStateOf(loadAll(LIKES, Activity.serializer()).toSet()); private set
    fun toggleLike(activity: Activity) {
        likes = if (activity in likes) likes - activity else likes + activity
        storeAll(LIKES, Activity.serializer(), likes.toList())
    }

    /** What really happened, newest first. */
    var log by mutableStateOf(loadAll(LOG, Done.serializer())); private set
    fun enter(done: Done) { log = (log.filter { it.id != done.id } + done).sortedByDescending { it.date }; storeAll(LOG, Done.serializer(), log) }
    fun strike(id: String) { log = log.filter { it.id != id }; storeAll(LOG, Done.serializer(), log) }

    /** Places kept together. The favourites always come first. */
    var lists by mutableStateOf(loadAll(LISTS, PlaceList.serializer()).complete()); private set
    fun keepLists(value: List<PlaceList>) { if (value != lists) { lists = value; storeAll(LISTS, PlaceList.serializer(), value) } }

    private fun <T> store(key: String, type: KSerializer<T>, value: T) = put(key, Api.json.encodeToString(type, value))
    private fun <T> storeAll(key: String, type: KSerializer<T>, all: List<T>) = store(key, ListSerializer(type), all)

    private fun put(key: String, text: String) = try {
        settings.putString(key, text)
    } catch (_: Throwable) {
        // Browsers cap storage. Then it lasts as long as the page is open.
    }

    private fun <T> load(key: String, type: KSerializer<T>): T? = settings.getStringOrNull(key)?.let {
        try { Api.json.decodeFromString(type, it) } catch (_: Exception) { null }
    }

    /**
     * Entry by entry, so one that this version cannot read does not take the others with it. The text as it was is put
     * aside then, because the next change writes the list without that entry.
     */
    private fun <T> loadAll(key: String, type: KSerializer<T>): List<T> {
        val text = settings.getStringOrNull(key) ?: return emptyList()
        val parts = try { Api.json.parseToJsonElement(text).jsonArray } catch (_: Exception) { null }
        val read = parts.orEmpty().mapNotNull { try { Api.json.decodeFromJsonElement(type, it) } catch (_: Exception) { null } }
        if (read.size != parts?.size) put("$key.unread", text)
        return read
    }

    fun finishIntro() { introSeen = true; settings.putBoolean(INTRO, true) }

    /** "How it works": shows the intro again. */
    fun replayIntro() { introSeen = false; settings.remove(INTRO) }

    fun toggleTrip(id: String) { trips = trips.toggled(id); write(TRIPS, trips) }

    private fun Set<String>.toggled(id: String) = if (id in this) this - id else this + id
    private fun read(key: String) = settings.getString(key, "").split(',').filter { it.isNotEmpty() }.toSet()
    private fun write(key: String, ids: Set<String>) = put(key, ids.joinToString(","))

    private companion object {
        const val INTRO = "intro.seen"
        const val TRIPS = "trips.saved"
        const val HOME = "home"
        const val DAY = "day"
        const val WISHES = "wishes"
        const val IDEAS = "ideas.saved"
        const val PLANS = "plans.saved"
        const val LIKES = "activities.liked"
        const val LOG = "logbook"
        const val LISTS = "places.lists"
    }
}
