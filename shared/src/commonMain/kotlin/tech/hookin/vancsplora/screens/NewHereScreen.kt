package tech.hookin.vancsplora.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDate
import kotlinx.datetime.number
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringArrayResource
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.data.*
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.*

val Track.label: StringResource
    get() = when (this) {
        Track.Everyone -> Res.string.track_everyone
        Track.Grad -> Res.string.track_grad
        Track.Partner -> Res.string.track_partner
    }

private val Phase.label: StringResource
    get() = when (this) {
        Phase.BeforeYouFly -> Res.string.phase_before
        Phase.FirstWeek -> Res.string.phase_first_week
        Phase.FirstMonth -> Res.string.phase_first_month
        Phase.Later -> Res.string.phase_later
    }

@Composable
fun NewHereScreen(saved: Saved) {
    var chosen by rememberSaveable { mutableStateOf(Track.Everyone.name) }
    val steps = Bundled.steps.current()
    val phases = remember(steps, chosen) { stepsByPhase(steps.orEmpty(), Track.valueOf(chosen)) }
    val numbers = remember(phases) { stepNumbers(phases) }
    val streaming = Bundled.streaming.current()
    val search = rememberTextFieldState()
    val found = searchStreaming(streaming.orEmpty(), search.text.toString())
    val title = stringResource(Res.string.new_title)
    val intro = stringResource(Res.string.new_intro)
    val eyebrow = stringResource(Res.string.new_eyebrow)
    Page {
        pageHeader(title, intro, eyebrow.uppercase())
        block(top = 20, key = "tracks") {
            Text(stringResource(Res.string.new_track), style = MaterialTheme.typography.labelMedium, color = Cozy.colors.inkSoft)
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                Track.entries.forEach { t -> Chip(stringResource(t.label), t.name == chosen, single = true) { chosen = t.name } }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Cozy.colors.line))
            Spacer(Modifier.height(16.dp))
            val (done, total) = progressOf(phases.flatMap { it.second }, saved.steps)
            if (total > 0) ChecklistProgress(done, total)
            Spacer(Modifier.height(10.dp))
            Text(stringResource(Res.string.new_note), style = MaterialTheme.typography.bodySmall, color = Cozy.colors.inkSoft)
        }
        phases.forEach { (phase, group) ->
            moving(top = 30, key = "$chosen-${phase.name}") {
                val (done, total) = progressOf(group, saved.steps)
                SectionTitle(stringResource(phase.label)) {
                    Text(stringResource(Res.string.new_phase_count, done, total), style = Cozy.data, color = Cozy.colors.inkSoft)
                }
            }
            group.forEach { step ->
                moving(key = "$chosen-${step.id}") {
                    StepRow(step, numbers[step.id] ?: 0, step.id in saved.steps) { saved.toggleStep(step.id) }
                }
            }
        }
        block(top = 44, key = "streaming") {
            SectionTitle(stringResource(Res.string.stream_title))
            Spacer(Modifier.height(8.dp))
            Text(stringResource(Res.string.stream_intro), style = MaterialTheme.typography.bodyMedium, color = Cozy.colors.inkSoft)
            Spacer(Modifier.height(14.dp))
            SearchField(search, stringResource(Res.string.stream_search))
            Spacer(Modifier.height(6.dp))
            if (streaming != null && found.isEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(Res.string.stream_none),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
        found.forEach { service -> moving(key = "service ${service.id}") { ServiceRow(service) } }
    }
}

/** A [block] that glides into place when the list changes. With reduce motion it simply appears. */
private fun LazyListScope.moving(top: Int = 0, key: Any, content: @Composable ColumnScope.() -> Unit) = item(key) {
    val motion = if (LocalReduceMotion.current) Modifier else Modifier.animateItem()
    Column(
        motion.widthIn(max = 1000.dp).fillMaxWidth().padding(horizontal = 20.dp).padding(top = top.dp),
        content = content,
    )
}

/** "4 of 19 done" in mono over a thin ink bar that fills as steps are ticked. */
@Composable
private fun ChecklistProgress(done: Int, total: Int) {
    val c = Cozy.colors
    val share by animateFloatAsState(
        done.toFloat() / total,
        if (LocalReduceMotion.current) snap() else tween(450),
    )
    val words = stringResource(Res.string.new_progress, done, total)
    Column(Modifier.semantics(mergeDescendants = true) { progressBarRangeInfo = ProgressBarRangeInfo(done.toFloat(), 0f..total.toFloat()) }) {
        Text(words, style = Cozy.data, color = c.ink)
        Spacer(Modifier.height(6.dp))
        Box(Modifier.fillMaxWidth().height(3.dp).background(c.line)) {
            Box(Modifier.fillMaxWidth(share).fillMaxHeight().background(c.ink))
        }
    }
}

/** Ticking and reading are two separate actions, each with its own touch target. */
@Composable
private fun StepRow(step: Step, number: Int, done: Boolean, onToggle: () -> Unit) {
    var open by rememberSaveable(step.id) { mutableStateOf(false) }
    val still = LocalReduceMotion.current
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            StepCheckbox(step.title, done, onToggle)
            StepHeading(step, number, done, open) { open = !open }
        }
        val details: @Composable () -> Unit = { StepDetails(step, Modifier.padding(start = 92.dp, end = 8.dp)) }
        if (still) {
            if (open) details()
        } else {
            AnimatedVisibility(open, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) { details() }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Cozy.colors.line))
    }
}

/** A square box: empty when open, filled ink with a tick when done. State is told by the tick, not colour alone. */
@Composable
private fun StepCheckbox(title: String, done: Boolean, onToggle: () -> Unit) {
    val c = Cozy.colors
    val name = stringResource(Res.string.step_done, title)
    val fill by animateColorAsState(if (done) c.ink else c.paper, if (LocalReduceMotion.current) snap() else tween(160))
    Box(
        Modifier.size(48.dp)
            .toggleable(done, role = Role.Checkbox, onValueChange = { onToggle() })
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        val shape = RoundedCornerShape(3.dp)
        Box(
            Modifier.size(22.dp).clip(shape).background(fill).border(2.dp, c.ink, shape),
            contentAlignment = Alignment.Center,
        ) { if (done) Icon(CozyIcons.Check, null, Modifier.size(18.dp), tint = c.paper) }
    }
}

@Composable
private fun RowScope.StepHeading(step: Step, number: Int, done: Boolean, open: Boolean, onClick: () -> Unit) {
    val c = Cozy.colors
    val state = stringResource(if (open) Res.string.step_expanded else Res.string.step_collapsed)
    val action = stringResource(if (open) Res.string.step_hide else Res.string.step_show)
    Row(
        Modifier.weight(1f).clip(MaterialTheme.shapes.small)
            .clickable(onClickLabel = action, role = Role.Button, onClick = onClick)
            .semantics { stateDescription = state }
            .heightIn(min = 48.dp).padding(start = 4.dp, top = 12.dp, end = 4.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // The step's place in the list, like a stop number on a timetable.
        Text(number.toString().padStart(2, '0'), Modifier.width(30.dp).padding(top = 2.dp), style = Cozy.data, color = c.inkSoft)
        Column(Modifier.weight(1f)) {
            // A finished step steps back: softer title, no summary. Opening it still shows everything.
            Text(
                step.title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = if (done) c.inkSoft else c.ink,
            )
            if (!done || open) {
                Spacer(Modifier.height(2.dp))
                Text(step.summary, style = MaterialTheme.typography.bodyMedium, color = c.inkSoft)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (LocalWide.current) Text(stringResource(Res.string.step_how_short), style = MaterialTheme.typography.labelLarge, color = c.ink)
            // The arrow points down while there is more to open, and up to close it.
            Icon(CozyIcons.Arrow, null, Modifier.size(18.dp).rotate(if (open) -90f else 90f), tint = c.ink)
        }
    }
}

/** What to do on the left; on wide screens what to bring and the sources sit beside it. */
@Composable
private fun StepDetails(step: Step, modifier: Modifier) {
    val how: @Composable ColumnScope.() -> Unit = {
        DetailTitle(stringResource(Res.string.step_how))
        step.how.forEachIndexed { i, action -> ListLine(stringResource(Res.string.step_number, i + 1), action) }
        step.goodToKnow?.let {
            DetailTitle(stringResource(Res.string.step_good_to_know))
            Text(it, style = MaterialTheme.typography.bodyMedium)
        }
    }
    val extra: @Composable ColumnScope.() -> Unit = {
        if (step.bring.isNotEmpty()) {
            DetailTitle(stringResource(Res.string.step_bring))
            step.bring.forEach { ListLine(stringResource(Res.string.step_bullet), it) }
        }
        DetailTitle(stringResource(Res.string.step_links))
        step.links.forEach { LinkAction(it.label, it.url) }
        CheckedOn(step.checked)
    }
    if (LocalWide.current) {
        Row(modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
            Column(Modifier.weight(1.3f), content = how)
            Column(Modifier.weight(1f), content = extra)
        }
    } else {
        Column(modifier.fillMaxWidth().padding(bottom = 14.dp)) { how(); extra() }
    }
}

@Composable
private fun DetailTitle(text: String) =
    Text(text, Modifier.padding(top = 12.dp, bottom = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall)

/** A number or bullet with its text, read out as one item. */
@Composable
private fun ListLine(marker: String, text: String) = Row(Modifier.padding(vertical = 3.dp).semantics(mergeDescendants = true) {}) {
    Text(marker, Modifier.widthIn(min = 24.dp), style = Cozy.data, color = Cozy.colors.inkSoft)
    Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
}

/** One service as a compact row: what it is, what to look for there, what it costs, and the way in. */
@Composable
private fun ServiceRow(service: StreamingService) {
    val c = Cozy.colors
    val carries = service.carries.joinToString(stringResource(Res.string.stream_list_separator))
    val name: @Composable () -> Unit = {
        Text(service.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
        Text(service.bestFor, style = MaterialTheme.typography.bodySmall, color = c.inkSoft)
    }
    val what: @Composable () -> Unit = {
        if (carries.isNotEmpty()) Text(stringResource(Res.string.stream_carries_line, carries), style = MaterialTheme.typography.bodyMedium)
        if (service.howToGet.isNotEmpty()) Text(service.howToGet, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = c.inkSoft)
    }
    val cost: @Composable () -> Unit = {
        if (service.cost.isNotEmpty()) Text(service.cost, Modifier.padding(bottom = 4.dp), style = Cozy.data, color = c.ink)
        CheckedOn(service.checked)
    }
    val link: @Composable () -> Unit = { LinkAction(stringResource(Res.string.stream_open, service.name), service.url) }
    Column(Modifier.fillMaxWidth()) {
        if (LocalWide.current) {
            Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Column(Modifier.weight(1f)) { name() }
                Column(Modifier.weight(1.4f)) { what() }
                Column(Modifier.weight(1f)) { cost(); link() }
            }
        } else {
            Column(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                name()
                what()
                cost()
                link()
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    }
}

@Composable
private fun CheckedOn(date: LocalDate) {
    val month = stringArrayResource(Res.array.months).getOrNull(date.month.number - 1).orEmpty()
    Text(
        stringResource(Res.string.new_checked, month, date.day, date.year),
        style = MaterialTheme.typography.labelMedium,
        color = Cozy.colors.inkSoft,
    )
}
