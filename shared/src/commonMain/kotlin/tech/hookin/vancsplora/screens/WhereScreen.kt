package tech.hookin.vancsplora.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.data.*
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.*
import tech.hookin.vancsplora.ui.map.*
import kotlin.math.roundToInt

/** The question, once, on a page of its own. The phone's own question comes only after a yes. */
@Composable
internal fun WhereScreen(members: Members, onDone: () -> Unit) {
    val beacon = members.beacon
    // The next question may come up, about notifications: whoever wants to be found also wants to know who landed.
    val asking = rememberAsking { members.bell.offer(); onDone() }
    Page {
        block(key = "where") {
            Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
            BackAction(onDone)
            Spacer(Modifier.height(8.dp))
            val c = Cozy.colors
            GeoMap(GeoBounds.METRO, stringResource(Res.string.where_ask_map), Modifier.widthIn(max = 560.dp).fillMaxWidth().height(200.dp).clip(MaterialTheme.shapes.medium)) { project ->
                person(MemberKind.Vancouverite, project.offset(49.235, -123.10), 46.dp.toPx(), c.ink, c.card, c.land)
                person(MemberKind.Alien, project.offset(49.17, -122.93), 46.dp.toPx(), c.ink, c.card, c.land)
            }
            Spacer(Modifier.height(18.dp))
            Text(stringResource(Res.string.where_ask_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.displaySmall)
            Spacer(Modifier.height(10.dp))
            Column(Modifier.widthIn(max = 560.dp)) {
                Text(stringResource(Res.string.where_ask), style = MaterialTheme.typography.bodyLarge, color = c.inkSoft)
                asking.no?.let { Notice(wordsFor(it), Modifier.padding(top = 14.dp)) }
                if (asking.no == Reply.NoLeave) TextAction(stringResource(Res.string.where_settings), CozyIcons.External, beacon::openSettings)
                Spacer(Modifier.height(20.dp))
                // Both the same: neither answer is the better one.
                PrimaryButton(stringResource(if (asking.busy) Res.string.crew_busy else Res.string.where_yes), Modifier.fillMaxWidth()) { asking.start { beacon.start(Showing.About) } }
                Spacer(Modifier.height(10.dp))
                PrimaryButton(stringResource(Res.string.where_no), Modifier.fillMaxWidth()) { if (beacon.state != Beacon.State.Off) beacon.stop(); onDone() }
            }
        }
    }
}

/** Whether this phone shows where it is, how to stop that, and how to begin. */
@Composable
internal fun ColumnScope.WhereCard(members: Members, onAsk: () -> Unit) {
    val beacon = members.beacon
    val c = Cozy.colors
    val asking = rememberAsking()
    var changing by remember { mutableStateOf(false) }
    if (changing) WhereDialog(members) { changing = false }
    when (beacon.state) {
        // Small and quiet: whoever said no should not have to say it again.
        Beacon.State.Unasked, Beacon.State.Off -> {
            Quiet(stringResource(if (beacon.untold) Res.string.where_untold else Res.string.where_nobody))
            TextAction(stringResource(Res.string.where_show_me), onClick = onAsk)
        }
        Beacon.State.Elsewhere -> CozyCard(Modifier.widthIn(max = 640.dp).fillMaxWidth(), tint = c.shade) {
            Text(stringResource(Res.string.where_elsewhere), style = MaterialTheme.typography.bodyLarge, color = c.ink)
            asking.no?.let { Notice(wordsFor(it), Modifier.padding(top = 8.dp)) }
            if (asking.no == Reply.NoLeave) TextAction(stringResource(Res.string.where_settings), CozyIcons.External, beacon::openSettings)
            Spacer(Modifier.height(12.dp))
            PrimaryButton(stringResource(Res.string.where_stop), Modifier.fillMaxWidth(), beacon::stop)
            val showing = beacon.sharing.showing ?: Showing.About
            TextAction(stringResource(if (asking.busy) Res.string.crew_busy else Res.string.where_take_over)) { asking.start { beacon.start(showing) } }
            TextAction(stringResource(Res.string.where_change), CozyIcons.Pen) { changing = true }
        }
        Beacon.State.Here -> CozyCard(Modifier.widthIn(max = 640.dp).fillMaxWidth(), tint = c.shade) {
            val blocked = beacon.leave == Compass.Leave.None
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                members.crew.account?.let { PersonMark(it.me.kind, height = 40.dp) }
                Column(Modifier.weight(1f)) {
                    Text(stringResource(Res.string.where_on), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, color = c.ink)
                    if (!blocked) Text(howClosely(beacon), style = MaterialTheme.typography.bodyMedium, color = c.inkSoft)
                    val hidden = members.others.filter { it.id in beacon.sharing.hiddenFrom }
                    if (hidden.isNotEmpty()) Text(stringResource(Res.string.where_hidden, hidden.joinToString(", ") { it.name }), style = MaterialTheme.typography.bodyMedium, color = c.inkSoft)
                }
            }
            if (blocked) {
                Notice(stringResource(Res.string.where_blocked), Modifier.padding(top = 10.dp))
                val showing = beacon.sharing.showing ?: Showing.About
                if (asking.no == Reply.NoLeave) TextAction(stringResource(Res.string.where_settings), CozyIcons.External, beacon::openSettings)
                else TextAction(stringResource(Res.string.where_allow)) { asking.start { beacon.start(showing) } }
            }
            Spacer(Modifier.height(12.dp))
            PrimaryButton(stringResource(Res.string.where_stop), Modifier.fillMaxWidth(), beacon::stop)
            TextAction(stringResource(Res.string.where_change), CozyIcons.Pen) { changing = true }
        }
    }
    if (beacon.state == Beacon.State.Here && beacon.leave != Compass.Leave.None && beacon.always == null) AlwaysCard(beacon)
}

@Composable
private fun howClosely(beacon: Beacon) = stringResource(
    when {
        beacon.sharing.showing != Showing.Exact -> Res.string.where_on_about
        beacon.precise -> Res.string.where_on_exact
        else -> Res.string.where_on_exact_rough
    },
)

/** The second step, on its own, when the first one works already. It goes away with either answer. */
@Composable
private fun AlwaysCard(beacon: Beacon) {
    val scope = rememberCoroutineScope()
    CozyCard(Modifier.padding(top = 14.dp).widthIn(max = 640.dp)) {
        Text(stringResource(Res.string.where_always_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(4.dp))
        Quiet(stringResource(Res.string.where_always))
        Spacer(Modifier.height(12.dp))
        SecondaryButton(stringResource(Res.string.where_always_yes), Modifier.fillMaxWidth()) { scope.launch { beacon.allowAlways() } }
        Spacer(Modifier.height(8.dp))
        SecondaryButton(stringResource(Res.string.where_always_no), Modifier.fillMaxWidth(), beacon::notAlways)
    }
}

/** How closely, and for whom. Everything counts at once. */
@Composable
private fun WhereDialog(members: Members, onDismiss: () -> Unit) {
    val beacon = members.beacon
    val scope = rememberCoroutineScope()
    val asking = rememberAsking()
    val sharing = beacon.sharing
    // It may have been stopped from another phone meanwhile.
    val here = beacon.state == Beacon.State.Here
    if (!here && beacon.state != Beacon.State.Elsewhere) { LaunchedEffect(Unit) { onDismiss() }; return }
    PaperDialog(stringResource(Res.string.where_title), onDismiss) {
        Text(stringResource(Res.string.where_how), style = MaterialTheme.typography.labelLarge, color = Cozy.colors.inkSoft)
        Column(Modifier.selectableGroup()) {
            Showing.entries.forEach { choice ->
                val (name, note) = when (choice) {
                    Showing.Off -> Res.string.where_off to Res.string.where_off_note
                    Showing.About -> Res.string.where_about to Res.string.where_about_note
                    Showing.Exact -> Res.string.where_exact to Res.string.where_exact_note
                }
                Chip(stringResource(name), choice == sharing.showing, single = true) {
                    if (choice == Showing.Off) { beacon.stop(); onDismiss() } else if (choice != sharing.showing) asking.start { beacon.change(choice) }
                }
                Text(stringResource(note), Modifier.padding(bottom = 6.dp), style = MaterialTheme.typography.bodySmall, color = Cozy.colors.inkSoft)
            }
        }
        if (asking.busy) Quiet(stringResource(Res.string.crew_busy))
        asking.no?.let { Notice(wordsFor(it), Modifier.padding(vertical = 8.dp)) }
        if (asking.no == Reply.NoLeave) TextAction(stringResource(Res.string.where_settings), CozyIcons.External, beacon::openSettings)
        Text(stringResource(Res.string.where_who), Modifier.padding(top = 14.dp), style = MaterialTheme.typography.labelLarge, color = Cozy.colors.inkSoft)
        members.others.forEach { one ->
            val sees = one.id !in sharing.hiddenFrom
            TickRow(one.name, sees) { asking.start { beacon.hideFrom(if (sees) sharing.hiddenFrom + one.id else sharing.hiddenFrom - one.id) } }
        }
        Quiet(stringResource(if (members.others.isEmpty()) Res.string.where_who_none else Res.string.where_who_note))
        Spacer(Modifier.height(10.dp))
        if (here) DataRow(null, stringResource(Res.string.where_always_row), stringResource(if (beacon.awake) Res.string.where_always_on else Res.string.where_always_off), stringResource(Res.string.where_change)) {
            if (beacon.awake) beacon.notAlways() else scope.launch { beacon.allowAlways() }
        }
        TextAction(stringResource(Res.string.back), CozyIcons.Back, onDismiss)
    }
}

/** On the Map tab, as long as this phone tells. A tap leads to where it can be stopped. */
@Composable
internal fun WhereBadge(members: Members, onOpen: () -> Unit) {
    if (members.beacon.sending == Showing.Off) return
    val c = Cozy.colors
    Row(
        Modifier.padding(top = 4.dp).clip(MaterialTheme.shapes.small).clickable(role = Role.Button, onClick = onOpen).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.clip(MaterialTheme.shapes.small).background(c.card.copy(alpha = 0.95f)).border(1.dp, c.ink, MaterialTheme.shapes.small).padding(start = 6.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            members.crew.account?.let { PersonMark(it.me.kind, height = 22.dp) }
            Text(stringResource(Res.string.where_badge), style = MaterialTheme.typography.labelMedium, color = c.ink)
        }
    }
}

// ---- Everyone on the map ----

/** Everyone who shows where they are. Oneself only while that is so: after a stop the server may need a moment. */
internal fun Members.shown(): List<Seen> {
    val me = crew.account?.me?.id
    return crew.seen.filter { it.member.id != me || beacon.state == Beacon.State.Here || beacon.state == Beacon.State.Elsewhere }.sortedByDescending { it.at }
}

internal class Whereabouts(val seen: Seen, val name: String, val place: String, val ago: String)

@Composable
internal fun whereabouts(members: Members): List<Whereabouts> {
    val areas = Bundled.neighbourhoods.current().orEmpty()
    val minute = currentMinute()
    val now = remember(minute, members.crew.seen) { Clock.System.now() }
    val me = members.crew.account?.me?.id
    val all = mutableListOf<Whereabouts>()
    for (seen in members.shown()) {
        val name = if (seen.member.id == me) stringResource(Res.string.where_you) else seen.member.name
        all += Whereabouts(seen, name, placeWords(seen, areas), agoWords(seen.at, now))
    }
    return all
}

@Composable
private fun placeWords(seen: Seen, areas: List<Neighbourhood>): String {
    if (!seen.inTown) return stringResource(Res.string.where_far, roundKm(Geo.km(Geo.DOWNTOWN, seen.point)))
    val near = areas.minByOrNull { Geo.km(it.point, seen.point) }?.takeIf { Geo.km(it.point, seen.point) < 3 } ?: return stringResource(Res.string.where_in_town)
    return stringResource(if (seen.showing == Showing.Exact) Res.string.where_near else Res.string.where_around, near.name)
}

/** To the nearest hundred when it is far: nobody needs to know it closer. */
internal fun roundKm(km: Double): Int = if (km >= 1_000) (km / 100).roundToInt() * 100 else (km / 10).roundToInt().coerceAtLeast(1) * 10

@Composable
private fun agoWords(at: Instant, now: Instant): String {
    val minutes = (now - at).inWholeMinutes
    val days = (minutes / 1_440).toInt()
    return when {
        minutes < 2 -> stringResource(Res.string.ago_now)
        minutes < 60 -> stringResource(Res.string.ago_minutes, minutes.toInt())
        minutes < 1_440 -> stringResource(Res.string.ago_hours, (minutes / 60).toInt())
        else -> pluralStringResource(Res.plurals.ago_days, days, days)
    }
}

@Composable
internal fun described(map: String, people: List<Whereabouts>): String {
    var words = map
    for (one in people) words += " " + stringResource(Res.string.where_map_person, one.name, one.place, one.ago)
    return words
}

@Composable
internal fun figures(people: List<Whereabouts>): List<Figure> {
    val all = mutableListOf<Figure>()
    for (one in people) all += Figure(one.seen.point, one.seen.member.kind, stringResource(Res.string.where_label, one.name, one.ago), if (one.seen.showing == Showing.Exact) null else ROUGH_KM)
    return all
}

/** How far around the middle of its square a rough position is drawn. */
private const val ROUGH_KM = 0.5
