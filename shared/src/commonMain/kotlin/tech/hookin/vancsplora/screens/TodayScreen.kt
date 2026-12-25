package tech.hookin.vancsplora.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.minutes
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.number
import kotlinx.datetime.toInstant
import org.jetbrains.compose.resources.stringArrayResource
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.GermanyTime
import tech.hookin.vancsplora.VancouverTime
import tech.hookin.vancsplora.data.*
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.*

@Composable
fun TodayScreen(
    saved: Saved,
    live: Live,
    onTrip: (String) -> Unit,
    onEvents: () -> Unit,
    onPlaces: () -> Unit,
    onStreaming: () -> Unit,
    onHome: () -> Unit,
) {
    val now = currentMinute()
    val wide = LocalWide.current
    val atlas = LocalAtlas.current
    val catalogue = atlas.current()
    val places = Bundled.places.current().orEmpty()
    val origin = saved.origin
    // Shops have the map. Here it is about where to swim, skate and read.
    val near = remember(places, origin, now) { openNear(places.filter { it.kind != PlaceKind.Shop }, origin, now) }
    val bundled = Bundled.events.current()
    val known = rememberEvents(live, now.date)
    // Null until the live listings are in as well: the day is planned with them.
    val events = known.events.takeIf { known.live != null }
    val season = remember(bundled, now.date) { sectionEvents(bundled.orEmpty(), now.date).flatMap { it.second }.take(3) }
    val forecast by asked(live, every = 30.minutes) { live.weather() }
    val weather = forecast?.value
    val state = rememberDay(saved, live, atlas, now, weather, events)
    val day = state.day
    val adventure = day?.suggestions?.adventure
    val plans = day?.suggestions?.plans.orEmpty().sortedBy { PLAN_ORDER.indexOf(it.theme) }
    val night = day?.suggestions?.overnight == true
    val sources = remember(catalogue, events) { DaySources(catalogue, events ?: bundled.orEmpty()) }
    val trip = adventure?.stops?.firstOrNull { it.kind == Stop.Kind.Trip }?.let { sources.trips[it.id] }

    var checking by remember { mutableStateOf<DayPlan?>(null) }
    checking?.let { plan ->
        CheckOffPlan(plan, now.date, origin, askDate = false, onDone = { state.settle(plan, it); checking = null }, onDismiss = { checking = null })
    }

    val begun = adventure != null && adventure.id in day.begun
    // Another adventure starts out short again.
    var open by rememberSaveable(adventure?.key) { mutableStateOf(false) }
    val words: @Composable (Modifier) -> Unit = { m ->
        if (adventure != null) AdventureWords(adventure, sources, saved, night, begun, open, { open = !open }, onBegin = { state.begin(adventure.id) }, onDone = { checking = adventure }, m)
        else Text(
            stringResource(if (day == null) Res.string.day_thinking else Res.string.day_nothing), m,
            style = MaterialTheme.typography.titleMedium, color = Cozy.colors.inkSoft,
        )
    }
    val nearHome: @Composable () -> Unit = { NearHome(near, saved, now, onPlaces, onHome) }
    val card: @Composable (DayPlan, Modifier) -> Unit = { plan, m ->
        PlanCard(plan, sources, saved, plan.id in day!!.begun, onBegin = { state.begin(plan.id) }, onStop = { state.stop(plan.id) }, onDone = { checking = plan }, m)
    }

    BoxWithConstraints {
        // The adventure leaves room for what comes after it, so the page shows at a glance that there is more.
        val most = maxHeight * ADVENTURE_SHARE
        Page {
            item("header") { Header(now, weather?.value, state::roll) }
            if (wide) block(top = 18, key = "hero") {
                Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                    AdventureMap(adventure, trip, saved.home, Modifier.weight(1.2f).height(most.coerceIn(220.dp, 440.dp)).clip(MaterialTheme.shapes.small))
                    words(Modifier.weight(1f).padding(top = 4.dp))
                }
            } else item("map") {
                Spacer(Modifier.height(14.dp))
                ShortAdventure(most, { AdventureMap(adventure, trip, saved.home, Modifier) }) { words(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 14.dp)) }
            }
            if (open && adventure != null) block(top = 16, key = "details") {
                AdventureDetails(adventure, sources, saved, begun, onTrip, onStop = { state.stop(adventure.id) })
            }
            day?.waiting.orEmpty().forEach { plan ->
                block(top = 24, key = "waiting ${plan.start} ${plan.id}") { HowWasIt(plan, sources, saved, onDone = { checking = plan }, onNot = { state.settle(plan, null) }) }
            }
            if (wide) block(top = 44, key = "more") {
                Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                    // Half a page is too narrow for the events page's two-column rows.
                    CompositionLocalProvider(LocalWide provides false) { InSeason(season, saved, onEvents, Modifier.weight(1.2f)) }
                    Column(Modifier.weight(1f)) { nearHome() }
                }
            } else {
                block(top = 34, key = "season") { InSeason(season, saved, onEvents, Modifier.fillMaxWidth()) }
                block(top = 34, key = "near") { nearHome() }
            }
            if (plans.isNotEmpty()) block(top = 40, key = "plans") {
                Text(
                    stringResource(if (night) Res.string.day_plans_night else Res.string.day_plans),
                    Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium,
                )
                if (weather?.value?.hours.isNullOrEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(stringResource(Res.string.day_no_forecast), style = MaterialTheme.typography.bodyMedium, color = Cozy.colors.inkSoft)
                }
                Spacer(Modifier.height(10.dp))
            }
            if (wide) block(key = "cards") {
                Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) { plans.forEach { card(it, Modifier.weight(1f)) } }
            } else plans.forEachIndexed { i, plan -> block(top = if (i == 0) 0 else 30, key = plan.id) { card(plan, Modifier.fillMaxWidth()) } }
            block(top = 36, key = "watch") { WatchAtHome(onStreaming, Modifier.fillMaxWidth()) }
            weather?.let { block(top = 36, key = "weather") { Forecast(it) } }
        }
    }
}

/** How much of the view the adventure of the day takes at most. */
private const val ADVENTURE_SHARE = 0.6f

/** The time here and in Germany, the date and the weather now, all in the timetable voice. The dice are at the right. */
@Composable
private fun Header(now: LocalDateTime, weather: Weather?, onRoll: () -> Unit) {
    val days = stringArrayResource(Res.array.weekdays)
    val months = stringArrayResource(Res.array.months)
    // On the web the arrays arrive a moment after the first frame.
    val day = days.getOrNull(now.dayOfWeek.ordinal).orEmpty()
    val month = months.getOrNull(now.month.number - 1).orEmpty()
    val date = if (day.isEmpty() || month.isEmpty()) "" else stringResource(Res.string.date_line, day, month, now.day)
    Row(
        Modifier.widthIn(max = 1000.dp).fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars)
            .padding(horizontal = 20.dp).padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val germany = GermanyTime.now(now.toInstant(VancouverTime.zone.offset))
            Text(stringResource(Res.string.today_clocks, clock(now), clock(germany)).uppercase(), style = Cozy.data, color = Cozy.colors.inkSoft)
            Text(date.uppercase(), style = Cozy.data, color = Cozy.colors.inkSoft)
            weather?.let {
                Text(stringResource(Res.string.weather_now, it.temperature.roundToInt(), stringResource(it.sky.label)).uppercase(), style = Cozy.data, color = Cozy.colors.inkSoft)
            }
        }
        RollButton(onRoll)
    }
}

/** The nearest pools, rinks and places with known hours, as a timetable: distance, name, open or not. */
@Composable
private fun NearHome(near: List<NearPlace>, saved: Saved, now: LocalDateTime, onPlaces: () -> Unit, onHome: () -> Unit) = Column {
    val home = saved.home
    SectionTitle(stringResource(if (home != null) Res.string.today_near_home else Res.string.today_near_downtown)) {
        TextAction(stringResource(Res.string.today_near_map), onClick = onPlaces)
    }
    near.forEach { item ->
        val (text, seal) = statusWords(item.status, now)
        DataRow(
            lead = stringResource(Res.string.today_km, kmFigure(item.km)),
            title = item.place.name,
            sub = if (item.status.mayDiffer) stringResource(Res.string.today_hours_may_differ) else item.place.area ?: item.place.city,
            trail = text,
            trailColor = if (item.status.open) Cozy.colors.ink else Cozy.colors.inkSoft,
            seal = seal,
            leadWidth = 72,
            end = { PlaceStar(item.place, saved) },
            // Half a wide page or a narrow phone: name, time and star do not fit side by side.
            stacked = true,
            onClick = onPlaces,
        )
    }
    Spacer(Modifier.height(10.dp))
    if (home == null) {
        Text(stringResource(Res.string.today_near_set_home), style = MaterialTheme.typography.bodyMedium, color = Cozy.colors.inkSoft)
        TextAction(stringResource(Res.string.today_set_home), onClick = onHome)
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(Res.string.today_home_is, home.label),
                Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.bodySmall,
                color = Cozy.colors.inkSoft,
                maxLines = 1,
            )
            Spacer(Modifier.width(12.dp))
            TextAction(stringResource(Res.string.today_change_home), onClick = onHome)
        }
    }
}

/** Words carry the meaning; the seal only repeats it. */
@Composable
private fun statusWords(status: PlaceStatus, now: LocalDateTime): Pair<String, Seal> {
    val at = status.changes
    val time = at?.time?.toString()?.take(5).orEmpty()
    return when {
        status.open && at == null -> stringResource(Res.string.today_open_all_day) to Seal.Open
        status.open && closingSoon(status, now) -> stringResource(Res.string.today_closes, time) to Seal.Soon
        status.open -> stringResource(Res.string.today_open_to, time) to Seal.Open
        at == null -> stringResource(Res.string.today_closed) to Seal.Shut
        at.date == now.date -> stringResource(Res.string.today_opens, time) to Seal.Shut
        else -> {
            val day = stringArrayResource(Res.array.weekdays).getOrNull(at.dayOfWeek.ordinal).orEmpty()
            stringResource(Res.string.today_opens_day, day, time) to Seal.Shut
        }
    }
}

/** For evenings in: where HBO shows and the rest are found in Canada. */
@Composable
private fun WatchAtHome(onStreaming: () -> Unit, modifier: Modifier) = CozyCard(modifier) {
    Eyebrow(stringResource(Res.string.stream_eyebrow))
    Spacer(Modifier.height(6.dp))
    Text(stringResource(Res.string.stream_title), style = MaterialTheme.typography.titleLarge)
    Spacer(Modifier.height(6.dp))
    Text(stringResource(Res.string.stream_card_body), style = MaterialTheme.typography.bodyMedium, color = Cozy.colors.inkSoft)
    Spacer(Modifier.height(4.dp))
    TextAction(stringResource(Res.string.today_stream_open), onClick = onStreaming)
}

@Composable
private fun InSeason(season: List<CityEvent>, saved: Saved, onEvents: () -> Unit, modifier: Modifier) = Column(modifier) {
    SectionTitle(stringResource(Res.string.today_season)) { TextAction(stringResource(Res.string.see_events), onClick = onEvents) }
    season.forEachIndexed { i, event ->
        if (i > 0) HorizontalDivider(color = Cozy.colors.line)
        EventLine(event, saved = saved)
    }
}

/** The forecast's details and source. */
@Composable
private fun Forecast(answer: Answer<Weather>) {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Cozy.colors.line))
    Spacer(Modifier.height(14.dp))
    WeatherLine(answer)
}

@Composable
private fun WeatherLine(answer: Answer<Weather>) {
    val w = answer.value
    val details = buildList {
        add(stringResource(Res.string.weather_range, w.high.roundToInt(), w.low.roundToInt()))
        w.rainChance?.let { add(stringResource(Res.string.weather_rain, it)) }
        if (answer.saved) {
            val at = VancouverTime.now(answer.fetched)
            add(stringResource(Res.string.weather_saved, "${at.hour.toString().padStart(2, '0')}:${at.minute.toString().padStart(2, '0')}"))
        }
        add(w.source)
    }
    Text(details.joinToString(" · "), style = Cozy.data, color = Cozy.colors.inkSoft)
}

private val Sky.label
    get() = when (this) {
        Sky.Clear -> Res.string.sky_clear
        Sky.PartlyCloudy -> Res.string.sky_partly_cloudy
        Sky.Cloudy -> Res.string.sky_cloudy
        Sky.Fog -> Res.string.sky_fog
        Sky.Drizzle -> Res.string.sky_drizzle
        Sky.Rain -> Res.string.sky_rain
        Sky.Snow -> Res.string.sky_snow
        Sky.Thunder -> Res.string.sky_thunder
    }
