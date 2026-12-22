package tech.hookin.vancsplora.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.number
import org.jetbrains.compose.resources.stringArrayResource
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.AppConfig
import tech.hookin.vancsplora.VancouverTime
import tech.hookin.vancsplora.data.*
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.*
import tech.hookin.vancsplora.ui.map.GeoBounds
import tech.hookin.vancsplora.ui.map.GeoMap
import tech.hookin.vancsplora.ui.map.Projection
import tech.hookin.vancsplora.ui.map.RouteMap
import tech.hookin.vancsplora.ui.map.routeBounds

@Composable
fun TodayScreen(
    saved: Saved,
    live: Live,
    onTrip: (String) -> Unit,
    onTrips: () -> Unit,
    onEvents: () -> Unit,
    onPlaces: () -> Unit,
    onSteps: () -> Unit,
    onHome: () -> Unit,
) {
    val now = remember { VancouverTime.now() }
    val wide = LocalWide.current
    val trip = Bundled.trips.current()?.let { weeklyTrip(it, now.date) }
    val places = Bundled.places.current().orEmpty()
    val origin = saved.origin
    val near = remember(places, origin, now) { openNear(places, origin, now) }
    val steps = Bundled.steps.current().orEmpty().filter { it.track == Track.Everyone }
    val season = sectionEvents(Bundled.events.current().orEmpty(), now.date).flatMap { it.second }.take(3)
    val weather by produceState<Answer<Weather>?>(null, live) { value = live.weather() }

    val words: @Composable (Modifier) -> Unit = { m -> if (trip != null) TripWords(trip, now, onTrip, onTrips, m) }
    val nearHome: @Composable () -> Unit = { NearHome(near, saved.home, now, onPlaces, onHome) }

    Page {
        item("header") { Header(now, weather?.value) }
        if (wide) {
            block(top = 4, key = "hero") {
                Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                    TripMap(trip, saved.home, Modifier.weight(1.2f).height(440.dp).clip(MaterialTheme.shapes.small))
                    Column(Modifier.weight(1f)) {
                        words(Modifier.padding(top = 4.dp))
                        Spacer(Modifier.height(32.dp))
                        nearHome()
                    }
                }
            }
            block(top = 44, key = "more") {
                Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                    NextStep(steps, saved.steps, onSteps, Modifier.weight(1f))
                    // Half a page is too narrow for the events page's two-column rows.
                    CompositionLocalProvider(LocalWide provides false) {
                        InSeason(season, onEvents, Modifier.weight(1.2f))
                    }
                }
            }
        } else {
            item("map") { TripMap(trip, saved.home, Modifier.fillMaxWidth().height(300.dp)) }
            block(top = 20, key = "trip") { words(Modifier) }
            block(top = 30, key = "near") { nearHome() }
            block(top = 34, key = "step") { NextStep(steps, saved.steps, onSteps, Modifier.fillMaxWidth()) }
            block(top = 30, key = "season") { InSeason(season, onEvents, Modifier.fillMaxWidth()) }
        }
        block(top = 36, key = "about") { Footer(weather) }
    }
}

/** Date at the left and the weather now at the right, both in the timetable voice. */
@Composable
private fun Header(now: LocalDateTime, weather: Weather?) {
    val days = stringArrayResource(Res.array.weekdays)
    val months = stringArrayResource(Res.array.months)
    // On the web the arrays arrive a moment after the first frame.
    val day = days.getOrNull(now.dayOfWeek.ordinal).orEmpty()
    val month = months.getOrNull(now.month.number - 1).orEmpty()
    val date = if (day.isEmpty() || month.isEmpty()) "" else stringResource(Res.string.date_line, day, month, now.day)
    Row(
        Modifier.widthIn(max = 1000.dp).fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars)
            .padding(horizontal = 20.dp).heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(date.uppercase(), Modifier.weight(1f), style = Cozy.data, color = Cozy.colors.inkSoft)
        weather?.let {
            Text(
                stringResource(Res.string.weather_now, it.temperature.roundToInt(), stringResource(it.sky.label)).uppercase(),
                style = Cozy.data,
                color = Cozy.colors.inkSoft,
                textAlign = TextAlign.End,
            )
        }
    }
}

/**
 * This week's trip, drawn from where the reader starts. Until the trips load, the plain base map holds the space.
 * Stop names are drawn here rather than by [RouteMap], so a name near the right edge can sit to the left of its stop.
 */
@Composable
private fun TripMap(trip: Trip?, home: Home?, modifier: Modifier) {
    if (trip == null || trip.legs.isEmpty()) {
        GeoMap(GeoBounds.METRO, "", modifier)
        return
    }
    val start = trip.legs.first().path.firstOrNull() ?: Geo.DOWNTOWN
    val originName = stringResource(if (home != null) Res.string.today_map_home else Res.string.today_map_downtown)
    val labels = listOf((home?.point ?: start) to originName) + routeStops(trip)
    // The same box RouteMap fits, so the names land on its stops.
    val bounds = remember(trip.id, home?.point) { routeBounds(trip.legs, home?.point) }
    val reduce = LocalReduceMotion.current
    val shown = remember(trip.id, home?.point) { Animatable(if (reduce) 1f else 0f) }
    LaunchedEffect(trip.id, home?.point, reduce) {
        // Names arrive as the line reaches its end, so the eye follows the journey first.
        if (reduce) shown.snapTo(1f) else shown.animateTo(1f, tween(durationMillis = 500, delayMillis = 1900))
    }
    val text = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold, color = Cozy.colors.ink)
    val halo = Cozy.colors.paper
    Box(modifier) {
        RouteMap(
            legs = trip.legs,
            description = stringResource(Res.string.today_map_description, trip.name, originName, trip.legs.joinToString(", ") { it.label }),
            modifier = Modifier.matchParentSize(),
            home = home?.point,
            playKey = trip.id to home?.point,
        )
        Canvas(Modifier.matchParentSize()) {
            val project = Projection(bounds, size)
            val gap = 10.dp.toPx()
            labels.forEach { (point, name) ->
                val at = project(point)
                val measured = text.measure(name, style, maxLines = 1, softWrap = false)
                val w = measured.size.width.toFloat()
                val h = measured.size.height.toFloat()
                val x = if (at.x + gap + w > size.width - gap) at.x - gap - w else at.x + gap
                val y = (at.y - h / 2).coerceIn(4.dp.toPx(), size.height - h - 4.dp.toPx())
                val pad = 3.dp.toPx()
                drawRect(halo.copy(alpha = 0.78f * shown.value), Offset(x - pad, y), Size(w + 2 * pad, h))
                drawText(measured, topLeft = Offset(x, y), alpha = shown.value)
            }
        }
    }
}

@Composable
private fun TripWords(trip: Trip, now: LocalDateTime, onTrip: (String) -> Unit, onTrips: () -> Unit, modifier: Modifier) =
    Column(modifier) {
        Eyebrow(stringResource(if (VancouverTime.isWeekend(now)) Res.string.today_weekend_title else Res.string.today_next_weekend_title))
        Spacer(Modifier.height(6.dp))
        Text(trip.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        Text(trip.travelSummary, style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.inkSoft)
        Spacer(Modifier.height(6.dp))
        val (hours, minutes) = travelParts(trip.travelMinutes)
        Text(
            when {
                hours == null -> stringResource(Res.string.today_time_minutes, minutes)
                minutes == "00" -> stringResource(Res.string.today_time_whole_hours, hours)
                else -> stringResource(Res.string.today_time_hours, hours, minutes)
            },
            style = Cozy.data,
            color = Cozy.colors.inkSoft,
        )
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            PrimaryButton(stringResource(Res.string.today_trip_open)) { onTrip(trip.id) }
            trip.price?.let {
                Text(
                    stringResource(if (it.forTwo) Res.string.today_price_two else Res.string.today_price_person, priceRange(it)),
                    style = Cozy.data,
                    color = Cozy.colors.ink,
                )
            }
        }
        TextAction(stringResource(Res.string.see_trips), onClick = onTrips)
    }

/** The nearest pools, rinks and places with known hours, as a timetable: distance, name, open or not. */
@Composable
private fun NearHome(near: List<NearPlace>, home: Home?, now: LocalDateTime, onPlaces: () -> Unit, onHome: () -> Unit) = Column {
    SectionTitle(stringResource(if (home != null) Res.string.today_near_home else Res.string.today_near_downtown)) {
        TextAction(stringResource(Res.string.today_near_map), onClick = onPlaces)
    }
    near.forEach { item ->
        val (text, color) = statusWords(item.status, now)
        DataRow(
            lead = stringResource(Res.string.today_km, kmFigure(item.km)),
            title = item.place.name,
            sub = if (item.status.mayDiffer) stringResource(Res.string.today_hours_may_differ) else item.place.area ?: item.place.city,
            trail = text,
            trailColor = color,
            leadWidth = 72,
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

/** Words carry the meaning; the colour only repeats it. */
@Composable
private fun statusWords(status: PlaceStatus, now: LocalDateTime): Pair<String, Color> {
    val c = Cozy.colors
    val at = status.changes
    val time = at?.time?.toString()?.take(5).orEmpty()
    return when {
        status.open && at == null -> stringResource(Res.string.today_open_all_day) to c.go
        status.open && closingSoon(status, now) -> stringResource(Res.string.today_closes, time) to c.wait
        status.open -> stringResource(Res.string.today_open_to, time) to c.go
        at == null -> stringResource(Res.string.today_closed) to c.inkSoft
        at.date == now.date -> stringResource(Res.string.today_opens, time) to c.inkSoft
        else -> {
            val day = stringArrayResource(Res.array.weekdays).getOrNull(at.dayOfWeek.ordinal).orEmpty()
            stringResource(Res.string.today_opens_day, day, time) to c.inkSoft
        }
    }
}

@Composable
private fun NextStep(steps: List<Step>, done: Set<String>, onSteps: () -> Unit, modifier: Modifier) = CozyCard(modifier) {
    val next = steps.firstOrNull { it.id !in done }
    Eyebrow(stringResource(Res.string.today_next_step))
    Spacer(Modifier.height(6.dp))
    Text(next?.title ?: stringResource(Res.string.today_all_done), style = MaterialTheme.typography.titleLarge)
    if (next != null) {
        Spacer(Modifier.height(6.dp))
        Text(next.summary, style = MaterialTheme.typography.bodyMedium, color = Cozy.colors.inkSoft)
    }
    Spacer(Modifier.height(16.dp))
    Progress(steps.count { it.id in done }, steps.size)
    Spacer(Modifier.height(4.dp))
    TextAction(stringResource(Res.string.see_steps), onClick = onSteps)
}

@Composable
private fun InSeason(season: List<CityEvent>, onEvents: () -> Unit, modifier: Modifier) = Column(modifier) {
    SectionTitle(stringResource(Res.string.today_season)) { TextAction(stringResource(Res.string.see_events), onClick = onEvents) }
    season.forEachIndexed { i, event ->
        if (i > 0) HorizontalDivider(color = Cozy.colors.line)
        EventLine(event)
    }
}

/** The forecast's details and source, then the promise about privacy. Nothing about weather when there is none. */
@Composable
private fun Footer(answer: Answer<Weather>?) {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Cozy.colors.line))
    Spacer(Modifier.height(14.dp))
    answer?.let { WeatherLine(it); Spacer(Modifier.height(12.dp)) }
    Text(stringResource(Res.string.about_line), style = MaterialTheme.typography.bodySmall, color = Cozy.colors.inkSoft)
    LinkAction(stringResource(Res.string.privacy), AppConfig.privacyUrl)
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
