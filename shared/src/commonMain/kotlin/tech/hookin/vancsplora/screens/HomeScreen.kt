package tech.hookin.vancsplora.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.input.TextFieldState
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.data.Bundled
import tech.hookin.vancsplora.data.Live
import tech.hookin.vancsplora.data.Saved
import tech.hookin.vancsplora.data.isMember
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.*
import tech.hookin.vancsplora.ui.map.GeoBounds
import tech.hookin.vancsplora.ui.map.GeoMap

/** Lines longer than this are tiring to read on a wide screen. */
private val READING = 640.dp

private enum class HomeChoice { Address, Area, None }

/** Where the address search stands. Nothing is searched until the reader presses Search. */
private sealed interface Lookup {
    data object Idle : Lookup
    data object Busy : Lookup
    data object Offline : Lookup
    data class Found(val matches: List<GeoMatch>) : Lookup
}

/**
 * "Where you live": an exact address, a neighbourhood, or nothing (downtown). The choice stays on this device;
 * only the typed address goes to our server, once, when Search is pressed.
 */
@Composable
fun HomeScreen(saved: Saved, live: Live, onBack: () -> Unit) =
    HomePicker(saved, live) { home, justSaved, onRemove -> Intro(home, justSaved, onBack, onRemove) }

/**
 * The choices, map and privacy notes of "Where you live", under a [header] the caller draws: the Where you live page
 * has a back link, the intro tutorial its own words. [header] gets the home now, whether it was just chosen, and a
 * way to remove it. [underStatusBar] leaves room for the clock on phones when nothing above the page does.
 */
@Composable
fun HomePicker(
    saved: Saved,
    live: Live,
    underStatusBar: Boolean = true,
    header: @Composable ColumnScope.(home: Home?, justSaved: Boolean, onRemove: () -> Unit) -> Unit,
) {
    val home = saved.home
    val wide = LocalWide.current
    var choice by rememberSaveable {
        mutableStateOf(
            when (home?.kind) {
                Home.Kind.Exact -> HomeChoice.Address
                Home.Kind.Area -> HomeChoice.Area
                null -> HomeChoice.Address
            },
        )
    }
    var justSaved by remember { mutableStateOf(false) }
    val address = rememberTextFieldState()
    val filter = rememberTextFieldState()
    var lookup by remember { mutableStateOf<Lookup>(Lookup.Idle) }
    val scope = rememberCoroutineScope()
    val all = Bundled.neighbourhoods.current().orEmpty()
    val query = filter.text.toString()
    val areas = remember(all, query) { sortNeighbourhoods(all.filter { it.matches(query) }) }

    fun choose(value: Home?) {
        saved.chooseHome(value)
        justSaved = true
    }

    fun search() {
        val text = address.text.toString()
        if (text.isBlank() || lookup == Lookup.Busy) return
        lookup = Lookup.Busy
        scope.launch { lookup = live.geocode(text)?.let { Lookup.Found(it.take(5)) } ?: Lookup.Offline }
    }

    val intro: @Composable ColumnScope.() -> Unit = { header(home, justSaved) { choose(null) } }
    val map: @Composable (Modifier) -> Unit = { m -> HomeMap(home, m) }

    Page {
        if (wide) {
            block(top = 28, key = "top") {
                Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                    Column(Modifier.weight(1f), content = intro)
                    map(Modifier.weight(1f).height(320.dp).clip(MaterialTheme.shapes.small))
                }
            }
        } else {
            block(key = "top") {
                if (underStatusBar) Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
                intro()
            }
            item("map") { map(Modifier.padding(top = 18.dp).fillMaxWidth().height(220.dp)) }
        }
        block(top = 28, key = "choices") {
            Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                HomeChoice.entries.forEach { c ->
                    Chip(stringResource(c.label), choice == c, single = true) { choice = c }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Cozy.colors.line))
        }
        when (choice) {
            HomeChoice.Address -> addressPart(address, lookup, home, ::search, onPick = { choose(Home(Home.Kind.Exact, it.label, it.point)) }) {
                choice = HomeChoice.Area
            }
            HomeChoice.Area -> areaPart(filter, areas, home) { choose(Home(Home.Kind.Area, "${it.name}, ${it.city}", it.point)) }
            HomeChoice.None -> block(top = 16, key = "none") {
                Text(stringResource(Res.string.home_none_body), Modifier.widthIn(max = READING), style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(14.dp))
                if (home == null) Text(stringResource(Res.string.home_none_chosen), style = Cozy.data, color = Cozy.colors.leather)
                else PrimaryButton(stringResource(Res.string.home_none_use)) { choose(null) }
            }
        }
        block(top = 36, key = "privacy") { Privacy() }
    }
}

private val HomeChoice.label
    get() = when (this) {
        HomeChoice.Address -> Res.string.home_choice_address
        HomeChoice.Area -> Res.string.home_choice_area
        HomeChoice.None -> Res.string.home_choice_none
    }

/** The arrow points back: the shared one, turned round. */
@Composable
internal fun BackAction(onClick: () -> Unit) = Row(
    Modifier.clip(MaterialTheme.shapes.small).clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(end = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(6.dp),
) {
    Icon(CozyIcons.Arrow, null, Modifier.size(18.dp).rotate(180f), tint = Cozy.colors.leather)
    Text(stringResource(Res.string.back), style = MaterialTheme.typography.labelLarge, color = Cozy.colors.leather)
}

@Composable
private fun Intro(home: Home?, justSaved: Boolean, onBack: () -> Unit, onRemove: () -> Unit) {
    BackAction(onBack)
    Spacer(Modifier.height(8.dp))
    Eyebrow(stringResource(Res.string.home_eyebrow))
    Spacer(Modifier.height(6.dp))
    Text(stringResource(Res.string.home_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.displaySmall)
    Spacer(Modifier.height(8.dp))
    Text(stringResource(Res.string.home_intro), style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.inkSoft)
    Spacer(Modifier.height(18.dp))
    Text(stringResource(Res.string.home_now).uppercase(), style = Cozy.data, color = Cozy.colors.inkSoft)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(home?.label ?: stringResource(Res.string.home_now_downtown), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        if (home != null) TextAction(stringResource(Res.string.home_remove), CozyIcons.Clear, onClick = onRemove)
    }
    if (justSaved) {
        Text(
            stringResource(if (home != null) Res.string.home_saved else Res.string.home_none_chosen),
            style = MaterialTheme.typography.bodyMedium,
            color = Cozy.colors.leather,
        )
        TextAction(stringResource(Res.string.home_back_today), onClick = onBack)
    }
}

private fun LazyListScope.addressPart(
    address: TextFieldState,
    lookup: Lookup,
    home: Home?,
    onSearch: () -> Unit,
    onPick: (GeoMatch) -> Unit,
    onArea: () -> Unit,
) {
    block(top = 16, key = "address") {
        Text(stringResource(Res.string.home_address_body), Modifier.widthIn(max = READING), style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(14.dp))
        val button: @Composable () -> Unit = {
            PrimaryButton(stringResource(if (lookup == Lookup.Busy) Res.string.home_address_searching else Res.string.home_address_search), onClick = onSearch)
        }
        if (LocalWide.current) {
            Row(Modifier.widthIn(max = READING), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(1f)) { SearchField(address, stringResource(Res.string.home_address_hint)) }
                button()
            }
        } else {
            SearchField(address, stringResource(Res.string.home_address_hint))
            Spacer(Modifier.height(10.dp))
            button()
        }
        Spacer(Modifier.height(14.dp))
        when (lookup) {
            Lookup.Offline -> {
                Text(stringResource(Res.string.home_address_offline), style = MaterialTheme.typography.bodyMedium, color = Cozy.colors.inkSoft)
                TextAction(stringResource(Res.string.home_choice_area), onClick = onArea)
            }
            is Lookup.Found -> if (lookup.matches.isEmpty()) {
                Text(stringResource(Res.string.home_address_none), style = MaterialTheme.typography.bodyMedium)
                TextAction(stringResource(Res.string.home_choice_area), onClick = onArea)
            } else {
                SectionTitle(stringResource(Res.string.home_address_pick))
            }
            else -> {}
        }
    }
    if (lookup is Lookup.Found && lookup.matches.isNotEmpty()) {
        items(lookup.matches, key = { "match-${it.label}" }) { match ->
            PickRow(match.label, null, home?.kind == Home.Kind.Exact && home.point == match.point, Modifier.animateItem()) { onPick(match) }
        }
        block(top = 8, key = "source") {
            Text(stringResource(Res.string.home_address_source), style = Cozy.data, color = Cozy.colors.inkSoft)
        }
    }
}

private fun LazyListScope.areaPart(filter: TextFieldState, areas: List<Neighbourhood>, home: Home?, onPick: (Neighbourhood) -> Unit) {
    block(top = 16, key = "area") {
        Text(stringResource(Res.string.home_area_body), Modifier.widthIn(max = READING), style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(14.dp))
        SearchField(filter, stringResource(Res.string.home_area_hint))
        Spacer(Modifier.height(10.dp))
        if (areas.isEmpty()) Text(stringResource(Res.string.home_area_empty), style = MaterialTheme.typography.bodyMedium)
    }
    items(areas, key = { "area-${it.id}" }) { area ->
        PickRow(area.name, area.city, home?.kind == Home.Kind.Area && home.point == area.point, Modifier.animateItem()) { onPick(area) }
    }
}

/** One choice in a list: the name, its city beside it, and a tick when it is the one chosen. */
@Composable
private fun PickRow(name: String, city: String?, chosen: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = Cozy.colors
    Column(modifier.widthIn(max = 1000.dp).fillMaxWidth().padding(horizontal = 20.dp)) {
        Row(
            Modifier.widthIn(max = READING).fillMaxWidth().selectable(chosen, role = Role.RadioButton, onClick = onClick).heightIn(min = 48.dp).padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall)
            city?.let {
                Spacer(Modifier.width(10.dp))
                Text(it, Modifier.weight(1f), style = Cozy.data, color = c.inkSoft)
            } ?: Spacer(Modifier.weight(1f))
            if (chosen) {
                Spacer(Modifier.width(8.dp))
                Icon(CozyIcons.Check, stringResource(Res.string.home_chosen), Modifier.size(20.dp), tint = c.leather)
            }
        }
        Box(Modifier.widthIn(max = READING).fillMaxWidth().height(1.dp).background(c.line))
    }
}

@Composable
private fun Privacy() {
    SectionTitle(stringResource(Res.string.home_privacy_title))
    Spacer(Modifier.height(8.dp))
    listOfNotNull(Res.string.home_privacy_device, Res.string.home_privacy_sort, Res.string.home_privacy_member.takeIf { isMember }, Res.string.home_privacy_search).forEach {
        Text(stringResource(it), Modifier.widthIn(max = READING).padding(vertical = 5.dp), style = MaterialTheme.typography.bodyMedium, color = Cozy.colors.inkSoft)
    }
}

/** A small map around the chosen point. When it changes, the marker drops in from above and settles. */
@Composable
private fun HomeMap(home: Home?, modifier: Modifier) {
    val point = home?.point ?: Geo.DOWNTOWN
    val reduce = LocalReduceMotion.current
    val drop = remember(point) { Animatable(if (reduce) 1f else 0f) }
    LaunchedEffect(point, reduce) {
        if (reduce) drop.snapTo(1f) else drop.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow))
    }
    val bounds = remember(point, home?.kind) {
        GeoBounds(point.lon, point.lat, point.lon, point.lat).padded(if (home?.kind == Home.Kind.Exact) 5.0 else 7.0)
    }
    val description = if (home != null) stringResource(Res.string.home_map_description, home.label) else stringResource(Res.string.home_map_downtown)
    val c = Cozy.colors
    GeoMap(bounds, description, modifier, streets = true) { project ->
        val at = project(point)
        // An area is a neighbourhood's centre, so a soft ring says "around here" rather than "this door".
        if (home?.kind == Home.Kind.Area) {
            drawCircle(c.leather.copy(alpha = 0.14f), project.pxPerKm * 0.9f, at)
            drawCircle(c.leather, project.pxPerKm * 0.9f, at, style = Stroke(1.5f * density))
        }
        homePin(at, drop.value, c.ink, c.paper)
    }
}

private fun DrawScope.homePin(at: Offset, landed: Float, ink: Color, paper: Color) {
    val lift = (1f - landed) * 40f * density
    drawCircle(ink.copy(alpha = 0.2f * landed.coerceIn(0f, 1f)), 10f * density, at)
    val top = at - Offset(0f, lift)
    drawCircle(paper, 10f * density, top)
    drawCircle(ink, 8f * density, top)
    drawCircle(paper, 3f * density, top)
}
