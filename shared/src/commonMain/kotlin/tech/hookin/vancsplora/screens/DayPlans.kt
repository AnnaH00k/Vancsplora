package tech.hookin.vancsplora.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDateTime
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.data.Saved
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.*
import tech.hookin.vancsplora.ui.map.GeoBounds
import tech.hookin.vancsplora.ui.map.GeoMap
import tech.hookin.vancsplora.ui.map.MapTitle
import tech.hookin.vancsplora.ui.map.Projection
import tech.hookin.vancsplora.ui.map.RouteMap
import tech.hookin.vancsplora.ui.map.routeBounds

/** Where to read more about a stop: what the plan itself does not repeat. */
class DaySources(catalogue: Catalogue?, events: List<CityEvent>) {
    val ideas = catalogue?.ideas.orEmpty().associateBy { it.id }
    val trips = catalogue?.trips.orEmpty().associateBy { it.id }
    val events = events.associateBy { it.id }
}

private val PlanTheme.label: StringResource
    get() = when (this) {
        PlanTheme.Trip -> Res.string.theme_trip
        PlanTheme.Outdoors -> Res.string.theme_outdoors
        PlanTheme.Culture -> Res.string.theme_culture
        PlanTheme.Food -> Res.string.theme_food
        PlanTheme.Cosy -> Res.string.theme_cosy
        PlanTheme.NightOut -> Res.string.theme_night_out
        PlanTheme.Overnight -> Res.string.theme_overnight
        PlanTheme.Sunrise -> Res.string.theme_sunrise
    }

private fun clock(at: LocalDateTime) = at.time.toString().take(5)

/** "≈ $25 per person", "Free", or "From ≈ $25" when a stop does not say. */
@Composable
internal fun priceText(plan: DayPlan): String = when {
    !plan.pricesKnown && plan.high == 0 -> stringResource(Res.string.day_price_unknown)
    !plan.pricesKnown -> stringResource(Res.string.day_from_price, "${plan.low}")
    plan.high == 0 -> stringResource(Res.string.day_free)
    else -> stringResource(Res.string.today_price_person, if (plan.low == plan.high) "${plan.low}" else "${plan.low}–${plan.high}")
}

/** The way through a plan's stops. In town the lines run straight from one to the next: they show the order, not the streets. */
internal fun legsOf(plan: DayPlan, trip: Trip?, origin: GeoPoint): List<Leg> {
    if (trip != null) return trip.legs
    val points = plan.stops.mapNotNull { stop -> stop.point?.let { stop to it } }
    return points.mapIndexed { i, (stop, point) ->
        val from = if (i == 0) origin else points[i - 1].second
        Leg(if (Geo.km(from, point) <= WALKABLE_KM) TravelMode.Walk else TravelMode.Bus, stop.name, stop.travel, listOf(from, point))
    }.filter { it.path.first() != it.path.last() }
}

/**
 * The adventure, drawn from where the reader starts. Until there is one, the plain base map holds the space.
 * Names are drawn here rather than by [RouteMap], so one near the right edge can sit to the left of its stop.
 */
@Composable
internal fun AdventureMap(plan: DayPlan?, trip: Trip?, home: Home?, modifier: Modifier) {
    val origin = home?.point ?: Geo.DOWNTOWN
    val legs = remember(plan?.stops?.map { it.id }, trip, origin) { plan?.let { legsOf(it, trip, origin) }.orEmpty() }
    if (plan == null || legs.isEmpty()) {
        GeoMap(GeoBounds.METRO, "", modifier)
        return
    }
    val originName = stringResource(if (home != null) Res.string.today_map_home else Res.string.today_map_downtown)
    val away = home?.point?.takeIf { trip != null }
    val labels = remember(legs, originName) {
        listOf((away ?: legs.first().path.first()) to originName) + if (trip != null) routeStops(trip) else legs.map { it.path.last() to shortName(it.label) }
    }
    // The title keeps its own space, so it never hides where the way begins.
    val bounds = remember(legs, away) {
        (if (trip != null) routeBounds(legs, away) else GeoBounds.around(legs.flatMap { it.path })!!.padded(1.3)).belowTitle(0.2f)
    }
    val reduce = LocalReduceMotion.current
    val shown = remember(legs) { Animatable(if (reduce) 1f else 0f) }
    LaunchedEffect(legs, reduce) {
        // Names arrive as the line reaches its end, so the eye follows the journey first.
        if (reduce) shown.snapTo(1f) else shown.animateTo(1f, tween(durationMillis = 500, delayMillis = 1900))
    }
    val text = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold, color = Cozy.colors.ink)
    val halo = Cozy.colors.land
    Box(modifier) {
        RouteMap(
            legs = legs,
            description = if (trip != null) stringResource(Res.string.today_map_description, trip.name, originName, legs.joinToString(", ") { it.label })
            else stringResource(Res.string.day_map, plan.stops.joinToString(", ") { it.name }),
            modifier = Modifier.matchParentSize(),
            home = away,
            playKey = legs,
            bounds = bounds,
        )
        Canvas(Modifier.matchParentSize()) {
            val project = Projection(bounds, size)
            val gap = 10.dp.toPx()
            val taken = mutableListOf<Pair<Offset, Size>>()
            labels.asReversed().forEach { (point, name) ->
                val at = project(point)
                val measured = text.measure(name, style, maxLines = 1, softWrap = false)
                val w = measured.size.width.toFloat()
                val h = measured.size.height.toFloat()
                val x = if (at.x + gap + w > size.width - gap) at.x - gap - w else at.x + gap
                var y = (at.y - h / 2).coerceIn(4.dp.toPx(), size.height - h - 4.dp.toPx())
                // Stops round the corner from each other would write over each other's names.
                fun hits() = taken.any { (o, s) -> x < o.x + s.width && x + w > o.x && y < o.y + s.height && y + h > o.y }
                repeat(4) { if (hits()) y += h * 0.9f }
                if (hits() || y + h > size.height) return@forEach
                taken += Offset(x, y) to Size(w, h)
                val pad = 3.dp.toPx()
                drawRect(halo.copy(alpha = 0.78f * shown.value), Offset(x - pad, y), Size(w + 2 * pad, h))
                drawText(measured, topLeft = Offset(x, y), alpha = shown.value)
            }
        }
        val title = if (trip != null) stringResource(Res.string.today_map_title, trip.name) else stringResource(plan.theme.label)
        MapTitle(title, Modifier.align(Alignment.TopStart).padding(start = 16.dp, top = 18.dp, end = 16.dp))
    }
}

private fun shortName(name: String) = if (name.length <= 24) name else name.take(23).substringBeforeLast(' ').trimEnd(',', ' ', '-') + "..."

/** The adventure in words, beside or under its map. */
@Composable
internal fun AdventureWords(
    plan: DayPlan, night: Boolean, sources: DaySources, saved: Saved, begun: Boolean,
    onTrip: (String) -> Unit, onBegin: () -> Unit, onStop: () -> Unit, onDone: () -> Unit, onRoll: () -> Unit, modifier: Modifier,
) = Column(modifier) {
    val first = plan.stops.first()
    val trip = first.takeIf { it.kind == Stop.Kind.Trip }?.let { sources.trips[it.id] }
    Eyebrow(stringResource(if (night) Res.string.day_adventure_night else Res.string.day_adventure))
    Spacer(Modifier.height(6.dp))
    if (trip != null) {
        Text(trip.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        Text(trip.summary, style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.inkSoft)
        Spacer(Modifier.height(8.dp))
        Text(trip.travelSummary, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            listOf(stringResource(Res.string.day_leave, clock(first.start)), stringResource(Res.string.day_back, clock(first.end)), priceText(plan)).joinToString(" · "),
            style = Cozy.data, color = Cozy.colors.inkSoft,
        )
        TextAction(stringResource(Res.string.today_trip_open)) { onTrip(trip.id) }
    } else {
        Text(first.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(4.dp))
        Text(priceText(plan), style = Cozy.data, color = Cozy.colors.inkSoft)
        Spacer(Modifier.height(6.dp))
        plan.stops.forEachIndexed { i, stop -> StopRow(stop, sources, saved, open = i == 0) }
    }
    Spacer(Modifier.height(12.dp))
    BeginOrStop(begun, onBegin, onStop, onDone)
    if (trip == null) KeepPlan(plan, saved)
    // Rolling leaves whatever has begun alone, so it is offered either way.
    TextAction(stringResource(Res.string.day_roll), CozyIcons.Dice, onRoll)
}

/** One of the day's plans: what it is about, when, what it costs, and its stops in order. */
@Composable
internal fun PlanCard(plan: DayPlan, sources: DaySources, saved: Saved, begun: Boolean, onBegin: () -> Unit, onStop: () -> Unit, onDone: () -> Unit, modifier: Modifier = Modifier) = Column(modifier) {
    SectionTitle(stringResource(plan.theme.label))
    Spacer(Modifier.height(8.dp))
    Text(
        stringResource(Res.string.day_span, clock(plan.start), clock(plan.end)) + " · " + priceText(plan),
        style = Cozy.data, color = Cozy.colors.inkSoft,
    )
    plan.stops.forEach { StopRow(it, sources, saved) }
    Spacer(Modifier.height(10.dp))
    BeginOrStop(begun, onBegin, onStop, onDone, quiet = true)
    KeepPlan(plan, saved)
}

@Composable
private fun BeginOrStop(begun: Boolean, onBegin: () -> Unit, onStop: () -> Unit, onDone: () -> Unit, quiet: Boolean = false) {
    val label = stringResource(Res.string.day_begin)
    when {
        begun -> {
            Text(stringResource(Res.string.day_begun), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            if (quiet) SecondaryButton(stringResource(Res.string.log_did_it), onClick = onDone) else PrimaryButton(stringResource(Res.string.log_did_it), onClick = onDone)
            TextAction(stringResource(Res.string.day_stop), CozyIcons.Clear, onStop)
        }
        quiet -> SecondaryButton(label, onClick = onBegin)
        else -> PrimaryButton(label, onClick = onBegin)
    }
}

/** Puts a plan with its stops into the profile, or takes it out. */
@Composable
private fun KeepPlan(plan: DayPlan, saved: Saved) {
    val kept = plan in saved
    TextAction(stringResource(if (kept) Res.string.saved_plan_kept else Res.string.saved_plan_keep), if (kept) CozyIcons.Check else CozyIcons.Star) { saved.togglePlan(plan) }
}

@Composable
internal fun KeepIdea(id: String, saved: Saved) {
    val kept = id in saved.ideas
    TextAction(stringResource(if (kept) Res.string.saved_kept else Res.string.saved_keep), if (kept) CozyIcons.Check else CozyIcons.Star) { saved.toggleIdea(id) }
}

/** A plan that is over and was begun: did it happen? */
@Composable
internal fun HowWasIt(plan: DayPlan, onDone: () -> Unit, onNot: () -> Unit) = CozyCard {
    Eyebrow(stringResource(Res.string.log_ask))
    Spacer(Modifier.height(6.dp))
    Text(plan.stops.joinToString(", ") { it.name }, style = MaterialTheme.typography.titleLarge)
    Spacer(Modifier.height(4.dp))
    Text(stringResource(Res.string.log_ask_body), style = MaterialTheme.typography.bodyMedium, color = Cozy.colors.inkSoft)
    Spacer(Modifier.height(10.dp))
    PrimaryButton(stringResource(Res.string.log_did_it), onClick = onDone)
    TextAction(stringResource(Res.string.log_did_not), CozyIcons.Clear, onNot)
}

/** Time, name and place of a stop. A tap shows what it is, a tip, and the page behind it. */
@Composable
private fun StopRow(stop: Stop, sources: DaySources, saved: Saved, open: Boolean = false) {
    var shown by rememberSaveable(stop.id) { mutableStateOf(open) }
    val idea = sources.ideas[stop.id]
    val event = sources.events[stop.id]
    val soft = Cozy.colors.inkSoft
    Column {
        Row(
            Modifier.fillMaxWidth().clickable(
                onClickLabel = stringResource(if (shown) Res.string.day_less else Res.string.day_more), role = Role.Button,
            ) { shown = !shown }.heightIn(min = 48.dp).padding(vertical = 10.dp),
        ) {
            Text(clock(stop.start), Modifier.width(60.dp.withText()).padding(top = 1.dp), style = Cozy.data, color = Cozy.colors.ink)
            Column(Modifier.weight(1f)) {
                Text(stop.name, style = MaterialTheme.typography.titleSmall)
                Text(
                    listOfNotNull(
                        stop.area, stringResource(Res.string.day_way, stop.travel),
                        stringResource(Res.string.today_hours_may_differ).takeIf { stop.hoursMayDiffer },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = soft,
                )
                if (shown) {
                    (idea?.summary ?: event?.summary)?.takeIf { it.isNotBlank() }?.let {
                        Spacer(Modifier.height(6.dp))
                        Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 6, overflow = TextOverflow.Ellipsis)
                    }
                    idea?.tip?.let {
                        Spacer(Modifier.height(4.dp))
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = soft)
                    }
                    event?.let { Text(stringResource(Res.string.event_listed_by, it.source), style = MaterialTheme.typography.bodySmall, color = soft) }
                }
            }
        }
        if (shown) {
            val link = idea?.links?.firstOrNull()?.let { it.label to it.url } ?: event?.let { stringResource(Res.string.official_page) to it.url }
            idea?.let { Box(Modifier.padding(start = 60.dp.withText())) { KeepIdea(it.id, saved) } }
            link?.let { (label, url) -> webAddress(url)?.let { Box(Modifier.padding(start = 60.dp.withText())) { LinkAction(label, it) } } }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Cozy.colors.line))
    }
}
