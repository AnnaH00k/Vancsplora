package tech.hookin.vancsplora.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.PI
import kotlin.math.cos
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.data.Members
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.*
import tech.hookin.vancsplora.ui.map.*

/** The tab of the crew: where everyone is, the lists of the household, and who belongs to it. */
@Composable
internal fun CrewScreen(members: Members, onJoin: () -> Unit, onWhere: () -> Unit, onList: (String) -> Unit, onPerson: (String) -> Unit) {
    val crew = members.crew
    val title = stringResource(Res.string.crew_title)
    if (!crew.joined) {
        val none = stringResource(Res.string.crew_none)
        Page {
            pageHeader(title, none)
            block(top = 20, key = "join") {
                if (crew.thrownOut) { Notice(stringResource(Res.string.crew_thrown_out)); Spacer(Modifier.height(14.dp)) }
                PrimaryButton(stringResource(Res.string.crew_join), onClick = onJoin)
            }
        }
        return
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // The server says when something changes on other phones. This is for what changed on this one, and for when it cannot be heard.
    LaunchedEffect(crew.session, lifecycle, members.beacon.told, members.beacon.state) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { crew.refresh(); while (true) { crew.loadSeen(); delay(1.minutes) } } }
    val people = whereabouts(members)
    val (near, far) = people.partition { it.seen.inTown || onRegion(it.seen.point) }
    val intro = stringResource(Res.string.crew_intro)
    var inviting by remember { mutableStateOf(false) }
    if (inviting) InviteDialog(members) { inviting = false }
    Page {
        pageHeader(title, intro) { modifier -> CrewMap(near, modifier) }
        block(top = 18, key = "mine") { WhereCard(members, onWhere) }
        block(top = 28, key = "seen") {
            SectionTitle(stringResource(Res.string.where_everyone))
            if (people.isEmpty()) Quiet(stringResource(Res.string.where_none), Modifier.padding(top = 12.dp))
            people.forEach { one -> PersonRow(one, { onPerson(one.seen.member.id) }.takeIf { members.others.any { it.id == one.seen.member.id } }) }
            if (far.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                FarMap(far, Modifier.widthIn(max = 640.dp).align(Alignment.CenterHorizontally))
            }
        }
        block(top = 36, key = "lists") { ListsSection(members, onList) }
        block(top = 36, key = "household") {
            SectionTitle(stringResource(Res.string.crew_household))
            People(crew.account?.household, Res.string.crew_household_none, onPerson)
        }
        block(top = 28, key = "friends") {
            SectionTitle(stringResource(Res.string.crew_friends))
            People(crew.account?.friends, Res.string.crew_friends_none, onPerson)
            if (crew.account?.owner == true) { Spacer(Modifier.height(14.dp)); SecondaryButton(stringResource(Res.string.invite_someone)) { inviting = true } }
        }
    }
}

/** What the hand-drawn map of the region can show. */
private fun onRegion(p: GeoPoint) = p.lat in DRAWN.south + 0.1..DRAWN.north - 0.1 && p.lon in DRAWN.west + 0.1..DRAWN.east - 0.1

@Composable
private fun PersonRow(one: Whereabouts, onClick: (() -> Unit)?) = Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    PersonMark(one.seen.member.kind)
    Column(Modifier.weight(1f)) { DataRow(null, one.name, one.place, one.ago, onClick = onClick) }
}

@Composable
private fun People(people: List<Member>?, none: StringResource, onPerson: (String) -> Unit) {
    if (people == null) return Quiet(stringResource(Res.string.crew_loading), Modifier.padding(top = 12.dp))
    if (people.isEmpty()) return Quiet(stringResource(none), Modifier.padding(top = 12.dp))
    people.forEach { DataRow(null, it.name, stringResource(it.kind.label), stringResource(Res.string.person_open)) { onPerson(it.id) } }
}

@Composable
private fun labelStyle() = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, color = Cozy.colors.ink)

/** Everyone in and around Vancouver, on the same map as everything else. */
@Composable
private fun CrewMap(people: List<Whereabouts>, modifier: Modifier) = BoxWithConstraints(modifier) {
    val aspect = if (maxHeight.value > 0f) maxWidth.value / maxHeight.value else 1.4f
    val all = figures(people)
    val bounds = remember(people.map { it.seen.point }, aspect) { crewBounds(people.map { it.seen.point }, aspect) }
    val style = labelStyle()
    val text = rememberTextMeasurer()
    val c = Cozy.colors
    GeoMap(bounds, described(stringResource(Res.string.where_map), people), Modifier.fillMaxSize(), streets = bounds.isTown) { project ->
        crowd(all, all.map { text.measure(it.label, style) }, c, project.pxPerKm) { project(if (it.lat in bounds.south..bounds.north && it.lon in bounds.west..bounds.east) it else bounds.clamp(it)) }
    }
}

@Composable
private fun FarMap(people: List<Whereabouts>, modifier: Modifier) =
    WorldMap(figures(people), stringResource(Res.string.where_vancouver), described(stringResource(Res.string.where_world_map), people), labelStyle(), modifier)

/** A box in the shape of the map around [points], with room at the top for the clock and for everybody's hats. */
internal fun crewBounds(points: List<GeoPoint>, aspect: Float): GeoBounds {
    val around = GeoBounds.around(points)?.padded(3.0)?.belowTitle(0.3f) ?: GeoBounds.METRO
    val squeeze = cos(around.centre.lat * PI / 180)
    val w = maxOf((around.east - around.west) * squeeze, (around.north - around.south) * aspect) / squeeze / 2
    val h = w * squeeze / aspect
    val shaped = GeoBounds(around.centre.lon - w, around.centre.lat - h, around.centre.lon + w, around.centre.lat + h)
    // Past the end of the drawn coast everything would look like sea.
    return if (shaped.isTown || shaped.west >= DRAWN.west && shaped.east <= DRAWN.east && shaped.south >= DRAWN.south && shaped.north <= DRAWN.north) shaped else overviewBounds(points, aspect)
}

// ---- Lists ----

private val ChecklistKind?.label get() = if (this == ChecklistKind.Shopping) Res.string.board_shopping else Res.string.board_todo

@Composable
private fun ColumnScope.ListsSection(members: Members, onList: (String) -> Unit) {
    val board = members.board
    var adding by remember { mutableStateOf(false) }
    if (adding) NewListDialog({ name, kind -> board.addList(name, kind)?.let { adding = false; onList(it.id) } }) { adding = false }
    SectionTitle(stringResource(Res.string.board_title)) { TextAction(stringResource(Res.string.board_new), CozyIcons.Plus) { adding = true } }
    val lists = Checklists.lists(board.entries.values)
    if (lists.isEmpty()) Quiet(stringResource(Res.string.board_empty), Modifier.padding(top = 12.dp))
    lists.forEach { list ->
        val open = Checklists.lines(board.entries.values, list.id).count { !it.done }
        val count = if (open == 0) stringResource(Res.string.board_nothing_open) else pluralStringResource(Res.plurals.board_open, open, open)
        DataRow(null, list.text, stringResource(Res.string.board_row, stringResource(list.kind.label), count)) { onList(list.id) }
    }
    BoardState(members)
}

/** Only when something is not as it should be. */
@Composable
internal fun BoardState(members: Members) {
    val board = members.board
    if (board.due && board.trouble != null) Quiet(stringResource(Res.string.board_waiting), Modifier.padding(top = 10.dp))
    if (board.onlyHere > 0) Quiet(pluralStringResource(Res.plurals.board_only_here, board.onlyHere, board.onlyHere), Modifier.padding(top = 10.dp))
}

@Composable
private fun NewListDialog(onMake: (String, ChecklistKind) -> Unit, onDismiss: () -> Unit) {
    val name = rememberTextFieldState()
    var kind by remember { mutableStateOf(ChecklistKind.Shopping) }
    PaperDialog(stringResource(Res.string.board_new), onDismiss) {
        Text(stringResource(Res.string.board_kind), style = MaterialTheme.typography.labelLarge, color = Cozy.colors.inkSoft)
        Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            ChecklistKind.entries.forEach { Chip(stringResource(it.label), it == kind, single = true) { kind = it } }
        }
        Spacer(Modifier.height(8.dp))
        val make = { onMake(name.text.toString(), kind) }
        TextEntry(name, stringResource(Res.string.board_name), max = MemberApi.MAX_ENTRY, keyboard = KeyboardOptions(KeyboardCapitalization.Sentences), onEnter = make)
        Spacer(Modifier.height(16.dp))
        PrimaryButton(stringResource(Res.string.board_make), Modifier.fillMaxWidth(), make)
        TextAction(stringResource(Res.string.back), CozyIcons.Back, onDismiss)
    }
}
