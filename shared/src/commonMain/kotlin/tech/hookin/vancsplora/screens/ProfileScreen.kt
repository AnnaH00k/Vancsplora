package tech.hookin.vancsplora.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDate
import kotlinx.datetime.yearMonth
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.AppConfig
import tech.hookin.vancsplora.data.Beacon
import tech.hookin.vancsplora.data.LocalAtlas
import tech.hookin.vancsplora.data.LocalMembers
import tech.hookin.vancsplora.data.Reply
import tech.hookin.vancsplora.data.Saved
import tech.hookin.vancsplora.data.currentMinute
import tech.hookin.vancsplora.data.isMember
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.theme.Look
import tech.hookin.vancsplora.ui.*
import tech.hookin.vancsplora.ui.map.GeoBounds
import tech.hookin.vancsplora.ui.map.GeoMap
import tech.hookin.vancsplora.ui.map.cross

/** The logbook, what the reader keeps and likes, and the settings under it. */
@Composable
fun ProfileScreen(saved: Saved, onTrip: (String) -> Unit, onTrips: () -> Unit, onHome: () -> Unit, onIntro: () -> Unit, onCrew: () -> Unit, onAlien: () -> Unit, onWhere: () -> Unit, onStore: () -> Unit, onMap: () -> Unit) {
    val members = LocalMembers.current
    val catalogue = LocalAtlas.current.current()
    val trips = catalogue?.trips?.filter { it.id in saved.trips }
    val ideas = catalogue?.ideas.orEmpty().filter { it.id in saved.ideas }
    val origin = saved.origin
    val today = currentMinute().date
    val title = stringResource(Res.string.profile_title)
    val intro = stringResource(Res.string.profile_intro)
    var checking by remember { mutableStateOf<DayPlan?>(null) }
    checking?.let { plan ->
        CheckOffPlan(plan, today, origin, askDate = true, onDone = { done -> done?.let(saved::enter); saved.togglePlan(plan); checking = null }, onDismiss = { checking = null })
    }
    // Which phones are signed in may have changed since last time.
    LaunchedEffect(members) { members?.crew?.takeIf { it.joined }?.refresh() }
    Page {
        pageHeader(title, intro)
        block(top = 28, key = "log") { Logbook(saved, today) }
        block(top = 36, key = "likes") {
            SectionTitle(stringResource(Res.string.profile_likes))
            Spacer(Modifier.height(8.dp))
            Text(stringResource(Res.string.profile_likes_note), style = MaterialTheme.typography.bodyMedium, color = Cozy.colors.inkSoft)
            ChipRow { Activity.entries.forEach { a -> Chip(stringResource(a.label), a in saved.likes) { saved.toggleLike(a) } } }
        }
        block(top = 36, key = "trips") {
            SectionTitle(stringResource(Res.string.profile_saved_trips)) {
                TextAction(stringResource(Res.string.see_trips), onClick = onTrips)
            }
            when {
                trips == null -> {}
                trips.isEmpty() -> {
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(Res.string.trips_none_saved), style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.inkSoft)
                }
                else -> trips.forEach { trip ->
                    DataRow(durationText(trip.minutesFrom(origin)), trip.name, trip.summary, leadWidth = 76) { onTrip(trip.id) }
                }
            }
        }
        if (ideas.isNotEmpty()) block(top = 36, key = "ideas") {
            SectionTitle(stringResource(Res.string.profile_saved_ideas))
            ideas.forEach { idea -> SavedIdea(idea, origin) { saved.toggleIdea(idea.id) } }
        }
        if (saved.events.isNotEmpty()) block(top = 36, key = "events") {
            SectionTitle(stringResource(Res.string.profile_saved_events))
            // What is over stands at the end, so that nobody plans with it.
            saved.events.sortedWith(compareBy<CityEvent> { it.isOver(today) }.thenBy(nullsLast()) { it.start ?: it.end }).forEach { event -> SavedEvent(event, today) { saved.toggleEvent(event) } }
        }
        saved.lists.first().places.takeIf { it.isNotEmpty() }?.let { places ->
            block(top = 36, key = "places") {
                SectionTitle(stringResource(Res.string.profile_saved_places)) { TextAction(stringResource(Res.string.profile_see_map), onClick = onMap) }
                var all by rememberSaveable { mutableStateOf(false) }
                places.take(if (all) places.size else 5).forEach { place -> DataRow(null, place.name, listOfNotNull(place.category, place.area ?: place.city).joinToString(" · ")) }
                if (!all && places.size > 5) TextAction(stringResource(Res.string.log_show_all), CozyIcons.Down) { all = true }
            }
        }
        block(top = 36, key = "store") {
            SectionTitle(stringResource(Res.string.tab_store)) { TextAction(stringResource(Res.string.store_open), onClick = onStore) }
            val watching = saved.films.filter { it.state == Film.State.Watching }
            Spacer(Modifier.height(12.dp))
            Text(
                if (saved.films.isEmpty()) stringResource(Res.string.store_profile_empty) else pluralStringResource(Res.plurals.store_count, saved.films.size, saved.films.size),
                style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.inkSoft,
            )
            watching.forEach { film -> DataRow(null, film.name, progressText(film) ?: stringResource(Res.string.store_watching), onClick = onStore) }
        }
        if (saved.plans.isNotEmpty()) block(top = 36, key = "plans") {
            SectionTitle(stringResource(Res.string.profile_saved_plans))
            saved.plans.forEach { plan -> SavedPlan(plan, onDone = { checking = plan }, onDrop = { saved.togglePlan(plan) }) }
        }
        members?.let { block(top = 36, key = "crew") { AccountSection(it, onCrew) } }
        block(top = 36, key = "settings") {
            SectionTitle(stringResource(Res.string.profile_settings))
            DataRow(
                lead = null,
                title = stringResource(Res.string.profile_home),
                sub = saved.home?.label ?: stringResource(Res.string.home_now_downtown),
                trail = stringResource(Res.string.today_change_home),
                onClick = onHome,
            )
            members?.takeIf { it.crew.joined }?.let {
                val shown = when (it.beacon.state) {
                    Beacon.State.Unasked, Beacon.State.Off -> Res.string.where_nobody
                    else -> if (it.beacon.sharing.showing == Showing.Exact) Res.string.where_on_exact else Res.string.where_on_about
                }
                DataRow(lead = null, title = stringResource(Res.string.where_title), sub = stringResource(shown), trail = stringResource(Res.string.crew_change), onClick = onWhere)
            }
            LookRow(saved)
            DataRow(lead = null, title = stringResource(Res.string.today_how_it_works), sub = stringResource(Res.string.profile_tour), onClick = onIntro)
            members?.let {
                BellRow(it)
                DataRow(lead = null, title = stringResource(Res.string.alien_title), sub = stringResource(Res.string.alien_row), onClick = onAlien)
            }
            Spacer(Modifier.height(14.dp))
            Text(stringResource(if (isMember) Res.string.about_line_member else Res.string.about_line), style = MaterialTheme.typography.bodySmall, color = Cozy.colors.inkSoft)
            LinkAction(stringResource(Res.string.privacy), AppConfig.privacyUrl)
            var clearing by remember { mutableStateOf(false) }
            TextAction(stringResource(Res.string.profile_clear), CozyIcons.Clear) { clearing = true }
            if (clearing) SureDialog(
                stringResource(Res.string.profile_clear),
                listOfNotNull(stringResource(Res.string.profile_clear_ask), stringResource(Res.string.profile_clear_member).takeIf { isMember }),
                stringResource(Res.string.crew_delete_yes), { clearing = false },
            ) { saved.clear(); Reply.Yes(Unit) }
        }
    }
}

private val Look.label: StringResource
    get() = when (this) {
        Look.System -> Res.string.look_system
        Look.Light -> Res.string.look_light
        Look.Dark -> Res.string.look_dark
    }

/** Looks like the rows around it, with the choices right there instead of behind a tap. */
@Composable
private fun LookRow(saved: Saved) = Column {
    Text(stringResource(Res.string.look_title), Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleSmall)
    Box(Modifier.selectableGroup()) {
        ChipRow { Look.entries.forEach { look -> Chip(stringResource(look.label), look == saved.look, single = true) { saved.chooseLook(look) } } }
    }
    HorizontalDivider(color = Cozy.colors.line)
}

/** What was done so far, in figures, on a map and as a list. */
@Composable
private fun Logbook(saved: Saved, today: LocalDate) {
    val log = saved.log
    SectionTitle(stringResource(Res.string.log_heading))
    if (log.isEmpty()) {
        Spacer(Modifier.height(12.dp))
        Text(stringResource(Res.string.log_empty), style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.inkSoft)
        return
    }
    var month by rememberSaveable { mutableStateOf(false) }
    var all by rememberSaveable { mutableStateOf(false) }
    val stats = remember(log, month, today) { statsOf(log, today.yearMonth.takeIf { month }) }
    ChipRow {
        Chip(stringResource(Res.string.log_all_time), !month, single = true) { month = false }
        Chip(stringResource(Res.string.log_this_month), month, single = true) { month = true }
    }
    Spacer(Modifier.height(10.dp))
    val money = if (stats.spent.first == stats.spent.last) "$${stats.spent.last}" else "$${stats.spent.first}–${stats.spent.last}"
    val figures = listOf(
        "${stats.adventures}" to pluralStringResource(Res.plurals.log_adventures, stats.adventures),
        "${stats.places}" to pluralStringResource(Res.plurals.log_places, stats.places),
        "${stats.km} km" to stringResource(Res.string.log_travelled),
        (if (stats.estimated) "≈ $money" else money) to stringResource(Res.string.log_spent),
    )
    LogFigureRow(figures)
    if (stats.unpriced > 0) {
        Text(pluralStringResource(Res.plurals.log_unpriced, stats.unpriced, stats.unpriced), style = MaterialTheme.typography.bodySmall, color = Cozy.colors.inkSoft)
        Spacer(Modifier.height(8.dp))
    }
    MostOften(stats.activities)
    DiscoveredMap(log.flatMap { it.stops }.mapNotNull { it.point }.distinct())
    Spacer(Modifier.height(10.dp))
    log.take(if (all) log.size else 5).forEach { done -> LogRow(done) { saved.strike(done.id) } }
    if (!all && log.size > 5) TextAction(stringResource(Res.string.log_show_all), CozyIcons.Down) { all = true }
}

/** Each a figure and what it counts. */
@Composable
internal fun LogFigureRow(figures: List<Pair<String, String>>) = figures.chunked(if (LocalWide.current) 4 else 2).forEach { row ->
    Row(Modifier.padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        row.forEach { (figure, words) ->
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                Text(figure, style = MaterialTheme.typography.headlineMedium)
                Text(words, style = MaterialTheme.typography.bodySmall, color = Cozy.colors.inkSoft)
            }
        }
    }
}

@Composable
internal fun MostOften(activities: List<Pair<Activity, Int>>, words: StringResource = Res.string.log_most) {
    if (activities.isEmpty()) return
    val most = mutableListOf<String>()
    for ((activity, count) in activities.take(3)) most += stringResource(Res.string.log_activity, stringResource(activity.label), count)
    Text(stringResource(words, most.joinToString(", ")), style = MaterialTheme.typography.bodyMedium)
    Spacer(Modifier.height(14.dp))
}

/** An X for every place someone has been to. The map grows as the world does. */
@Composable
private fun DiscoveredMap(points: List<GeoPoint>) {
    if (points.isEmpty()) return
    val bounds = remember(points) { GeoBounds.around(points + Geo.DOWNTOWN)!!.padded(3.0) }
    val c = Cozy.colors
    GeoMap(
        bounds, pluralStringResource(Res.plurals.log_map, points.size, points.size),
        Modifier.fillMaxWidth().height(260.dp).clip(MaterialTheme.shapes.small),
    ) { project -> points.forEach { cross(project(it), 5.5f * density, c.ink, c.land) } }
}

/** One day out. A tap shows its stops and lets someone take it back. */
@Composable
private fun LogRow(done: Done, onStrike: () -> Unit) {
    var open by rememberSaveable(done.id) { mutableStateOf(false) }
    val cost = when {
        done.cost != null -> "$${done.cost}"
        !done.priced -> if (done.high == 0) stringResource(Res.string.log_price_unknown) else stringResource(Res.string.log_price_partly, priceFigures(done.low, done.high))
        done.high == 0 -> stringResource(Res.string.day_free)
        else -> "≈ $" + priceFigures(done.low, done.high)
    }
    DataRow(
        lead = dayWords(done.date), title = done.stops.joinToString(", ") { it.name },
        sub = listOfNotNull(cost, "${done.km} km", done.with.takeIf { it.isNotEmpty() }?.let { stringResource(Res.string.log_together, it) }).joinToString(" · "),
        leadWidth = 104,
    ) { open = !open }
    if (open) {
        done.stops.forEach { stop -> Text(listOfNotNull(stop.name, stop.area).joinToString(" · "), Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium) }
        TextAction(stringResource(Res.string.log_strike), CozyIcons.Clear, onStrike)
    }
}

@Composable
private fun SavedIdea(idea: Idea, origin: GeoPoint, onDrop: () -> Unit) {
    var open by rememberSaveable(idea.id) { mutableStateOf(false) }
    DataRow(durationText(minutesBetween(origin, idea.point)), idea.name, idea.area, leadWidth = 76) { open = !open }
    if (open) {
        Text(idea.summary, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
        idea.tip?.let { Text(it, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = Cozy.colors.inkSoft) }
        idea.links.firstOrNull()?.let { link -> webAddress(link.url)?.let { LinkAction(link.label, it) } }
        TextAction(stringResource(Res.string.saved_drop), CozyIcons.Clear, onDrop)
    }
}

/** One event kept for later. A tap shows what it is, where to read more, and the way to let go of it. */
@Composable
private fun SavedEvent(event: CityEvent, today: LocalDate, onDrop: () -> Unit) {
    var open by rememberSaveable(event.id) { mutableStateOf(false) }
    val over = stringResource(Res.string.profile_event_over).takeIf { event.isOver(today) }
    DataRow(leadLines(event).firstOrNull().orEmpty(), event.name, listOfNotNull(over, event.venue ?: event.area, event.startTime).joinToString(" · "), leadWidth = 104) { open = !open }
    if (open) {
        Text(event.summary, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
        event.whenText?.let { Text(it, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = Cozy.colors.inkSoft) }
        webAddress(event.url)?.let { LinkAction(stringResource(Res.string.official_page), it) }
        TextAction(stringResource(Res.string.saved_drop), CozyIcons.Clear, onDrop)
    }
}

/** The stops in order, without the times: those belonged to the day it was made for. */
@Composable
private fun SavedPlan(plan: DayPlan, onDone: () -> Unit, onDrop: () -> Unit) {
    var open by rememberSaveable(plan.key) { mutableStateOf(false) }
    DataRow(null, plan.stops.joinToString(", ") { it.name }, priceText(plan)) { open = !open }
    if (open) {
        plan.stops.forEach { stop -> Text(listOfNotNull(stop.name, stop.area).joinToString(" · "), Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium) }
        Spacer(Modifier.height(10.dp))
        SecondaryButton(stringResource(Res.string.log_did_it), onClick = onDone)
        TextAction(stringResource(Res.string.saved_drop), CozyIcons.Clear, onDrop)
    }
}
