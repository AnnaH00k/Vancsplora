package tech.hookin.vancsplora.screens

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.number
import kotlinx.datetime.plus
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringArrayResource
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.VancouverTime
import tech.hookin.vancsplora.data.*
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.*

val Topic.label: StringResource
    get() = when (this) {
        Topic.Music -> Res.string.topic_music
        Topic.Food -> Res.string.topic_food
        Topic.Outdoors -> Res.string.topic_outdoors
        Topic.Arts -> Res.string.topic_arts
        Topic.Family -> Res.string.topic_family
        Topic.Sports -> Res.string.topic_sports
        Topic.Free -> Res.string.topic_free
        Topic.Seasonal -> Res.string.topic_seasonal
    }

private val DateFilter.label: StringResource
    get() = when (this) {
        DateFilter.Any -> Res.string.events_any_time
        DateFilter.Weekend -> Res.string.events_weekend
        DateFilter.Week -> Res.string.events_week
        DateFilter.Month -> Res.string.events_month
    }

/** With a home, events in a known neighbourhood get a rough distance. */
@Composable
fun EventsScreen(live: Live, saved: Saved) {
    val home = saved.home
    var topic by rememberSaveable { mutableStateOf<Topic?>(null) }
    var dates by rememberSaveable { mutableStateOf(DateFilter.Any) }
    val today = remember { VancouverTime.now().date }
    val hoods = Bundled.neighbourhoods.current().orEmpty()
    val known = rememberEvents(live, today)
    val all = known.events.orEmpty()
    val hidden = topic != Topic.Family && all.any { it.isForChildren }
    val filtered = remember(all, topic, dates) {
        val days = dates.days(today)
        all.filter { (topic == null || topic in it.topics) && it.isWithin(days) && !it.isOver(today) && (topic == Topic.Family || !it.isForChildren) }
    }
    val series = remember(filtered) { onePerSeries(filtered) }
    val news = LocalMembers.current?.hunter?.fresh.orEmpty()
    val found = remember(series, all, news) { if (news.isEmpty()) emptyList() else onePerSeries(filtered.filter { it.id in news }).map { it.first } }
    val sections = remember(series) { sectionEvents(series.map { it.first }, today) }
    val more = remember(series) { series.associate { it.first.id to it.second } }
    val distance: (CityEvent) -> Int? = { e -> home?.let { h -> areaPoint(e.area, hoods)?.let { kmTo(h.point, it) } } }
    val title = stringResource(Res.string.events_title)
    val intro = stringResource(Res.string.events_intro)
    val eyebrow = longDate(today)

    Page {
        pageHeader(title, intro, eyebrow.uppercase())
        block(top = 20, key = "filters") {
            TextTabs(stringResource(Res.string.events_topic)) {
                Chip(stringResource(Res.string.topic_all), topic == null, single = true) { topic = null }
                Topic.entries.forEach { t -> Chip(stringResource(t.label), t == topic, single = true) { topic = t } }
            }
            Spacer(Modifier.height(12.dp))
            TextTabs(stringResource(Res.string.events_when)) {
                DateFilter.entries.forEach { d -> Chip(stringResource(d.label), d == dates, single = true) { dates = d } }
            }
        }
        block(key = "live") {
            HuntCard(Modifier.padding(top = 18.dp))
            known.live?.let { LiveNote(it.value) }
            if (hidden) Text(
                stringResource(Res.string.events_children), Modifier.padding(top = 14.dp),
                style = MaterialTheme.typography.bodyMedium, color = Cozy.colors.inkSoft,
            )
        }
        if (known.events != null && sections.isEmpty()) moving(top = 20, key = "empty") {
            Text(stringResource(Res.string.events_empty), style = MaterialTheme.typography.bodyLarge)
            TextAction(stringResource(Res.string.filter_clear), CozyIcons.Clear) { topic = null; dates = DateFilter.Any }
        }
        if (found.isNotEmpty()) {
            moving(top = 30, key = "found") { SectionTitle(stringResource(Res.string.hunt_section)) }
            found.forEach { event ->
                moving(key = "found ${event.id}") {
                    EventLine(event, distance(event), saved = saved)
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Cozy.colors.line))
                }
            }
        }
        sections.forEach { (section, events) ->
            moving(top = 30, key = "section $section") { SectionTitle(title(section, today)) }
            events.forEach { event ->
                moving(key = "event ${event.id}") {
                    EventLine(event, distance(event), more[event.id] ?: 0, saved)
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Cozy.colors.line))
                }
            }
        }
    }
}

/**
 * A [block] that glides to its new place when the filters change, and fades in or out when it comes or goes.
 * With reduce motion it simply appears where it ends up.
 */
private fun LazyListScope.moving(top: Int = 0, key: Any, content: @Composable ColumnScope.() -> Unit) = item(key) {
    val motion = if (LocalReduceMotion.current) Modifier else Modifier.animateItem()
    Column(
        motion.widthIn(max = 1000.dp).fillMaxWidth().padding(horizontal = 20.dp).padding(top = top.dp),
        content = content,
    )
}

/** A row of underlined text tabs over a hairline, like a timetable's tabs. Scrolls sideways when it does not fit. */
@Composable
private fun TextTabs(label: String, tabs: @Composable () -> Unit) {
    Text(label, style = MaterialTheme.typography.labelMedium, color = Cozy.colors.inkSoft)
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) { tabs() }
    Box(Modifier.fillMaxWidth().height(1.dp).background(Cozy.colors.line))
}

/** Says when live listings are missing or old. Nothing when all is well. */
@Composable
private fun LiveNote(answer: Answer<List<CityEvent>>?) {
    val text = when {
        answer == null -> stringResource(Res.string.events_live_away)
        answer.saved -> stringResource(Res.string.events_live_saved, dayText(VancouverTime.now(answer.fetched).date))
        else -> return
    }
    Text(
        text,
        Modifier.padding(top = 14.dp).semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium,
        color = Cozy.colors.inkSoft,
    )
}

@Composable
private fun title(section: EventSection, today: LocalDate): String = when (section) {
    EventSection.OnNow -> stringResource(Res.string.events_on_now)
    EventSection.ThisWeek -> stringResource(Res.string.events_this_week)
    EventSection.LaterThisMonth -> stringResource(Res.string.events_later_month)
    EventSection.AroundNow -> stringResource(Res.string.events_around_now)
    EventSection.DatesToCome -> stringResource(Res.string.events_dates_to_come)
    is EventSection.InMonth -> {
        val month = monthName(section.month.month.number)
        if (section.month.year == today.year) month else stringResource(Res.string.events_month_year, month, section.month.year)
    }
}

@Composable
internal fun moreDatesText(count: Int): String =
    if (count == 1) stringResource(Res.string.event_one_more_date) else stringResource(Res.string.event_more_dates, count)

/**
 * One event as a timetable row: the date in mono at the left, then what it is, then where and what it costs.
 * On wide screens where and price get a column of their own. Also used on Today. [km] is a rough distance from home.
 * With [saved] it can be kept for later.
 */
@Composable
fun EventLine(event: CityEvent, km: Int? = null, more: Int = 0, saved: Saved? = null) {
    val lead = leadLines(event) + if (more > 0) listOf(moreDatesText(more)) else emptyList()
    val leadColumn: @Composable (Modifier) -> Unit = { m ->
        Column(m) {
            Column(Modifier.semantics(mergeDescendants = true) {}) { lead.forEach { Text(it, style = Cozy.data, color = Cozy.colors.ink) } }
            // Under the date there is always room, also on a narrow phone.
            saved?.let { SaveToggle(event.name, it.keeps(event), Modifier.padding(top = 2.dp)) { it.toggleEvent(event) } }
        }
    }
    if (LocalWide.current) {
        Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            leadColumn(Modifier.width(150.dp).padding(top = 2.dp))
            Column(Modifier.weight(1.5f)) { EventWhat(event, summaryLines = 3) }
            Column(Modifier.weight(1f)) { EventWhere(event, km) }
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            leadColumn(Modifier.width(100.dp).padding(top = 2.dp))
            Column(Modifier.weight(1f)) {
                EventWhat(event, summaryLines = 2)
                Spacer(Modifier.height(4.dp))
                EventWhere(event, km)
            }
        }
    }
}

@Composable
private fun EventWhat(event: CityEvent, summaryLines: Int) {
    val soft = Cozy.colors.inkSoft
    Text(event.name, style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(2.dp))
    // Long summaries are cut to keep the list scannable. A tap shows the rest, so no fact is out of reach.
    var whole by rememberSaveable(event.id) { mutableStateOf(false) }
    var cut by remember(event.id) { mutableStateOf(false) }
    val toggle = stringResource(if (whole) Res.string.event_less else Res.string.event_more)
    val grow = if (LocalReduceMotion.current) Modifier else Modifier.animateContentSize()
    Text(
        event.summary,
        grow.then(if (cut || whole) Modifier.clickable(onClickLabel = toggle, role = Role.Button) { whole = !whole } else Modifier),
        style = MaterialTheme.typography.bodyMedium,
        color = soft,
        maxLines = if (whole) Int.MAX_VALUE else summaryLines,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { if (!whole) cut = it.hasVisualOverflow },
    )
    // With confirmed dates the date column shows those, and the opening days still matter.
    // Without them, this line says when it usually runs.
    event.whenText?.let { Text(it, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun EventWhere(event: CityEvent, km: Int?) {
    val soft = Cozy.colors.inkSoft
    val where = listOfNotNull(event.venue, event.area).distinct().joinToString(", ")
    if (where.isNotEmpty()) Text(where, style = MaterialTheme.typography.bodyMedium)
    km?.let { Text(stringResource(Res.string.event_distance, it), style = Cozy.data, color = soft) }
    event.price?.let { Text(it, Modifier.padding(top = 2.dp), style = Cozy.data, color = Cozy.colors.ink) }
    // Our own events link to the organiser. For the rest, say who lists them.
    if (event.checked == null) Text(stringResource(Res.string.event_listed_by, event.source), style = MaterialTheme.typography.bodySmall, color = soft)
    webAddress(event.url)?.let { LinkAction(stringResource(Res.string.official_page), it) }
}

/** The date column, a short line each: "December 26" over "to January 7", or a day, weekday and time. */
@Composable
internal fun leadLines(event: CityEvent): List<String> {
    val today = remember { VancouverTime.now().date }
    return when (val w = event.whenLead(today)) {
        is EventWhen.Day -> listOfNotNull(dayText(w.date), weekday(w.date), w.time)
        is EventWhen.Span -> listOf(dayText(w.start), stringResource(Res.string.event_lead_to, dayText(w.end)))
        is EventWhen.Until -> listOf(stringResource(Res.string.event_lead_until), dayText(w.end))
        is EventWhen.Months -> {
            val (first, last) = w.months.first() to w.months.last()
            when {
                w.months.size == 12 -> listOf(stringResource(Res.string.event_lead_all_year))
                // Three months or more in a row read better as a span.
                w.months.size >= 3 && last - first == w.months.size - 1 -> listOf(monthName(first), stringResource(Res.string.event_lead_to, monthName(last)))
                else -> w.months.map { monthName(it) }
            }
        }
        EventWhen.Unknown -> emptyList()
    }.filter { it.isNotEmpty() }
}

@Composable
private fun weekday(date: LocalDate): String = stringArrayResource(Res.array.weekdays).getOrNull(date.dayOfWeek.ordinal).orEmpty()

@Composable
private fun longDate(date: LocalDate): String = stringResource(Res.string.date_line, weekday(date), monthName(date.month.number), date.day)

@Composable
private fun dayText(date: LocalDate): String = stringResource(Res.string.event_day, monthName(date.month.number), date.day)

/** Empty for a moment on the web, where the names arrive after the first frame. */
@Composable
private fun monthName(number: Int): String = stringArrayResource(Res.array.months).getOrNull(number - 1).orEmpty()
