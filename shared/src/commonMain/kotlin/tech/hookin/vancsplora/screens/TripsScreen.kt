package tech.hookin.vancsplora.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.Month
import kotlinx.datetime.number
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringArrayResource
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.VancouverTime
import tech.hookin.vancsplora.data.*
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.*
import tech.hookin.vancsplora.ui.map.MapLabel
import tech.hookin.vancsplora.ui.map.RouteMap

val TripTag.label: StringResource
    get() = when (this) {
        TripTag.Surf -> Res.string.tag_surf
        TripTag.CarFree -> Res.string.tag_carfree
        TripTag.DayTrip -> Res.string.tag_short
        TripTag.Snow -> Res.string.tag_snow
        TripTag.Hiking -> Res.string.tag_hiking
        TripTag.Beach -> Res.string.tag_beach
        TripTag.Culture -> Res.string.tag_culture
        TripTag.Wildlife -> Res.string.tag_wildlife
    }

private val Season.label: StringResource
    get() = when (this) {
        Season.Spring -> Res.string.season_spring
        Season.Summer -> Res.string.season_summer
        Season.Autumn -> Res.string.season_autumn
        Season.Winter -> Res.string.season_winter
    }

private val Nights.label: StringResource
    get() = when (this) {
        Nights.None -> Res.string.nights_none
        Nights.One -> Res.string.nights_one
        Nights.TwoOrMore -> Res.string.nights_two_or_more
    }

// ---- List ----

@Composable
fun TripsScreen(saved: Saved, onOpen: (String) -> Unit) {
    var filter by rememberSaveable(stateSaver = TripFilter.Saver) { mutableStateOf(TripFilter()) }
    var showMore by rememberSaveable { mutableStateOf(false) }
    val season = remember { seasonOf(VancouverTime.now().date) }
    val origin = saved.origin
    val all = LocalAtlas.current.trips()
    val trips = remember(all, filter, saved.trips, season, origin) { all?.pick(filter, saved.trips, season, origin) }
    val wide = LocalWide.current
    val reduce = LocalReduceMotion.current
    val title = stringResource(Res.string.trips_title)
    val intro = stringResource(Res.string.trips_intro)
    val eyebrow = stringResource(if (saved.home != null) Res.string.trips_eyebrow_home else Res.string.trips_eyebrow_downtown)
    val originLabel = stringResource(if (saved.home != null) Res.string.map_label_home else Res.string.map_label_downtown)
    val shown = trips.orEmpty().map { it.id }.toSet()
    val description = stringResource(Res.string.trips_map_description, shown.size, all.orEmpty().count { it.id in saved.trips })
    Page {
        pageHeader(title, intro, eyebrow, art = all?.let { list ->
            { m -> TripsOverviewMap(list, shown, saved.trips, origin, originLabel, description, onOpen, m) }
        })
        block(top = 14) {
            QuickFilters(filter) { filter = it }
            PriceFilter(filter) { filter = it }
            MoreToggle(showMore, filter.hiddenCount) { showMore = !showMore }
            if (showMore) MoreFilters(filter) { filter = it }
        }
        block(top = 6) {
            when {
                trips == null -> Text(stringResource(Res.string.loading), style = MaterialTheme.typography.bodyLarge)
                trips.isEmpty() -> EmptyTrips(filter, saved.trips) { filter = TripFilter() }
                else -> ResultLine(trips.size, filter.isActive) { filter = TripFilter() }
            }
        }
        if (wide && !trips.isNullOrEmpty()) block(top = 10, key = "columns") { ColumnHeads() }
        items(trips.orEmpty(), key = { it.id }) { trip ->
            Box(
                (if (reduce) Modifier else Modifier.animateItem())
                    .widthIn(max = 1000.dp).fillMaxWidth().padding(horizontal = 20.dp),
            ) {
                TripRow(trip, trip.minutesFrom(origin), trip.id in saved.trips, wide, { saved.toggleTrip(trip.id) }, { onOpen(trip.id) })
            }
        }
    }
}

/** The few choices most people start with. */
@Composable
private fun QuickFilters(filter: TripFilter, onChange: (TripFilter) -> Unit) = ChipRow {
    val dayTrip = filter.nights == Nights.None
    Chip(stringResource(Res.string.tag_short), dayTrip) { onChange(filter.copy(nights = if (dayTrip) null else Nights.None)) }
    TripFilter.QUICK_TAGS.forEach { tag ->
        Chip(stringResource(tag.label), tag in filter.tags) { onChange(filter.toggle(tag)) }
    }
    Chip(stringResource(Res.string.trips_filter_saved), filter.savedOnly) { onChange(filter.copy(savedOnly = !filter.savedOnly)) }
}

/** Cost is what most people ask first after time, so it is always on screen. */
@Composable
private fun PriceFilter(filter: TripFilter, onChange: (TripFilter) -> Unit) = Row(
    Modifier.padding(top = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(16.dp),
) {
    Text(stringResource(Res.string.trips_filter_price), style = Cozy.data, color = Cozy.colors.inkSoft)
    Box(Modifier.selectableGroup()) {
        ChipRow {
            Chip(stringResource(Res.string.trips_filter_any), filter.maxPrice == null, single = true) { onChange(filter.copy(maxPrice = null)) }
            TripFilter.PRICE_CAPS.forEach { cap ->
                Chip(stringResource(Res.string.trips_filter_under, cap), filter.maxPrice == cap, single = true) { onChange(filter.copy(maxPrice = cap)) }
            }
        }
    }
}

@Composable
private fun MoreToggle(open: Boolean, active: Int, onClick: () -> Unit) {
    val label = when {
        open -> stringResource(Res.string.trips_filter_fewer)
        active > 0 -> stringResource(Res.string.trips_filter_more_active, active)
        else -> stringResource(Res.string.trips_filter_more)
    }
    Row(
        Modifier.clip(MaterialTheme.shapes.small).clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = Cozy.colors.leather)
        // The arrow points down to open and up to close.
        Icon(CozyIcons.Arrow, null, Modifier.size(18.dp).rotate(if (open) -90f else 90f), tint = Cozy.colors.leather)
    }
}

@Composable
private fun MoreFilters(filter: TripFilter, onChange: (TripFilter) -> Unit) {
    val wide = LocalWide.current
    val groups: List<@Composable () -> Unit> = listOf(
        {
            FilterGroup(stringResource(Res.string.trips_filter_about)) {
                TripFilter.MORE_TAGS.forEach { tag ->
                    Chip(stringResource(tag.label), tag in filter.tags) { onChange(filter.toggle(tag)) }
                }
            }
        },
        {
            ChoiceGroup(stringResource(Res.string.trips_filter_season), Season.entries, filter.season, { stringResource(it.label) }) {
                onChange(filter.copy(season = it))
            }
        },
        {
            ChoiceGroup(stringResource(Res.string.trips_filter_nights), Nights.entries, filter.nights, { stringResource(it.label) }) {
                onChange(filter.copy(nights = it))
            }
        },
        {
            ChoiceGroup(
                stringResource(Res.string.trips_filter_travel), TripFilter.TRAVEL_LIMITS, filter.maxMinutes,
                { stringResource(Res.string.trips_filter_travel_max, it / 60) },
            ) { onChange(filter.copy(maxMinutes = it)) }
        },
    )
    groups.chunked(if (wide) 2 else 1).forEach { row ->
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            row.forEach { group -> Box(Modifier.weight(1f)) { group() } }
            if (wide && row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
    Spacer(Modifier.height(10.dp))
}

@Composable
private fun FilterGroup(title: String, chips: @Composable () -> Unit) = Column {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.labelLarge, color = Cozy.colors.inkSoft)
    ChipRow(chips)
}

/** Pick one, with "Any" to undo it. */
@Composable
private fun <T : Any> ChoiceGroup(title: String, options: List<T>, chosen: T?, label: @Composable (T) -> String, onPick: (T?) -> Unit) =
    Box(Modifier.selectableGroup()) {
        FilterGroup(title) {
            Chip(stringResource(Res.string.trips_filter_any), chosen == null, single = true) { onPick(null) }
            options.forEach { Chip(label(it), it == chosen, single = true) { onPick(it) } }
        }
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResultLine(count: Int, filtered: Boolean, onClear: () -> Unit) = FlowRow(
    horizontalArrangement = Arrangement.spacedBy(16.dp),
    itemVerticalAlignment = Alignment.CenterVertically,
) {
    val text = pluralStringResource(Res.plurals.trips_count, count, count)
    Text(
        if (filtered) text else "$text. ${stringResource(Res.string.trips_season_first)}",
        style = MaterialTheme.typography.bodyMedium, color = Cozy.colors.inkSoft,
    )
    if (filtered) TextAction(stringResource(Res.string.filter_clear), CozyIcons.Clear, onClear)
}

@Composable
private fun EmptyTrips(filter: TripFilter, saved: Set<String>, onClear: () -> Unit) {
    val noneSaved = filter.savedOnly && saved.isEmpty()
    Text(stringResource(if (noneSaved) Res.string.trips_none_saved else Res.string.trips_empty), style = MaterialTheme.typography.bodyLarge)
    TextAction(stringResource(Res.string.filter_clear), CozyIcons.Clear, onClear)
}

/** Timetable headings over the wide list. */
@Composable
private fun ColumnHeads() {
    val style = Cozy.eyebrow
    val c = Cozy.colors.inkSoft
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.Bottom) {
        Text(stringResource(Res.string.trips_col_time).uppercase(), Modifier.width(TIME_WIDTH.withText()), style = style, color = c)
        Text(stringResource(Res.string.trips_col_trip).uppercase(), Modifier.weight(1f), style = style, color = c)
        Text(stringResource(Res.string.trips_col_cost).uppercase(), Modifier.width(COST_WIDTH), style = style, color = c)
        Text(stringResource(Res.string.trips_col_season).uppercase(), Modifier.width(SEASON_WIDTH), style = style, color = c)
        Spacer(Modifier.width(SAVE_WIDTH))
    }
    Box(Modifier.fillMaxWidth().height(2.dp).background(Cozy.colors.ink))
}

private val TIME_WIDTH = 76.dp
private val PHONE_TIME_WIDTH = 58.dp
private val COST_WIDTH = 180.dp
private val SEASON_WIDTH = 210.dp
private val SAVE_WIDTH = 64.dp

/**
 * One trip as a timetable line: time from the reader's origin in mono at the left, name and one line, then cost and
 * season. On phones cost and season sit under the name.
 */
@Composable
private fun TripRow(trip: Trip, minutes: Int, saved: Boolean, wide: Boolean, onSave: () -> Unit, onOpen: () -> Unit) {
    val c = Cozy.colors
    val price = trip.price?.let { priceLine(it) }
    val season = seasonWords(trip.seasons)
    Column {
        if (!wide) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        Row(verticalAlignment = Alignment.Top) {
            Row(
                Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = stringResource(Res.string.trip_open), onClick = onOpen)
                    .padding(vertical = 14.dp),
            ) {
                Text(durationText(minutes), Modifier.width((if (wide) TIME_WIDTH else PHONE_TIME_WIDTH).withText()).padding(top = 3.dp), style = Cozy.data, color = c.ink)
                Column(Modifier.weight(1f)) {
                    Text(trip.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        trip.summary, style = MaterialTheme.typography.bodyMedium, color = c.inkSoft,
                        maxLines = if (wide) 1 else 2, overflow = TextOverflow.Ellipsis,
                    )
                    if (!wide) {
                        Spacer(Modifier.height(6.dp))
                        Text(listOfNotNull(price, season).joinToString(" · "), style = Cozy.data, color = c.ink)
                    }
                }
                if (wide) {
                    Spacer(Modifier.width(12.dp))
                    Text(price.orEmpty(), Modifier.width(COST_WIDTH).padding(top = 3.dp), style = Cozy.data, color = c.ink)
                    Text(season, Modifier.width(SEASON_WIDTH).padding(top = 3.dp), style = Cozy.data, color = c.ink)
                }
            }
            SaveToggle(trip.name, saved, onSave, Modifier.width(SAVE_WIDTH).padding(top = 4.dp))
        }
        if (wide) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    }
}

/** A diamond, like the saved pins on the map, with "Save" or "Saved" under it, so the state is never colour alone. */
@Composable
private fun SaveToggle(name: String, saved: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val spoken = stringResource(Res.string.trip_save_spoken, name)
    Column(
        modifier.clip(MaterialTheme.shapes.small).toggleable(saved, role = Role.Checkbox, onValueChange = { onToggle() })
            .semantics(mergeDescendants = true) { contentDescription = spoken }.heightIn(min = 48.dp).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SaveMark(saved)
        Text(
            stringResource(if (saved) Res.string.trip_saved else Res.string.trip_save),
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = if (saved) FontWeight.Bold else FontWeight.Medium),
            color = if (saved) Cozy.colors.ink else Cozy.colors.inkSoft,
        )
    }
}

/** "≈ $19–20 per person", or "for two". */
@Composable
private fun priceLine(price: PriceEstimate): String =
    stringResource(if (price.forTwo) Res.string.trip_row_price_two else Res.string.trip_row_price, priceFigures(price.low, price.high))

/** "55 min", "2 h", "1 h 40". */
@Composable
internal fun durationText(minutes: Int): String {
    val (h, m) = hoursAndMinutes(minutes)
    return when {
        h == 0 -> stringResource(Res.string.duration_minutes, m)
        m == 0 -> stringResource(Res.string.duration_hours, h)
        else -> stringResource(Res.string.duration_hours_minutes, h, m.toString().padStart(2, '0'))
    }
}

/** A whole journey, rounded, since ferries and traffic make anything finer false: "50 min", "6.5 h". */
@Composable
private fun aboutText(minutes: Int): String =
    if (minutes < 60) durationText(minutes)
    else stringResource(Res.string.duration_about_hours, hoursText(halfHours(minutes)))

@Composable
private fun seasonWords(seasons: Set<Season>): String {
    if (seasons.size == Season.entries.size) return stringResource(Res.string.season_all)
    val names = mutableListOf<String>()
    for (season in Season.entries) if (season in seasons) names += stringResource(season.label)
    return names.joinToString(", ")
}

@Composable
private fun nightsWords(nights: Int): String =
    if (nights == 0) stringResource(Res.string.nights_none) else pluralStringResource(Res.plurals.nights_count, nights, nights)

// ---- Detail ----

@Composable
fun TripDetailScreen(id: String, saved: Saved, live: Live, onBack: () -> Unit) {
    val trips = LocalAtlas.current.trips()
    val trip = trips?.firstOrNull { it.id == id }
    val wide = LocalWide.current
    Page {
        when {
            trip != null -> tripDetail(trip, wide, saved, live, onBack)
            else -> block {
                Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
                BackButton(onBack, Modifier.padding(top = 12.dp))
                Spacer(Modifier.height(12.dp))
                if (trips == null) Text(stringResource(Res.string.loading), style = MaterialTheme.typography.bodyLarge)
                else UnknownTrip(onBack)
            }
        }
    }
}

private fun LazyListScope.tripDetail(trip: Trip, wide: Boolean, saved: Saved, live: Live, onBack: () -> Unit) {
    if (wide) {
        item("top") {
            Row(
                Modifier.widthIn(max = 1000.dp).fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars)
                    .padding(horizontal = 20.dp).padding(top = 28.dp),
                horizontalArrangement = Arrangement.spacedBy(40.dp),
            ) {
                Column(Modifier.weight(1.1f)) {
                    Box(Modifier.fillMaxWidth().height(380.dp).clip(MaterialTheme.shapes.medium)) {
                        TripRouteMap(trip, saved, Modifier.matchParentSize())
                        BackButton(onBack, Modifier.align(Alignment.TopStart).padding(12.dp))
                    }
                    Spacer(Modifier.height(28.dp))
                    Journey(trip, saved)
                }
                Column(Modifier.weight(1f)) {
                    Heading(trip)
                    Spacer(Modifier.height(28.dp))
                    trip.price?.let { Costs(it); Spacer(Modifier.height(22.dp)) }
                    SaveButton(trip, saved)
                    Spacer(Modifier.height(30.dp))
                    Highlights(trip)
                    Tips(trip)
                }
            }
        }
    } else {
        item("map") {
            Box(Modifier.fillMaxWidth().height(320.dp)) {
                TripRouteMap(trip, saved, Modifier.matchParentSize())
                BackButton(onBack, Modifier.align(Alignment.TopStart).windowInsetsPadding(WindowInsets.statusBars).padding(12.dp))
            }
        }
        block(top = 22) { Heading(trip) }
        block(top = 26) { Journey(trip, saved) }
        trip.price?.let { price -> block(top = 22) { Costs(price) } }
        block(top = 22) { SaveButton(trip, saved) }
        block(top = 30) { Highlights(trip); Tips(trip) }
    }
    trip.surf?.let { surf -> block(top = 30) { SurfSection(surf, live, wide) } }
    block(top = 30) {
        Section(Res.string.trip_links)
        Text(stringResource(Res.string.trip_links_note), style = MaterialTheme.typography.bodyMedium, color = Cozy.colors.inkSoft)
        trip.links.forEach { LinkAction(it.label, it.url) }
        Spacer(Modifier.height(8.dp))
        CheckedLine(trip.checked)
    }
}

@Composable
private fun TripRouteMap(trip: Trip, saved: Saved, modifier: Modifier) {
    val home = saved.home
    val from = stringResource(if (home != null) Res.string.trip_map_from_home else Res.string.trip_map_from_downtown)
    val description = stringResource(
        Res.string.trip_map_description, from, trip.name, trip.legs.joinToString(stringResource(Res.string.trip_map_then)) { it.label },
    )
    val end = trip.legs.lastOrNull()?.path?.lastOrNull() ?: trip.point
    // Downtown needs no name: every journey starts there, and the strip below says so.
    val homeLabel = stringResource(Res.string.map_label_home)
    val labels = listOfNotNull(end?.let { MapLabel(it, trip.name) }, home?.let { MapLabel(it.point, homeLabel) })
    RouteMap(trip.legs, description, modifier, home = home?.point, labels = labels, playKey = trip.id)
}

/** Sits over the map, so it gets its own paper ground. */
@Composable
private fun BackButton(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(Res.string.back)
    Box(
        modifier.size(48.dp).clip(MaterialTheme.shapes.small).background(Cozy.colors.paper)
            .clickable(role = Role.Button, onClick = onBack).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(CozyIcons.Arrow, null, Modifier.size(22.dp).rotate(180f), tint = Cozy.colors.ink)
    }
}

@Composable
private fun Heading(trip: Trip) {
    val parts = trip.tags.filter { it != TripTag.DayTrip }.take(2).map { stringResource(it.label) } +
        nightsWords(trip.nights) + seasonWords(trip.seasons)
    Eyebrow(parts.joinToString(" · ").uppercase())
    Spacer(Modifier.height(6.dp))
    Text(trip.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.displaySmall.copy(fontSize = 40.sp, lineHeight = 42.sp))
    Spacer(Modifier.height(10.dp))
    Text(trip.summary, style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.inkSoft)
}

@Composable
private fun Journey(trip: Trip, saved: Saved) {
    val toDowntown = minutesToDowntown(saved.origin)
    val total = trip.minutesFrom(saved.origin)
    SectionTitle(
        stringResource(if (saved.home != null) Res.string.trip_journey_home else Res.string.trip_journey_downtown, aboutText(total)),
    )
    Spacer(Modifier.height(14.dp))
    val rows = buildList {
        toDowntown?.let {
            add(JourneyRow(null, stringResource(Res.string.trip_leg_downtown), stringResource(Res.string.trip_leg_downtown_note), durationText(it)))
        }
        trip.legs.forEach { add(JourneyRow(it.mode, it.label, null, durationText(it.minutes))) }
        add(JourneyRow(null, trip.name, null, null, last = true))
    }
    JourneyDiagram(rows)
    if (trip.travelSteps.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        Text(stringResource(Res.string.trip_steps), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(4.dp))
        trip.travelSteps.forEachIndexed { i, step -> NumberedLine(i + 1, step) }
    }
}

@Composable
private fun Costs(price: PriceEstimate) {
    val c = Cozy.colors
    SectionTitle(stringResource(Res.string.trip_costs)) {
        Text(stringResource(if (price.forTwo) Res.string.trip_for_two else Res.string.trip_per_person), style = Cozy.data, color = c.inkSoft)
    }
    price.lines.forEach { line ->
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.Top) {
            Text(line.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.width(16.dp))
            Text(money(line.low, line.high), Modifier.padding(top = 2.dp), style = Cozy.data.copy(fontSize = 14.sp), color = c.ink)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    }
    Row(Modifier.fillMaxWidth().padding(top = 12.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(Res.string.trip_total), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Text(money(price.low, price.high), style = Cozy.data.copy(fontSize = 17.sp, fontWeight = FontWeight.Medium), color = c.ink)
    }
    Spacer(Modifier.height(10.dp))
    price.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.inkSoft); Spacer(Modifier.height(6.dp)) }
    CheckedLine(price.checked)
}

@Composable
private fun money(low: Int, high: Int) = stringResource(Res.string.price_amount, priceFigures(low, high))

@Composable
private fun CheckedLine(date: LocalDate) {
    val month = monthName(date.month)
    if (month.isEmpty()) return
    Text(stringResource(Res.string.trip_checked, month, date.day, date.year), style = MaterialTheme.typography.bodySmall, color = Cozy.colors.inkSoft)
}

@Composable
private fun SaveButton(trip: Trip, saved: Saved) {
    val on = trip.id in saved.trips
    val toggle = { saved.toggleTrip(trip.id) }
    if (on) SecondaryButton(stringResource(Res.string.trip_saved_action), Modifier.fillMaxWidth(), toggle)
    else PrimaryButton(stringResource(Res.string.trip_save_action), Modifier.fillMaxWidth(), toggle)
    var telling by remember { mutableStateOf(false) }
    val times = saved.log.count { done -> done.stops.any { it.id == trip.id } }
    TextAction(if (times > 0) stringResource(Res.string.log_did_it_again) else stringResource(Res.string.log_did_it), CozyIcons.Check) { telling = true }
    if (telling) CheckOffTrip(trip, VancouverTime.now().date, saved.origin, onDone = { saved.enter(it); telling = false }, onDismiss = { telling = false })
}

@Composable
private fun Highlights(trip: Trip) {
    Section(Res.string.trip_highlights)
    trip.highlights.forEach { BulletLine(it) }
}

@Composable
private fun Tips(trip: Trip) {
    if (trip.tips.isEmpty()) return
    Spacer(Modifier.height(26.dp))
    Section(Res.string.trip_tips)
    trip.tips.forEach { BulletLine(it) }
}

@Composable
private fun UnknownTrip(onBack: () -> Unit) {
    Text(stringResource(Res.string.trip_unknown_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
    Spacer(Modifier.height(6.dp))
    Text(stringResource(Res.string.trip_unknown_body), style = MaterialTheme.typography.bodyLarge)
    TextAction(stringResource(Res.string.see_trips), onClick = onBack)
}

/** Labels above values, read together by a screen reader. */
@Composable
private fun FactGrid(facts: List<Pair<String, String>>, columns: Int) = Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
    facts.chunked(columns).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            row.forEach { (label, value) ->
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                    Text(label, style = MaterialTheme.typography.bodySmall, color = Cozy.colors.inkSoft)
                    Text(value, style = Cozy.data.copy(fontSize = 15.sp), color = Cozy.colors.ink)
                }
            }
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun Section(title: StringResource) {
    SectionTitle(stringResource(title))
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun NumberedLine(number: Int, text: String) =
    Row(Modifier.padding(vertical = 4.dp).semantics(mergeDescendants = true) {}) {
        Text("$number", Modifier.width(26.dp).padding(top = 2.dp), style = Cozy.data, color = Cozy.colors.inkSoft)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }

@Composable
private fun BulletLine(text: String) = Row(Modifier.padding(vertical = 5.dp)) {
    Box(Modifier.width(18.dp).padding(top = 10.dp)) { Box(Modifier.size(5.dp).background(Cozy.colors.inkSoft)) }
    Text(text, style = MaterialTheme.typography.bodyLarge)
}

/** Empty for a moment on the web, until the names have loaded. */
@Composable
private fun monthName(month: Month): String = stringArrayResource(Res.array.months).getOrNull(month.number - 1).orEmpty()

// ---- Surf ----

private sealed interface SurfNow {
    data object Loading : SurfNow
    data object Unavailable : SurfNow
    data class Ready(val report: SurfReport, val fetched: Instant, val saved: Boolean) : SurfNow
}

/** Environment Canada splits the coast: Tofino and Ucluelet face the open ocean, the other spots the strait. */
internal fun marineForecastUrl(spotId: String): String {
    val area = if (spotId == "jordan-river" || spotId == "sombrio") "07007" else "16200"
    return "https://weather.gc.ca/marine/forecast_e.html?mapID=02&siteID=$area"
}

@Composable
private fun ColumnScope.SurfSection(surf: SurfInfo, live: Live, wide: Boolean) {
    val now by produceState<SurfNow>(SurfNow.Loading, surf.spotId, live) {
        val answer = live.surf()
        val report = answer?.value?.firstOrNull { it.spotId == surf.spotId }
        value = if (answer == null || report == null) SurfNow.Unavailable else SurfNow.Ready(report, answer.fetched, answer.saved)
    }
    Section(Res.string.surf_title)
    CozyCard(Modifier.fillMaxWidth(), Cozy.colors.shade) { SurfConditions(now, surf.spotId, wide) }
    Spacer(Modifier.height(18.dp))
    val about: @Composable ColumnScope.() -> Unit = {
        SurfNote(Res.string.surf_level, surf.level)
        SurfNote(Res.string.surf_months, surf.bestMonths)
        SurfNote(Res.string.surf_gear, surf.gear)
    }
    val learn: @Composable ColumnScope.() -> Unit = {
        SurfNote(Res.string.surf_safety, surf.safety)
        SurfNote(Res.string.surf_lessons, surf.lessons)
    }
    if (wide) {
        Row(horizontalArrangement = Arrangement.spacedBy(40.dp)) {
            Column(Modifier.weight(1f), content = about)
            Column(Modifier.weight(1f), content = learn)
        }
    } else {
        about()
        learn()
    }
}

@Composable
private fun SurfNote(title: StringResource, text: String) {
    Text(stringResource(title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(2.dp))
    Text(text, style = MaterialTheme.typography.bodyLarge)
    Spacer(Modifier.height(16.dp))
}

@Composable
private fun SurfConditions(now: SurfNow, spotId: String, wide: Boolean) {
    Text(stringResource(Res.string.surf_now), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(8.dp))
    when (now) {
        SurfNow.Loading -> Text(stringResource(Res.string.surf_loading), style = MaterialTheme.typography.bodyLarge)
        SurfNow.Unavailable -> Text(stringResource(Res.string.surf_unavailable), style = MaterialTheme.typography.bodyLarge)
        is SurfNow.Ready -> {
            if (now.saved) {
                MomentText(Res.string.surf_saved_copy, now.fetched, MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(10.dp))
            }
            FactGrid(surfFacts(now.report), columns = if (wide) 5 else 2)
            Spacer(Modifier.height(12.dp))
            MomentText(Res.string.surf_updated, now.report.updated, MaterialTheme.typography.bodySmall, now.report.source)
            Spacer(Modifier.height(6.dp))
            Text(stringResource(Res.string.surf_caution), style = MaterialTheme.typography.bodyMedium)
        }
    }
    LinkAction(stringResource(Res.string.surf_marine_forecast), marineForecastUrl(spotId))
}

/** Leaves out whatever the feed did not measure. */
@Composable
private fun surfFacts(report: SurfReport): List<Pair<String, String>> = buildList {
    add(stringResource(Res.string.surf_wave) to stringResource(Res.string.surf_wave_value, oneDecimal(report.waveHeight)))
    report.wavePeriod?.let { add(stringResource(Res.string.surf_period) to stringResource(Res.string.surf_period_value, oneDecimal(it))) }
    report.swellFrom?.let { add(stringResource(Res.string.surf_swell) to it) }
    report.windSpeed?.let { speed ->
        val from = report.windFrom
        add(
            stringResource(Res.string.surf_wind) to
                if (from == null) stringResource(Res.string.surf_wind_value, oneDecimal(speed))
                else stringResource(Res.string.surf_wind_from, oneDecimal(speed), from),
        )
    }
    report.waterTemperature?.let { add(stringResource(Res.string.surf_water) to stringResource(Res.string.surf_water_value, oneDecimal(it))) }
}

/** A sentence that starts with a month, a day and a time in Vancouver. */
@Composable
private fun MomentText(text: StringResource, at: Instant, style: androidx.compose.ui.text.TextStyle, vararg more: Any) {
    val time = VancouverTime.now(at)
    val month = monthName(time.month)
    if (month.isEmpty()) return
    val clock = "${time.hour}:${time.minute.toString().padStart(2, '0')}"
    Text(stringResource(text, month, time.day, clock, *more), style = style)
}
