package tech.hookin.vancsplora.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.input.then
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.number
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringArrayResource
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.data.Bundled
import tech.hookin.vancsplora.data.Live
import tech.hookin.vancsplora.data.LocalAtlas
import tech.hookin.vancsplora.data.Saved
import tech.hookin.vancsplora.data.currentMinute
import tech.hookin.vancsplora.data.rememberEvents
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.*

val Activity.label: StringResource
    get() = when (this) {
        Activity.Hiking -> Res.string.activity_hiking
        Activity.Beach -> Res.string.activity_beach
        Activity.Surf -> Res.string.activity_surf
        Activity.Swimming -> Res.string.activity_swimming
        Activity.Skating -> Res.string.activity_skating
        Activity.Snow -> Res.string.activity_snow
        Activity.Cycling -> Res.string.activity_cycling
        Activity.Paddling -> Res.string.activity_paddling
        Activity.Food -> Res.string.activity_food
        Activity.Drinks -> Res.string.activity_drinks
        Activity.Culture -> Res.string.activity_culture
        Activity.Music -> Res.string.activity_music
        Activity.Market -> Res.string.activity_market
        Activity.Wildlife -> Res.string.activity_wildlife
        Activity.Views -> Res.string.activity_views
        Activity.Games -> Res.string.activity_games
        Activity.Wellness -> Res.string.activity_wellness
        Activity.Cosy -> Res.string.activity_cosy
        Activity.Nightlife -> Res.string.activity_nightlife
    }

private val SearchArea.label: StringResource
    get() = when (this) {
        SearchArea.Vancouver -> Res.string.area_vancouver
        SearchArea.NorthShore -> Res.string.area_north_shore
        SearchArea.Metro -> Res.string.area_metro
        SearchArea.SeaToSky -> Res.string.area_sea_to_sky
        SearchArea.Coast -> Res.string.area_coast
        SearchArea.Island -> Res.string.area_island
        SearchArea.Valley -> Res.string.area_valley
    }

private val QuerySaver = Saver<SearchQuery, String>(
    save = { Api.json.encodeToString(SearchQuery.serializer(), it) },
    restore = { runCatching { Api.json.decodeFromString(SearchQuery.serializer(), it) }.getOrNull() },
)

/** What [search] found for [query]. The two on the screen may have moved on already. */
class Answered internal constructor(internal val search: Search, internal val query: SearchQuery, internal val results: SearchResults)

/** Keeps the last answer while a trip's page is open, so coming back finds the list where it was. */
class SearchMemory { internal var answer: Answered? = null }

/** How many results each part of the list shows before "Show more". */
private const val PAGE = 12

/** Everything there is to do, by price, area, dates and activity, with the way there in the price. */
@Composable
fun SearchScreen(saved: Saved, live: Live, memory: SearchMemory, onTrip: (String) -> Unit) {
    var query by rememberSaveable(stateSaver = QuerySaver) { mutableStateOf(SearchQuery()) }
    val today = currentMinute().date
    val words = rememberTextFieldState(query.words)
    val low = rememberTextFieldState(query.minPrice?.toString().orEmpty())
    val high = rememberTextFieldState(query.maxPrice?.toString().orEmpty())
    LaunchedEffect(words, low, high) {
        snapshotFlow { Triple(words.text.trim().toString(), low.text.toString().toIntOrNull(), high.text.toString().toIntOrNull()) }
            .collect { (w, a, b) -> query = query.copy(words = w, minPrice = a, maxPrice = b) }
    }
    fun show(next: SearchQuery) {
        query = next
        words.setTextAndPlaceCursorAtEnd(next.words)
        low.setTextAndPlaceCursorAtEnd(next.minPrice?.toString().orEmpty())
        high.setTextAndPlaceCursorAtEnd(next.maxPrice?.toString().orEmpty())
    }

    val catalogue = LocalAtlas.current.current()
    val hoods = Bundled.neighbourhoods.current()
    val known = rememberEvents(live, today)
    val listed = known.live?.value != null
    val origin = saved.origin
    // Our own notes are there at once. The live listings join when they arrive.
    val search = remember(catalogue, known.events, origin, hoods) {
        if (catalogue == null || known.events == null || hoods == null) null else Search(catalogue.ideas, catalogue.trips, known.events, origin, hoods)
    }
    val answer by produceState(memory.answer?.takeIf { it.query == query }, search, query, today) {
        // Until the new answer is there, the old one stays.
        search?.let { value = withContext(Dispatchers.Default) { Answered(it, query, it.find(query, today)) } }
        memory.answer = value
    }
    val results = answer?.results
    val wishes = saved.wishes
    val kept = wishes.firstOrNull { it.query == query }
    var news by remember { mutableStateOf(emptyMap<String, Int>()) }
    LaunchedEffect(search, wishes, listed, today) {
        if (search == null || !listed) return@LaunchedEffect
        val found = withContext(Dispatchers.Default) { wishes.map { it to search.find(it.query, today) } }
        // Someone may have dropped one while we looked.
        found.forEach { (wish, now) -> if (wish.seen == null && wish in saved.wishes) saved.keepWish(wish.looked(now)) }
        news = found.associate { (wish, now) -> wish.id to wish.news(now).size }
    }
    // The wish on the screen, then what was new for it. That stays marked while someone reads, but counts as seen from now on.
    var fresh by rememberSaveable { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(kept?.id, answer, listed) {
        val shown = answer ?: return@LaunchedEffect
        val wish = saved.wishes.firstOrNull { it.query == shown.query }
        if (wish?.id != fresh.firstOrNull()) fresh = listOfNotNull(wish?.id)
        // Only an answer made with the live listings says what is new.
        if (wish == null || !listed || shown.search !== search) return@LaunchedEffect
        fresh = (fresh + wish.news(shown.results).map { it.key }).distinct()
        saved.keepWish(wish.looked(shown.results))
    }

    var more by rememberSaveable(query) { mutableStateOf(1) }
    var picking by remember { mutableStateOf(false) }
    val ideas = remember(catalogue) { catalogue?.ideas.orEmpty().associateBy { it.id } }
    val title = stringResource(Res.string.search_title)
    val intro = stringResource(Res.string.search_intro)
    val fitsAll = stringResource(Res.string.search_fits)
    val fitsBudget = stringResource(Res.string.search_fits_budget)
    val unpriced = stringResource(Res.string.search_unpriced)
    val closest = stringResource(Res.string.search_closest)

    if (picking) DaysDialog(query, today, onDone = { from, to -> query = query.copy(from = from, to = to); picking = false }, onDismiss = { picking = false })

    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    Page(list) {
        pageHeader(title, intro)
        if (wishes.isNotEmpty()) block(top = 24, key = "wishes") {
            SectionTitle(stringResource(Res.string.wishes_title))
            wishes.forEach { wish ->
                val count = news[wish.id] ?: 0
                DataRow(
                    lead = null, title = describe(wish.query),
                    trail = when {
                        wish.query.isOver(today) -> stringResource(Res.string.wish_over)
                        count > 0 -> stringResource(Res.string.wishes_new, count)
                        else -> null
                    },
                    seal = Seal.Open.takeIf { count > 0 },
                ) {
                    show(wish.query)
                    // Its results are what someone wants to see, not the form.
                    scope.launch { list.animateScrollToItem(RESULTS) }
                }
            }
        }
        block(top = 24, key = "words") {
            SearchField(words, stringResource(Res.string.search_hint))
            Spacer(Modifier.height(18.dp))
            Label(stringResource(Res.string.search_price))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DollarField(low, stringResource(Res.string.search_price_low))
                Text(stringResource(Res.string.search_price_to), style = MaterialTheme.typography.bodyMedium)
                DollarField(high, stringResource(Res.string.search_price_high))
            }
            Spacer(Modifier.height(4.dp))
            Text(stringResource(Res.string.search_price_note), style = MaterialTheme.typography.bodySmall, color = Cozy.colors.inkSoft)
        }
        block(top = 18, key = "when") {
            Label(stringResource(Res.string.search_when))
            WhenChips(query, today, { from, to -> query = query.copy(from = from, to = to) }) { picking = true }
        }
        block(top = 12, key = "what") {
            Label(stringResource(Res.string.search_what))
            ChipRow {
                Activity.entries.forEach { a ->
                    Chip(stringResource(a.label), a in query.activities) { query = query.copy(activities = if (a in query.activities) query.activities - a else query.activities + a) }
                }
            }
        }
        block(top = 12, key = "where") {
            Label(stringResource(Res.string.search_where))
            ChipRow {
                SearchArea.entries.forEach { a ->
                    Chip(stringResource(a.label), a in query.areas) { query = query.copy(areas = if (a in query.areas) query.areas - a else query.areas + a) }
                }
            }
        }
        val found = results ?: return@Page
        val budget = query.maxPrice
        block(top = 22, key = "count") {
            val count = found.fits.size + found.unpriced.size
            Text(
                if (count == 0) stringResource(Res.string.search_none) else pluralStringResource(Res.plurals.search_count, count, count),
                Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleLarge,
            )
            if (!query.isEmpty) {
                TextAction(stringResource(Res.string.filter_clear), CozyIcons.Clear) { show(SearchQuery()) }
                if (kept == null) {
                    SecondaryButton(stringResource(Res.string.wish_save)) { saved.keepWish(Wish("wish-${wishes.mapNotNull { it.id.substringAfter('-').toIntOrNull() }.maxOrNull()?.plus(1) ?: 1}", query)) }
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(Res.string.wish_note), style = MaterialTheme.typography.bodySmall, color = Cozy.colors.inkSoft)
                } else TextAction(stringResource(Res.string.wish_forget), CozyIcons.Clear) { saved.dropWish(kept.id) }
            }
        }
        hits("fits", if (budget == null) fitsAll else fitsBudget, found.fits, fresh, PAGE * more, ideas, null, onTrip)
        hits("unpriced", unpriced, found.unpriced, fresh, PAGE * more, ideas, null, onTrip)
        if (maxOf(found.fits.size, found.unpriced.size) > PAGE * more) block(top = 10, key = "more") {
            TextAction(stringResource(Res.string.search_more), CozyIcons.Down) { more++ }
        }
        // With plenty that fits, nobody needs to hear what does not.
        if (found.fits.size < FEW) hits("closest", closest, found.closest, emptyList(), FEW, ideas, budget, onTrip)
    }
}

private const val FEW = 5

/** Where the results start on the page while there are wishes: after the title, the wishes and the four parts of the form. */
private const val RESULTS = 6

/** What is new comes first. */
private fun LazyListScope.hits(key: String, title: String, list: List<Hit>, fresh: List<String>, limit: Int, ideas: Map<String, Idea>, budget: Int?, onTrip: (String) -> Unit) {
    if (list.isEmpty()) return
    block(top = 26, key = key) { SectionTitle(title) }
    list.sortedByDescending { it.key in fresh }.take(limit).forEach { hit ->
        block(key = "$key ${hit.kind} ${hit.id}") { HitRow(hit, hit.key in fresh, ideas[hit.id].takeIf { hit.kind == Stop.Kind.Idea }, budget, onTrip) }
    }
}

/** One result. A trip opens its own page; an idea or event unfolds in place. With [budget] it says how far above it is. */
@Composable
private fun HitRow(hit: Hit, new: Boolean, idea: Idea?, budget: Int?, onTrip: (String) -> Unit) {
    val c = Cozy.colors
    var open by rememberSaveable(hit.id) { mutableStateOf(false) }
    val trip = hit.kind == Stop.Kind.Trip
    val label = stringResource(if (trip) Res.string.trip_open else if (open) Res.string.day_less else Res.string.day_more)
    val kind = stringResource(
        when (hit.kind) {
            Stop.Kind.Trip -> Res.string.search_kind_trip
            Stop.Kind.Idea -> Res.string.search_kind_idea
            Stop.Kind.Event -> Res.string.search_kind_event
        },
    )
    val total = hit.total
    val price = when {
        total == null -> stringResource(Res.string.day_price_unknown)
        hit.travel == null -> if (total.last == 0) stringResource(Res.string.search_free_no_travel) else stringResource(Res.string.search_total_no_travel, priceFigures(total.first, total.last))
        total.last == 0 -> stringResource(Res.string.day_free)
        else -> stringResource(Res.string.search_total, priceFigures(total.first, total.last))
    }
    Column {
        Row(
            Modifier.fillMaxWidth().clickable(onClickLabel = label, role = Role.Button) { if (trip) onTrip(hit.id) else open = !open }.padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.width(76.dp.withText()).padding(top = 2.dp)) {
                hit.event?.let { event -> leadLines(event).forEach { Text(it, style = Cozy.data) } } ?: hit.minutes?.let { Text(durationText(it), style = Cozy.data) }
            }
            Column(Modifier.weight(1f)) {
                Text(hit.name, style = MaterialTheme.typography.titleMedium)
                Text(listOfNotNull(if (new) stringResource(Res.string.search_new) else null, kind, hit.area).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = c.inkSoft)
                Spacer(Modifier.height(3.dp))
                Text(price, style = Cozy.data)
                if (budget != null) {
                    val over = hit.over(budget)
                    Text(
                        if (over > 0) stringResource(Res.string.search_over, over) else stringResource(Res.string.search_over_maybe),
                        style = MaterialTheme.typography.labelMedium, color = c.leather,
                    )
                }
                Text(
                    hit.summary, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = c.inkSoft,
                    maxLines = if (open) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis,
                )
                if (open) {
                    hit.travel?.takeIf { it.last > 0 }?.let { way -> Text(
                        stringResource(Res.string.search_travel, priceFigures(way.first, way.last)),
                        Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium,
                    ) }
                    if (hit.moreDates > 0) Text(moreDatesText(hit.moreDates), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium)
                    idea?.tip?.let { Text(it, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium) }
                }
            }
        }
        if (open) {
            val link = idea?.links?.firstOrNull()?.let { it.label to it.url } ?: hit.event?.let { stringResource(Res.string.official_page) to it.url }
            link?.let { (words, url) -> webAddress(url)?.let { Box(Modifier.padding(start = 88.dp.withText())) { LinkAction(words, it) } } }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    }
}

// ---- The form ----

@Composable
private fun Label(text: String) = Text(text, Modifier.padding(bottom = 4.dp).semantics { heading() }, style = MaterialTheme.typography.labelLarge, color = Cozy.colors.inkSoft)

/** Whole dollars, at most four digits. */
@Composable
private fun DollarField(state: TextFieldState, name: String) {
    val c = Cozy.colors
    BasicTextField(
        state,
        Modifier.width(112.dp.withText()).semantics { contentDescription = name },
        inputTransformation = remember { InputTransformation.maxLengthTrim(4).then { if (asCharSequence().any { it !in '0'..'9' }) revertAllChanges() } },
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.ink),
        cursorBrush = SolidColor(c.leather),
        decorator = { field ->
            Row(
                Modifier.heightIn(min = 48.dp).clip(MaterialTheme.shapes.medium).background(c.card).border(1.5.dp, c.inkSoft, MaterialTheme.shapes.medium).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("$", style = MaterialTheme.typography.bodyLarge, color = c.inkSoft)
                Spacer(Modifier.width(6.dp))
                Box(Modifier.weight(1f)) {
                    if (state.text.isEmpty()) Text(stringResource(Res.string.trips_filter_any), style = MaterialTheme.typography.bodyLarge, color = c.inkSoft)
                    field()
                }
            }
        },
    )
}

@Composable
private fun WhenChips(query: SearchQuery, today: LocalDate, onDays: (LocalDate?, LocalDate?) -> Unit, onPick: () -> Unit) = Box(Modifier.selectableGroup()) {
    val ready = listOf(DateFilter.Weekend to Res.string.events_weekend, DateFilter.Week to Res.string.events_week, DateFilter.Month to Res.string.events_month)
    val spans = ready.map { (filter, label) -> filter.days(today)!! to label }
    val any = query.from == null && query.to == null
    val own = !any && spans.none { it.first.start == query.from && it.first.endInclusive == query.to }
    val chosen = if (own) spanText(query) else stringResource(Res.string.search_pick_days)
    ChipRow {
        Chip(stringResource(Res.string.events_any_time), any, single = true) { onDays(null, null) }
        spans.forEach { (days, label) ->
            Chip(stringResource(label), query.from == days.start && query.to == days.endInclusive, single = true) { onDays(days.start, days.endInclusive) }
        }
        Chip(chosen, own, single = true, onClick = onPick)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DaysDialog(query: SearchQuery, today: LocalDate, onDone: (LocalDate?, LocalDate?) -> Unit, onDismiss: () -> Unit) {
    // The picker counts in milliseconds of UTC days.
    fun millis(day: LocalDate?) = day?.let { it.toEpochDays() * DAY_MILLIS }
    fun day(millis: Long?) = millis?.let { LocalDate.fromEpochDays((it / DAY_MILLIS).toInt()) }
    val from = query.from?.let { maxOf(it, today) }.takeIf { !query.isOver(today) }
    val state = rememberDateRangePickerState(
        // A kept wish may hold days that have passed, which the picker cannot show.
        initialSelectedStartDateMillis = millis(from), initialSelectedEndDateMillis = millis(query.to.takeIf { from != null }),
        initialDisplayedMonthMillis = millis(from ?: today), yearRange = today.year..today.year + 1,
        selectableDates = remember(today) {
            object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis >= today.toEpochDays() * DAY_MILLIS
                override fun isSelectableYear(year: Int) = year in today.year..today.year + 1
            }
        },
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        // One day alone is a search too.
        confirmButton = { TextAction(stringResource(Res.string.search_days_done), CozyIcons.Check) { onDone(day(state.selectedStartDateMillis), day(state.selectedEndDateMillis ?: state.selectedStartDateMillis)) } },
        dismissButton = { TextAction(stringResource(Res.string.back), CozyIcons.Back, onDismiss) },
    ) {
        DateRangePicker(
            state, Modifier.weight(1f), title = null,
            headline = {
                val start = day(state.selectedStartDateMillis)
                Text(
                    if (start == null) stringResource(Res.string.search_pick_days) else spanText(SearchQuery(from = start, to = day(state.selectedEndDateMillis) ?: start)),
                    Modifier.padding(start = 24.dp, top = 16.dp, bottom = 12.dp), style = MaterialTheme.typography.titleLarge,
                )
            },
        )
    }
}

private const val DAY_MILLIS = 86_400_000L

// ---- Words ----

@Composable
private fun dayWords(day: LocalDate): String =
    stringResource(Res.string.event_day, stringArrayResource(Res.array.months).getOrNull(day.month.number - 1).orEmpty(), day.day)

@Composable
private fun spanText(query: SearchQuery): String {
    val from = query.from?.let { dayWords(it) }
    val to = query.to?.takeIf { it != query.from }?.let { dayWords(it) }
    return if (from != null && to != null) stringResource(Res.string.day_span, from, to) else from ?: to.orEmpty()
}

/** "Surfing, up to $100, Vancouver Island". */
@Composable
internal fun describe(query: SearchQuery): String {
    val parts = mutableListOf<String>()
    if (query.words.isNotBlank()) parts += "\"${query.words}\""
    for (a in Activity.entries) if (a in query.activities) parts += stringResource(a.label)
    val (low, high) = query.minPrice to query.maxPrice
    if (low != null && high != null) parts += stringResource(Res.string.wish_between, low, high)
    else if (high != null) parts += stringResource(Res.string.wish_up_to, high)
    else if (low != null) parts += stringResource(Res.string.wish_from, low)
    for (a in SearchArea.entries) if (a in query.areas) parts += stringResource(a.label)
    if (query.from != null || query.to != null) parts += spanText(query)
    return parts.joinToString(", ")
}
