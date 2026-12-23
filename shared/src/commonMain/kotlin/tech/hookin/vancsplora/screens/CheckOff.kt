package tech.hookin.vancsplora.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.*
import tech.hookin.vancsplora.ui.TapClosesKeyboard

/** A sheet of paper over the page. */
@Composable
internal fun PaperDialog(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) = Dialog(onDismiss) {
    TapClosesKeyboard {
        Column(
            Modifier.widthIn(max = 480.dp).fillMaxWidth().clip(MaterialTheme.shapes.large).background(Cozy.colors.paper)
                .border(1.5.dp, Cozy.colors.ink, MaterialTheme.shapes.large).verticalScroll(rememberScrollState()).padding(20.dp),
        ) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, color = Cozy.colors.ink)
            Spacer(Modifier.height(14.dp))
            content()
        }
    }
}

/** What someone tells about a day out. */
internal class Told(val date: LocalDate, val stops: Set<String>, val cost: Int?, val with: String)

/** Checks off a plan of the day. Its date is known, and it goes into the logbook with the stops that were visited. */
@Composable
internal fun CheckOffPlan(plan: DayPlan, today: LocalDate, origin: GeoPoint, askDate: Boolean, onDone: (Done?) -> Unit, onDismiss: () -> Unit) =
    CheckOff(plan.stops.map { it.id to it.name }, today, today.takeIf { askDate }, (plan.low..plan.high).takeIf { plan.pricesKnown }, onDismiss) { told ->
        val done = logged(plan, origin, told.stops, told.cost, told.with)
        // A plan kept from another day happened on the day someone names.
        onDone(if (askDate) done?.copy(id = outingId(told.date, plan), date = told.date) else done)
    }

@Composable
internal fun CheckOffTrip(trip: Trip, today: LocalDate, origin: GeoPoint, onDone: (Done) -> Unit, onDismiss: () -> Unit) {
    val usual = remember(trip, today, origin) { logged(trip, today, origin) }
    CheckOff(listOf(trip.id to trip.name), today, today, (usual.low..usual.high).takeIf { usual.priced }, onDismiss) { told -> onDone(logged(trip, told.date, origin, told.cost, told.with)) }
}

/** Which stops, when if [date] is given, what it cost and who came along. Only the first is needed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CheckOff(stops: List<Pair<String, String>>, today: LocalDate, date: LocalDate?, usual: IntRange?, onDismiss: () -> Unit, onDone: (Told) -> Unit) {
    var been by remember { mutableStateOf(stops.map { it.first }.toSet()) }
    var day by remember { mutableStateOf(date ?: today) }
    var picking by remember { mutableStateOf(false) }
    val cost = rememberTextFieldState()
    val with = rememberTextFieldState()
    val soft = Cozy.colors.inkSoft
    PaperDialog(stringResource(Res.string.log_title), onDismiss) {
        if (stops.size > 1) {
            Text(stringResource(Res.string.log_which), style = MaterialTheme.typography.labelLarge, color = soft)
            stops.forEach { (id, name) -> TickRow(name, id in been) { been = if (id in been) been - id else been + id } }
        } else Text(stops.first().second, style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(14.dp))
        if (date != null) {
            val yesterday = today.minus(1, DateTimeUnit.DAY)
            Text(stringResource(Res.string.log_when), style = MaterialTheme.typography.labelLarge, color = soft)
            ChipRow {
                Chip(stringResource(Res.string.log_today), day == today, single = true) { day = today }
                Chip(stringResource(Res.string.log_yesterday), day == yesterday, single = true) { day = yesterday }
                val other = day != today && day != yesterday
                Chip(if (other) dayWords(day) else stringResource(Res.string.log_other_day), other, single = true) { picking = true }
            }
            Spacer(Modifier.height(10.dp))
        }
        Text(stringResource(Res.string.log_cost), style = MaterialTheme.typography.labelLarge, color = soft)
        Spacer(Modifier.height(4.dp))
        DollarField(cost, stringResource(Res.string.log_cost), if (usual == null) "" else if (usual.first == usual.last) "≈ ${usual.last}" else "≈ ${usual.first}–${usual.last}")
        Spacer(Modifier.height(14.dp))
        Text(stringResource(Res.string.log_with), style = MaterialTheme.typography.labelLarge, color = soft)
        Spacer(Modifier.height(4.dp))
        TextEntry(with, stringResource(Res.string.log_with_hint))
        Spacer(Modifier.height(18.dp))
        if (been.isEmpty()) Text(stringResource(Res.string.log_none), style = MaterialTheme.typography.bodyMedium, color = soft)
        else PrimaryButton(stringResource(Res.string.log_enter), Modifier.fillMaxWidth()) {
            onDone(Told(day, been, cost.text.toString().toIntOrNull(), with.text.toString()))
        }
        TextAction(stringResource(Res.string.back), CozyIcons.Back, onDismiss)
    }
    if (picking) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = day.toEpochDays() * DAY_MILLIS, yearRange = today.year - 1..today.year,
            selectableDates = remember(today) {
                object : SelectableDates {
                    override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= today.toEpochDays() * DAY_MILLIS
                    override fun isSelectableYear(year: Int) = year in today.year - 1..today.year
                }
            },
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextAction(stringResource(Res.string.log_this_day), CozyIcons.Check) {
                    state.selectedDateMillis?.let { day = LocalDate.fromEpochDays((it / DAY_MILLIS).toInt()) }
                    picking = false
                }
            },
            dismissButton = { TextAction(stringResource(Res.string.back), CozyIcons.Back) { picking = false } },
        ) { DatePicker(state, title = null) }
    }
}

/** A box to tick, and its words. */
@Composable
internal fun TickRow(label: String, on: Boolean, onToggle: () -> Unit) {
    val c = Cozy.colors
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox) { onToggle() }.heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(22.dp).border(1.5.dp, c.leather, MaterialTheme.shapes.small), contentAlignment = Alignment.Center) {
            if (on) Icon(CozyIcons.Check, null, Modifier.size(18.dp), tint = c.leather)
        }
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = c.ink)
    }
}
