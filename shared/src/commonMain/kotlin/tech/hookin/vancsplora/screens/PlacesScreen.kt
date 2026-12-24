package tech.hookin.vancsplora.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.plus
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringArrayResource
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.VancouverTime
import tech.hookin.vancsplora.data.*
import tech.hookin.vancsplora.data.Town
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.*
import tech.hookin.vancsplora.ui.map.GeoBounds

val MapKind.label: StringResource
    get() = when (this) {
        MapKind.Groceries -> Res.string.map_groceries
        MapKind.Restaurants -> Res.string.map_restaurants
        MapKind.Cafes -> Res.string.map_cafes
        MapKind.Takeaway -> Res.string.map_takeaway
        MapKind.Bars -> Res.string.map_bars
        MapKind.IrishPubs -> Res.string.map_irish_pubs
        MapKind.SecondHand -> Res.string.map_second_hand
        MapKind.Furniture -> Res.string.map_furniture
        MapKind.Hardware -> Res.string.map_hardware
        MapKind.Pharmacies -> Res.string.map_pharmacies
        MapKind.Shops -> Res.string.map_shops
        MapKind.Pools -> Res.string.kind_pool
        MapKind.Rinks -> Res.string.kind_rink
        MapKind.Libraries -> Res.string.kind_library
        MapKind.Community -> Res.string.kind_community
    }

private const val TYPING_PAUSE = 350L
private const val OSM_CREDIT = "https://www.openstreetmap.org/copyright"

private enum class Progress { Idle, Loading, Away }

/** Live results for one combination of words and start point. A new combination gets a new one, so answers never mix. */
@Stable
private class LiveSearch(val text: String, val near: GeoPoint) {
    val wanted = wantsLive(text)
    var items by mutableStateOf(emptyList<Place>()); private set
    var progress by mutableStateOf(if (wanted) Progress.Loading else Progress.Idle); private set
    /** Goes up when the reader asks for more or tries again. */
    var step by mutableStateOf(0); private set
    private var total by mutableStateOf(0)
    val hasMore get() = items.size < total

    fun next() { progress = Progress.Loading; step++ }

    suspend fun load(live: Live) {
        if (!wanted) return
        val page = live.places(text, kind = null, city = null, offset = items.size, near = near)
        if (page == null) {
            progress = Progress.Away
        } else {
            items += page.items
            // An empty page means the end, whatever the total says.
            total = if (page.items.isEmpty()) items.size else page.total
            progress = Progress.Idle
        }
    }
}

/**
 * Places around the reader's home (or downtown), nearest first, on a street map and in a timetable-like list.
 * [onChangeHome] opens wherever home is set.
 */
@Composable
fun PlacesScreen(live: Live, saved: Saved, onChangeHome: () -> Unit, onCrew: () -> Unit) {
    val query = rememberTextFieldState()
    var openOnly by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    // Null is the whole map. Otherwise only what is on one of the reader's lists.
    var listId by rememberSaveable { mutableStateOf<String?>(null) }
    // Null is now.
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val mine = saved.lists.firstOrNull { it.id == listId }
    val text = query.text.trim().toString()
    val origin = saved.origin
    val town = Town.current()
    val now by produceState(VancouverTime.now()) {
        while (true) { delay(60_000); value = VancouverTime.now() }
    }

    // A time that has passed means now again.
    val ahead = chosen?.let(LocalDateTime::parse)?.takeIf { it > now }
    val moment = ahead ?: now

    val search = remember(text, origin) { LiveSearch(text, origin) }
    LaunchedEffect(search, search.step, mine == null) {
        // A list is on the device already.
        if (mine != null) return@LaunchedEffect
        if (search.step == 0) delay(TYPING_PAUSE)
        search.load(live)
    }

    // Kept places learn new opening hours whenever the map shows them.
    LaunchedEffect(search.items) { saved.keepLists(saved.lists.updated(Bundled.places.load() + search.items)) }

    // Looking through the whole town takes a moment, so what was found before stays until the next answer is there.
    var rows by remember(text, listId, origin) { mutableStateOf(ROWS) }
    val found by produceState<Findings?>(null, town, search.items, text, mine, saved.onMap, openOnly, moment, origin, rows) {
        val all = if (mine != null) mine.places.map(::Listing) else town ?: return@produceState
        value = withContext(Dispatchers.Default) { lookAround(if (mine != null) all else all.freshened(search.items), text, saved.onMap.takeIf { mine == null }, openOnly, moment, origin, rows) }
    }
    val pins = found?.pins.orEmpty()
    // Whatever someone picks on the map has its line in the list, also when it is not among the nearest.
    val shown = remember(found, selected, town) {
        val rows = found?.rows.orEmpty()
        if (selected == null || rows.any { it.place.id == selected } || pins.none { it.id == selected }) rows
        else (mine?.places?.find { it.id == selected } ?: search.items.find { it.id == selected } ?: town?.find { it.place.id == selected }?.place)
            ?.let { place -> listOf(Result(place, place.point?.let { Geo.km(origin, it) }, statusAt(Listing(place).hours, moment))) + rows } ?: rows
    }

    val reduce = LocalReduceMotion.current
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    var view by remember(origin) { mutableStateOf(MapView.around(origin)) }
    var glide by remember { mutableStateOf<Job?>(null) }

    fun showOnMap(point: GeoPoint) {
        if (view.contains(point, marginKm = view.radiusKm * 0.15)) return
        val from = view
        val to = MapView(point, from.radiusKm).clamped()
        glide?.cancel()
        if (reduce) { view = to; return }
        glide = scope.launch {
            Animatable(0f).animateTo(1f, tween(650, easing = FastOutSlowInEasing)) {
                view = MapView(GeoPoint(from.centre.lat + (to.centre.lat - from.centre.lat) * value, from.centre.lon + (to.centre.lon - from.centre.lon) * value), from.radiusKm)
            }
        }
    }

    fun showList(id: String?) {
        listId = id
        selected = null
        val points = saved.lists.firstOrNull { it.id == id }?.places.orEmpty().mapNotNull { it.point }
        GeoBounds.around(points + origin)?.takeIf { points.isNotEmpty() }?.let { box ->
            val tall = Geo.km(GeoPoint(box.south, box.west), GeoPoint(box.north, box.west))
            val broad = Geo.km(GeoPoint(box.south, box.west), GeoPoint(box.south, box.east))
            glide?.cancel()
            view = MapView(box.centre, maxOf(tall, broad) / 2 * 1.25 + 0.3).clamped()
        }
    }

    val home = saved.home
    val from = home?.let { stringResource(Res.string.places_from_home, it.label) } ?: stringResource(Res.string.places_from_downtown)
    val description = stringResource(
        Res.string.places_map,
        stringResource(if (home != null) Res.string.places_map_home else Res.string.places_map_downtown),
        pins.size,
    )
    val map: @Composable (Modifier) -> Unit = { modifier ->
        Box(modifier) {
            PlaceMap(
                origin = origin,
                pins = pins,
                selected = selected,
                description = description,
                onPick = { id ->
                    selected = id
                    // One that is not in the list goes to the top of it.
                    val index = found?.rows.orEmpty().indexOfFirst { it.place.id == id }.coerceAtLeast(0) + 1
                    scope.launch { withFrameNanos { }; if (reduce) list.scrollToItem(index) else list.animateScrollToItem(index) }
                },
                modifier = Modifier.matchParentSize(),
                view = view,
                onView = { glide?.cancel(); view = it },
            )
            Column(Modifier.windowInsetsPadding(WindowInsets.statusBars.takeIf { !LocalWide.current } ?: WindowInsets(0)).padding(14.dp)) {
                SearchField(query, stringResource(Res.string.places_search))
                LocalMembers.current?.let { WhereBadge(it, onCrew) }
            }
        }
    }
    val results: @Composable (Modifier) -> Unit = { modifier ->
        Results(
            modifier, list, search, found, { rows += ROWS }, shown, text, openOnly, from, selected, moment, saved, mine, ahead != null,
            onOpenOnly = { openOnly = !openOnly }, onChangeHome = onChangeHome, onList = ::showList,
            onMoment = { chosen = it?.toString(); openOnly = it != null || openOnly },
            onClear = { query.clearText(); openOnly = false; if (saved.onMap.isEmpty()) saved.showOnMap(MapKind.FIRST) },
            onRow = { r ->
                selected = if (selected == r.place.id) null else r.place.id
                if (selected != null) r.place.point?.let(::showOnMap)
            },
        )
    }

    // The heavy rule between map and list, like the edge of a printed map.
    val c = Cozy.colors
    if (LocalWide.current) Row(Modifier.fillMaxSize()) {
        map(Modifier.weight(1.1f).fillMaxHeight())
        Box(Modifier.width(2.dp).fillMaxHeight().background(c.ink))
        results(Modifier.weight(1f).fillMaxHeight())
    } else Column(Modifier.fillMaxSize()) {
        map(Modifier.fillMaxWidth().height(340.dp))
        Box(Modifier.fillMaxWidth().height(2.dp).background(c.ink))
        results(Modifier.fillMaxWidth().weight(1f))
    }
}

@Composable
private fun Results(
    modifier: Modifier,
    list: LazyListState,
    search: LiveSearch,
    found: Findings?,
    onMore: () -> Unit,
    shown: List<Result>,
    text: String,
    openOnly: Boolean,
    from: String,
    selected: String?,
    now: LocalDateTime,
    saved: Saved,
    mine: PlaceList?,
    later: Boolean,
    onOpenOnly: () -> Unit,
    onChangeHome: () -> Unit,
    onClear: () -> Unit,
    onRow: (Result) -> Unit,
    onList: (String?) -> Unit,
    onMoment: (LocalDateTime?) -> Unit,
) {
    val c = Cozy.colors
    val wide = LocalWide.current
    val reduce = LocalReduceMotion.current
    val column = Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 20.dp)
    LazyColumn(modifier, state = list, horizontalAlignment = Alignment.CenterHorizontally, contentPadding = PaddingValues(bottom = 40.dp)) {
        item("head") {
            Column(column.padding(top = if (wide) 28.dp else 12.dp)) {
                if (wide) {
                    Text(stringResource(Res.string.places_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.displaySmall)
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(Res.string.places_intro), style = MaterialTheme.typography.bodyLarge, color = c.inkSoft)
                    Spacer(Modifier.height(18.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        from.uppercase(),
                        Modifier.weight(1f).then(if (wide) Modifier else Modifier.semantics { heading() }),
                        style = Cozy.data,
                        color = c.inkSoft,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TextAction(stringResource(Res.string.places_change), onClick = onChangeHome)
                }
                ListTabs(saved, mine, onList)
                KindTabs(saved.takeIf { mine == null }, openOnly, now.takeIf { later }, onOpenOnly, onMoment)
                // Always there, so the list does not jump when the message changes.
                val message = when {
                    found == null -> Res.string.places_loading
                    // The app knows nearly everything by itself, so this matters only when it found nothing.
                    mine != null || shown.isNotEmpty() -> null
                    search.progress == Progress.Loading -> Res.string.places_loading
                    search.progress == Progress.Away -> Res.string.places_away
                    else -> null
                }
                if (message != null) Text(
                    stringResource(message),
                    Modifier.padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.inkSoft,
                )
                if (message == Res.string.places_away) TextAction(stringResource(Res.string.places_retry), onClick = search::next)
            }
        }
        if (found != null && shown.isEmpty() && (mine != null || search.progress != Progress.Loading)) item("empty") {
            Column(column.padding(top = 14.dp)) {
                Text(
                    when {
                        mine != null && mine.places.isEmpty() -> stringResource(Res.string.lists_empty)
                        openOnly && found.any -> stringResource(Res.string.places_empty_open)
                        text.isEmpty() -> stringResource(Res.string.places_empty_filters)
                        else -> stringResource(Res.string.places_empty, text)
                    },
                    style = MaterialTheme.typography.bodyLarge,
                )
                if (mine == null || mine.places.isNotEmpty()) TextAction(stringResource(Res.string.filter_clear), CozyIcons.Clear, onClick = onClear)
            }
        }
        items(shown, key = { it.place.id }) { r ->
            val on = r.place.id == selected
            val tint = c.shade
            Column(
                (if (reduce) Modifier.animateItem(fadeInSpec = null, placementSpec = null, fadeOutSpec = null) else Modifier.animateItem())
                    .then(column)
                    // The picked row is tinted a little past its text, like a highlighter.
                    .drawBehind { if (on) drawRect(tint, Offset(-12.dp.toPx(), 0f), Size(size.width + 24.dp.toPx(), size.height)) },
            ) {
                ResultRow(r, now, saved, sayUnknown = mine != null) { onRow(r) }
                if (on) PlaceDetails(r.place, r.status, now, later, saved)
            }
        }
        item("end") {
            Column(column.padding(top = 12.dp)) {
                if (mine != null && mine.id != PlaceList.FAVOURITES) DeleteList(mine) { saved.keepLists(saved.lists.removed(mine.id)); onList(null) }
                if (found?.more == true) {
                    EndNote(stringResource(Res.string.places_nearest, shown.size))
                    TextAction(stringResource(Res.string.places_more), onClick = onMore)
                } else if (mine == null && search.items.isNotEmpty()) when (search.progress) {
                    Progress.Loading -> EndNote(stringResource(Res.string.places_loading))
                    Progress.Away -> {
                        EndNote(stringResource(Res.string.places_more_away))
                        TextAction(stringResource(Res.string.places_retry), onClick = search::next)
                    }
                    Progress.Idle -> if (search.hasMore) TextAction(stringResource(Res.string.places_more), onClick = search::next)
                }
                if (shown.any { it.place.source.contains("OpenStreetMap", ignoreCase = true) }) LinkAction(stringResource(Res.string.osm_credit), OSM_CREDIT)
            }
        }
    }
}

/** The whole map, or one of the reader's own lists. */
@Composable
private fun ListTabs(saved: Saved, mine: PlaceList?, onList: (String?) -> Unit) {
    var naming by remember { mutableStateOf(false) }
    if (naming) NewList(saved, null, onDone = { naming = false; onList(it) }, onDismiss = { naming = false })
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Chip(stringResource(Res.string.lists_all), mine == null, single = true) { onList(null) }
            saved.lists.forEach { list ->
                Chip(stringResource(Res.string.lists_count, list.title(), list.places.size), list.id == mine?.id, single = true) { onList(list.id) }
            }
        }
        // A scrolling row has no width to share, so the words ask for their own.
        Box(Modifier.width(IntrinsicSize.Max)) { TextAction(stringResource(Res.string.lists_new), CozyIcons.Star) { naming = true } }
    }
}

@Composable
private fun PlaceList.title(): String = if (id == PlaceList.FAVOURITES) stringResource(Res.string.lists_favourites) else name

/** Favourites with one tap, and the other lists to tick. */
@Composable
private fun OnLists(place: Place, saved: Saved) {
    var naming by remember { mutableStateOf(false) }
    if (naming) NewList(saved, place, onDone = { naming = false }, onDismiss = { naming = false })
    val favourite = saved.lists.any { it.id == PlaceList.FAVOURITES && place in it }
    TextAction(stringResource(if (favourite) Res.string.lists_favourite_remove else Res.string.lists_favourite_add), if (favourite) CozyIcons.Check else CozyIcons.Star) {
        saved.keepLists(saved.lists.toggled(PlaceList.FAVOURITES, place))
    }
    saved.lists.filter { it.id != PlaceList.FAVOURITES }.forEach { list -> TickRow(list.name, place in list) { saved.keepLists(saved.lists.toggled(list.id, place)) } }
    TextAction(stringResource(Res.string.lists_put), CozyIcons.Arrow) { naming = true }
}

/** Names a new list. [first] goes on it straight away. */
@OptIn(ExperimentalUuidApi::class)
@Composable
private fun NewList(saved: Saved, first: Place?, onDone: (String) -> Unit, onDismiss: () -> Unit) {
    val name = rememberTextFieldState()
    var taken by remember { mutableStateOf(false) }
    PaperDialog(stringResource(Res.string.lists_new), onDismiss) {
        TextEntry(name, stringResource(Res.string.lists_new_hint), max = PlaceList.MAX_NAME)
        if (taken) Text(stringResource(Res.string.lists_exists), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(16.dp))
        PrimaryButton(stringResource(Res.string.lists_create), Modifier.fillMaxWidth()) {
            val id = Uuid.random().toString()
            val next = saved.lists.added(id, name.text.toString())
            when {
                next.any { it.id == id } -> { saved.keepLists(first?.let { next.toggled(id, it) } ?: next); onDone(id) }
                name.text.isNotBlank() -> taken = true
            }
        }
        TextAction(stringResource(Res.string.back), CozyIcons.Back, onDismiss)
    }
}

@Composable
private fun DeleteList(list: PlaceList, onDelete: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    TextAction(stringResource(Res.string.lists_delete), CozyIcons.Clear) { asking = true }
    if (asking) PaperDialog(stringResource(Res.string.lists_delete), { asking = false }) {
        Text(stringResource(Res.string.lists_delete_ask, list.name), style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(16.dp))
        PrimaryButton(stringResource(Res.string.lists_delete_yes), Modifier.fillMaxWidth()) { asking = false; onDelete() }
        TextAction(stringResource(Res.string.back), CozyIcons.Back) { asking = false }
    }
}

@Composable
private fun weekday(day: LocalDate): String = stringArrayResource(Res.array.weekdays).getOrNull(day.dayOfWeek.ordinal).orEmpty()

/** One of the next seven days, and a time. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MomentDialog(before: LocalDateTime?, onMoment: (LocalDateTime?) -> Unit, onDismiss: () -> Unit) {
    val now = remember { VancouverTime.now() }
    // The next full hour, which late in the evening belongs to tomorrow.
    val start = before ?: if (now.hour < 23) LocalDateTime(now.date, LocalTime(now.hour + 1, 0)) else LocalDateTime(now.date.plus(1, DateTimeUnit.DAY), LocalTime(0, 0))
    var day by remember { mutableStateOf(start.date) }
    val time = rememberTimePickerState(start.hour, start.minute, is24Hour = true)
    PaperDialog(stringResource(Res.string.places_time_title), onDismiss) {
        ChipRow {
            (0..6).map { now.date.plus(it, DateTimeUnit.DAY) }.forEach { d ->
                Chip(if (d == now.date) stringResource(Res.string.log_today) else weekday(d), d == day, single = true) { day = d }
            }
        }
        Spacer(Modifier.height(14.dp))
        TimeInput(time)
        val moment = LocalDateTime(day, LocalTime(time.hour, time.minute))
        if (moment > now) PrimaryButton(stringResource(Res.string.places_time_use), Modifier.fillMaxWidth()) { onMoment(moment) }
        else Text(stringResource(Res.string.places_time_passed), Modifier.semantics { liveRegion = LiveRegionMode.Polite }.padding(vertical = 14.dp), style = MaterialTheme.typography.bodyMedium)
        if (before != null) TextAction(stringResource(Res.string.places_time_now), CozyIcons.Clear) { onMoment(null) }
        TextAction(stringResource(Res.string.back), CozyIcons.Back, onDismiss)
    }
}

/** When, and what the map shows. [saved] is null on one of the reader's own lists, which always shows everything on it. */
@Composable
private fun KindTabs(saved: Saved?, openOnly: Boolean, later: LocalDateTime?, onOpenOnly: () -> Unit, onMoment: (LocalDateTime?) -> Unit) {
    val c = Cozy.colors
    var asking by remember { mutableStateOf(false) }
    if (asking) MomentDialog(later, onMoment = { onMoment(it); asking = false }, onDismiss = { asking = false })
    Column(Modifier.padding(top = 4.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Chip(if (later == null) stringResource(Res.string.places_open_now) else stringResource(Res.string.places_open_at, weekday(later.date), later.time.hhmm()), openOnly, onClick = onOpenOnly)
            Chip(stringResource(Res.string.places_other_time), later != null) { asking = true }
        }
        if (saved != null) {
            val group = stringResource(Res.string.places_kinds)
            val all = saved.onMap.size == MapKind.entries.size
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).semantics { contentDescription = group },
                horizontalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                KindTab(stringResource(Res.string.kind_all), all, null) { saved.showOnMap(if (all) emptySet() else MapKind.entries.toSet()) }
                MapKind.entries.forEach { k -> KindTab(stringResource(k.label), k in saved.onMap, k) { saved.showOnMap(if (k in saved.onMap) saved.onMap - k else saved.onMap + k) } }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    }
}

@Composable
private fun KindTab(label: String, selected: Boolean, kind: MapKind?, onClick: () -> Unit) {
    val c = Cozy.colors
    Column(
        Modifier.toggleable(selected, role = Role.Checkbox, onValueChange = { onClick() }).heightIn(min = 48.dp).width(IntrinsicSize.Max),
        verticalArrangement = Arrangement.Bottom,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            kind?.let { KindGlyph(it, faint = !selected) }
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal),
                color = if (selected) c.ink else c.inkSoft,
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(3.dp).background(if (selected) c.leather else Color.Transparent))
    }
}

@Composable
private fun ResultRow(r: Result, now: LocalDateTime, saved: Saved, sayUnknown: Boolean, onClick: () -> Unit) {
    val place = r.place
    val where = place.area ?: place.city
    val category = place.category
    val walk = r.km?.let(::walkMinutesUpTo)?.let { stringResource(Res.string.places_walk, it) }
    val sub = when {
        walk != null -> stringResource(Res.string.places_sub, walk, category ?: where)
        category != null -> stringResource(Res.string.places_sub, category, where)
        else -> where
    }
    val c = Cozy.colors
    val (trail, seal) = when (val t = trailOf(r.status, now)) {
        null -> (if (sayUnknown) stringResource(Res.string.places_hours_unknown) else null) to null
        Trail.Open -> stringResource(Res.string.places_trail_open) to Seal.Open
        is Trail.Until -> stringResource(Res.string.places_trail_until, t.time.hhmm()) to (if (t.soon) Seal.Soon else Seal.Open)
        is Trail.Opens -> stringResource(Res.string.places_trail_opens, t.time.hhmm()) to Seal.Shut
        Trail.Closed -> stringResource(Res.string.places_trail_closed) to Seal.Shut
    }
    DataRow(
        lead = r.km?.let { stringResource(Res.string.places_km, kmFigure(it)) } ?: "",
        title = place.name,
        sub = sub,
        trail = trail,
        trailColor = if (r.status?.open == true) c.ink else c.inkSoft,
        seal = seal,
        leadWidth = 68,
        end = { SaveToggle(place.name, place in saved.lists.first(), small = true) { saved.keepLists(saved.lists.toggled(PlaceList.FAVOURITES, place)) } },
        onClick = onClick,
    )
}

private fun LocalTime.hhmm() = toString().take(5)

/** What opens under a picked row: hours in full, where it is, and the links. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlaceDetails(place: Place, status: PlaceStatus?, now: LocalDateTime, later: Boolean, saved: Saved) {
    val c = Cozy.colors
    val soft = c.inkSoft
    val small = MaterialTheme.typography.bodyMedium
    Column(Modifier.padding(start = 68.dp, top = 10.dp, bottom = 8.dp)) {
        if (status != null) {
            Text(status.words(now, later), style = MaterialTheme.typography.labelLarge, color = c.ink)
            if (status.mayDiffer) Text(stringResource(Res.string.hours_may_differ), style = small, color = soft)
            if (status.open && (place.kind == PlaceKind.Pool || place.kind == PlaceKind.Rink))
                Text(stringResource(Res.string.hours_building), style = small, color = soft)
            Spacer(Modifier.height(6.dp))
        }
        val where = listOfNotNull(place.address, place.area?.takeIf { it != place.city }).joinToString(", ")
        Text(if (where.isEmpty()) place.city else stringResource(Res.string.places_in_city, where, place.city), style = small)
        if (place.point == null) Text(stringResource(Res.string.places_no_distance), style = small, color = soft)
        place.note?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, style = small, color = soft)
        }
        val schedule = webAddress(place.scheduleUrl)
        val site = webAddress(place.url)?.takeIf { it != schedule }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            place.point?.let { LinkAction(stringResource(Res.string.places_directions), directionsTo(it)) }
            schedule?.let { LinkAction(stringResource(Res.string.open_hours), it) }
            site?.let { LinkAction(stringResource(Res.string.open_site), it) }
            phoneNumber(place.phone)?.let { (shown, link) -> CallAction(shown, link) }
        }
        OnLists(place, saved)
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
}

@Composable
private fun EndNote(text: String) = Text(text, Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.bodyMedium, color = Cozy.colors.inkSoft)

/** Not every tablet or browser can make calls, and then nothing should happen. */
@Composable
private fun CallAction(number: String, link: String) {
    val handler = LocalUriHandler.current
    TextAction(number, CozyIcons.External) {
        try { handler.openUri(link) } catch (_: Exception) { }
    }
}

@Composable
private fun PlaceStatus.words(now: LocalDateTime, later: Boolean): String {
    val at = changes ?: return stringResource(if (open) Res.string.open_always else Res.string.closed)
    val day = stringArrayResource(Res.array.weekdays).getOrNull(at.dayOfWeek.ordinal).orEmpty()
    val time = at.time.toString().take(5)
    val tomorrow = now.date.plus(1, DateTimeUnit.DAY)
    return when {
        open && at.date == tomorrow && at.time == LocalTime(0, 0) -> stringResource(Res.string.open_until_midnight)
        // Two in the morning still belongs to tonight.
        open && (at.date == now.date || (at.date == tomorrow && at.hour < 6)) -> stringResource(Res.string.open_until, time)
        open -> stringResource(Res.string.open_until_day, day, time)
        // Seen from another day, "tomorrow" would be misunderstood.
        later -> stringResource(Res.string.closed_opens_day, day, time)
        at.date == now.date -> stringResource(Res.string.closed_opens_today, time)
        at.date == tomorrow -> stringResource(Res.string.closed_opens_tomorrow, time)
        else -> stringResource(Res.string.closed_opens_day, day, time)
    }
}
