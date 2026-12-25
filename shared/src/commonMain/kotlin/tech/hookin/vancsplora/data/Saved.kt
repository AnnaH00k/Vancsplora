package tech.hookin.vancsplora.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.russhwolf.settings.Settings
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.screens.MapKind
import tech.hookin.vancsplora.theme.Look

/**
 * What the reader keeps, where they live, and whether they have seen the intro. The screens know only this, with or
 * without an account. Without one it stays on this device and is never sent anywhere. For members [Keeper] keeps what
 * is in [kept] in step with their other phones; everything else, above all [home], stays here for them too.
 */
class Saved(private val settings: Settings = Settings()) {
    /** False until the intro tutorial is finished or skipped. */
    var introSeen by mutableStateOf(settings.getBoolean(INTRO, false)); private set
    var trips by mutableStateOf(read(TRIPS)); private set

    /** Null until someone chooses. It never leaves this device: the server only ever gets [Api.snap] of it. */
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

    /** The reader's own video store, in the order things were put there. */
    var films by mutableStateOf(loadAll(FILMS, Film.serializer())); private set
    /** Puts [film] on the shelf, or takes over what changed on it. */
    fun keepFilm(film: Film) {
        films = if (films.any { it.id == film.id }) films.map { if (it.id == film.id) film else it } else films + film
        storeAll(FILMS, Film.serializer(), films)
    }
    fun dropFilm(id: String) { films = films.filter { it.id != id }; storeAll(FILMS, Film.serializer(), films) }

    /** Whether the star of this is filled. */
    fun keeps(kind: Stop.Kind, id: String): Boolean = when (kind) {
        Stop.Kind.Trip -> id in trips
        Stop.Kind.Idea -> id in ideas
        Stop.Kind.Event -> events.any { it.id == id }
    }

    /** Keeps or lets go of a thing to do. An event is kept whole, so keeping one needs its [event] listing. */
    fun toggle(kind: Stop.Kind, id: String, event: CityEvent? = null) {
        when (kind) {
            Stop.Kind.Trip -> toggleTrip(id)
            Stop.Kind.Idea -> toggleIdea(id)
            Stop.Kind.Event -> (event ?: events.find { it.id == id })?.let(::toggleEvent)
        }
    }

    /** Puts [place] among the favourites, or takes it out. */
    fun toggleFavourite(place: Place) = keepLists(lists.toggled(PlaceList.FAVOURITES, place))
    fun isFavourite(place: Place): Boolean = place in lists.first()

    /** Events kept for later, whole, because listings disappear. */
    var events by mutableStateOf(loadAll(EVENTS, CityEvent.serializer())); private set
    fun keeps(event: CityEvent): Boolean = events.any { it.id == event.id }
    fun toggleEvent(event: CityEvent) {
        events = if (keeps(event)) events.filter { it.id != event.id } else events + event
        storeAll(EVENTS, CityEvent.serializer(), events)
    }

    /** What the map shows. It belongs to this screen, so it is not kept in step with other phones. */
    var onMap by mutableStateOf(
        settings.getStringOrNull(ON_MAP)?.let { MapKind.chosen(it.split(' '), old = false) } ?: settings.getStringOrNull(ON_OLD_MAP)?.let { MapKind.chosen(it.split(' '), old = true) } ?: MapKind.FIRST,
    ); private set
    fun showOnMap(kinds: Set<MapKind>) { onMap = kinds; put(ON_MAP, kinds.joinToString(" ") { it.name }) }

    /** Light or dark. Each phone has its own, and it stays when everything is deleted: it says nothing about anyone. */
    var look by mutableStateOf(Look.entries.find { it.name == settings.getStringOrNull(LOOK) } ?: Look.System); private set
    fun chooseLook(value: Look) { look = value; put(LOOK, value.name) }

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

    /** Everything someone told the app about themselves or kept in it. For members it goes from their other phones too, except the home. */
    fun clear() {
        chooseHome(null)
        trips = emptySet(); write(TRIPS, trips)
        ideas = emptySet(); write(IDEAS, ideas)
        plans = emptyList(); storeAll(PLANS, DayPlan.serializer(), plans)
        likes = emptySet(); storeAll(LIKES, Activity.serializer(), emptyList())
        log = emptyList(); storeAll(LOG, Done.serializer(), log)
        wishes = emptyList(); storeAll(WISHES, Wish.serializer(), wishes)
        films = emptyList(); storeAll(FILMS, Film.serializer(), films)
        events = emptyList(); storeAll(EVENTS, CityEvent.serializer(), events)
        keepLists(emptyList<PlaceList>().complete())
        day = null; settings.remove(DAY)
        onMap = MapKind.FIRST; settings.remove(ON_MAP); settings.remove(ON_OLD_MAP)
        // Unreadable entries that were put aside are someone's too.
        settings.keys.filter { it.endsWith(UNREAD) }.forEach(settings::remove)
    }

    // ---- What phones of the same member share ----

    private val written = KeptKind.entries.associateWith { Written() }

    /** Everything to keep in step, each thing always written the same way. What nobody changed is not written again. */
    fun kept(): Map<KeptKey, JsonElement> = buildMap {
        putAll(written(KeptKind.Trip, trips) { it to YES })
        putAll(written(KeptKind.Idea, ideas) { it to YES })
        putAll(written(KeptKind.Plan, plans) { it.key to it.asKept() })
        putAll(written(KeptKind.Like, likes) { it.name to YES })
        putAll(written(KeptKind.Done, log) { it.id to it.asKept() })
        // The favourites are always there. Only when something is in them is there anything to tell.
        putAll(written(KeptKind.List, lists.filter { it.id != PlaceList.FAVOURITES || it.places.isNotEmpty() }) { it.id to it.asKept() })
        putAll(written(KeptKind.Wish, wishes) { it.id to it.asKept() })
        putAll(written(KeptKind.Film, films) { it.id to it.asKept() })
        putAll(written(KeptKind.Event, events) { it.id to it.asKept() })
    }

    private class Written { var of: Collection<Any?>? = null; var map: Map<KeptKey, JsonElement> = emptyMap() }

    private fun <T> written(kind: KeptKind, things: Collection<T>, write: (T) -> Pair<String, JsonElement>): Map<KeptKey, JsonElement> = written.getValue(kind).run {
        if (of != things) { map = things.associate { val (id, value) = write(it); KeptKey(kind, id) to value }; of = things }
        map
    }

    /** Takes over what another phone did. The [changes] have been through [readKept], and what is not among them stays as it is. */
    fun take(changes: List<Kept>) {
        val of = changes.groupBy { it.kind }
        of[KeptKind.Trip]?.let { trips = trips.with(it); write(TRIPS, trips) }
        of[KeptKind.Idea]?.let { ideas = ideas.with(it); write(IDEAS, ideas) }
        of[KeptKind.Like]?.let { changed ->
            likes = likes.map { it.name }.toSet().with(changed).mapNotNull { name -> Activity.entries.find { it.name == name } }.toSet()
            storeAll(LIKES, Activity.serializer(), likes.toList())
        }
        of[KeptKind.Plan]?.let { plans = plans.with(it, DayPlan.serializer(), { plan -> plan.key }); storeAll(PLANS, DayPlan.serializer(), plans) }
        of[KeptKind.Done]?.let { log = log.with(it, Done.serializer(), { done -> done.id }).sortedByDescending { done -> done.date }; storeAll(LOG, Done.serializer(), log) }
        of[KeptKind.List]?.let { lists = lists.with(it, PlaceList.serializer(), { list -> list.id }).complete(); storeAll(LISTS, PlaceList.serializer(), lists) }
        of[KeptKind.Film]?.let { films = films.with(it, Film.serializer(), { film -> film.id }); storeAll(FILMS, Film.serializer(), films) }
        of[KeptKind.Event]?.let { events = events.with(it, CityEvent.serializer(), { event -> event.id }); storeAll(EVENTS, CityEvent.serializer(), events) }
        of[KeptKind.Wish]?.let {
            // What was already shown for a wish is this phone's own business.
            wishes = wishes.with(it, Wish.serializer(), { wish -> wish.id }) { mine, theirs -> if (mine?.query == theirs.query) theirs.copy(seen = mine.seen) else theirs }
            storeAll(WISHES, Wish.serializer(), wishes)
        }
    }

    private fun Set<String>.with(changes: List<Kept>): Set<String> = changes.fold(this) { all, one -> if (one.value == null) all - one.id else all + one.id }

    /** What is there keeps its place, and new things come last. */
    private fun <T> List<T>.with(changes: List<Kept>, type: KSerializer<T>, id: (T) -> String, join: (T?, T) -> T = { _, theirs -> theirs }): List<T> {
        val all = associateByTo(LinkedHashMap(), id)
        changes.forEach { one -> one.value?.let { all[one.id] = join(all[one.id], Api.json.decodeFromJsonElement(type, it)) } ?: all.remove(one.id) }
        return all.values.toList()
    }

    /** Wishes used to be numbered on each phone, so number 1 of two phones would be taken for the same one. */
    fun nameWishes() {
        val next = wishes.map { if (NUMBERED.matches(it.id)) it.copy(id = wishId(it.query)) else it }.distinctBy { it.id }
        if (next != wishes) { wishes = next; storeAll(WISHES, Wish.serializer(), wishes) }
    }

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
        if (read.size != parts?.size) put(key + UNREAD, text)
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
        val NUMBERED = Regex("wish-\\d{1,9}")
        const val INTRO = "intro.seen"
        const val UNREAD = ".unread"
        const val TRIPS = "trips.saved"
        const val HOME = "home"
        const val DAY = "day"
        const val WISHES = "wishes"
        const val IDEAS = "ideas.saved"
        const val PLANS = "plans.saved"
        const val LIKES = "activities.liked"
        const val LOG = "logbook"
        const val LISTS = "places.lists"
        const val FILMS = "films"
        const val EVENTS = "events.saved"
        const val ON_MAP = "map.kinds.2"
        /** From before thrift shops, furniture, hardware and Irish pubs were kinds of their own. */
        const val ON_OLD_MAP = "map.kinds"
        /** look.js of the web version reads it too. */
        const val LOOK = "look"
    }
}
