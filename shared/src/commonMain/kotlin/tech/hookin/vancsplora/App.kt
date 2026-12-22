package tech.hookin.vancsplora

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.data.Live
import tech.hookin.vancsplora.data.Saved
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.screens.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.theme.CozyTheme
import tech.hookin.vancsplora.ui.CozyIcons
import tech.hookin.vancsplora.ui.LocalReduceMotion
import tech.hookin.vancsplora.ui.LocalWide
import tech.hookin.vancsplora.ui.systemReducesMotion

enum class Tab(val route: String, val label: StringResource, val icon: ImageVector) {
    Today("today", Res.string.tab_today, CozyIcons.Today),
    Trips("trips", Res.string.tab_trips, CozyIcons.Trips),
    Events("events", Res.string.tab_events, CozyIcons.Events),
    Places("places", Res.string.tab_places, CozyIcons.Places),
}

/** A trip's page sits under the Trips tab, so the tab stays lit. */
private const val TRIP = "trips"

/** "Where you live" belongs to Today: no tab of its own, so Today stays lit. */
private const val HOME = "home"

/** Streaming in Canada sits under Events, so that tab stays lit. */
private const val STREAMING = "events/streaming"

/** [onNavigationReady] lets the web version tie navigation to the address bar and back button. */
@Composable
fun App(onNavigationReady: suspend (NavController) -> Unit = {}) = CozyTheme {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val current = Tab.entries.firstOrNull { entry?.destination?.route?.substringBefore('/') == it.route } ?: Tab.Today
    val saved = remember { Saved() }
    val live = remember { Live() }
    // The tour shows on first launch, before the tabs; a link at the end of it may name where to go next.
    val showIntro = !saved.introSeen
    var afterIntro by remember { mutableStateOf<AfterIntro?>(null) }

    fun open(tab: Tab) = nav.navigate(tab.route) {
        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }

    fun openTrip(id: String) = nav.navigate("$TRIP/$id")

    Surface(Modifier.fillMaxSize(), color = Cozy.colors.paper, contentColor = Cozy.colors.ink) {
        BoxWithConstraints {
            val wide = maxWidth >= 800.dp
            CompositionLocalProvider(LocalWide provides wide, LocalReduceMotion provides systemReducesMotion()) {
                if (showIntro) IntroScreen(saved, live) { then -> afterIntro = then; saved.finishIntro() }
                else Row(Modifier.fillMaxSize()) {
                    if (wide) SideRail(current, ::open)
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        NavHost(nav, Tab.Today.route, Modifier.weight(1f).fillMaxWidth()) {
                            composable(Tab.Today.route) {
                                TodayScreen(
                                    saved = saved,
                                    live = live,
                                    onTrip = ::openTrip,
                                    onTrips = { open(Tab.Trips) },
                                    onEvents = { open(Tab.Events) },
                                    onPlaces = { open(Tab.Places) },
                                    onStreaming = { nav.navigate(STREAMING) },
                                    onHome = { nav.navigate(HOME) },
                                    onIntro = { saved.replayIntro() },
                                )
                            }
                            composable(HOME) { HomeScreen(saved, live, onBack = { if (!nav.popBackStack()) open(Tab.Today) }) }
                            composable(Tab.Trips.route) { TripsScreen(saved, ::openTrip) }
                            composable("$TRIP/{id}") { stop ->
                                TripDetailScreen(stop.savedStateHandle.get<String>("id").orEmpty(), saved, live, onBack = { if (!nav.popBackStack()) open(Tab.Trips) })
                            }
                            composable(Tab.Events.route) { EventsScreen(live, saved.home, onStreaming = { nav.navigate(STREAMING) }) }
                            composable(STREAMING) { StreamingScreen(onBack = { if (!nav.popBackStack()) open(Tab.Events) }) }
                            composable(Tab.Places.route) { PlacesScreen(live, saved, onChangeHome = { nav.navigate(HOME) }) }
                        }
                        if (!wide) BottomTabs(current, ::open)
                    }
                }
            }
        }
    }
    // The tabs, and with them the navigation graph, exist only once the tour is over.
    if (!showIntro) {
        LaunchedEffect(nav) { onNavigationReady(nav) }
        LaunchedEffect(afterIntro) {
            if (afterIntro == AfterIntro.Streaming) nav.navigate(STREAMING)
            afterIntro = null
        }
    }
}

@Composable
private fun SideRail(current: Tab, onOpen: (Tab) -> Unit) = Row(Modifier.fillMaxHeight()) {
    Column(
        Modifier.width(208.dp).fillMaxHeight()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start))
            .verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 26.dp).selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            stringResource(Res.string.app_name),
            Modifier.padding(start = 12.dp, bottom = 22.dp),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
        )
        Tab.entries.forEach { tab ->
            val on = tab == current
            Row(
                Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
                    .background(if (on) Cozy.colors.cedarSoft else Cozy.colors.paper)
                    .selectable(on, role = Role.Tab) { onOpen(tab) }.heightIn(min = 48.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(tab.icon, null, tint = if (on) Cozy.colors.lantern else Cozy.colors.inkSoft)
                Text(
                    stringResource(tab.label),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = if (on) FontWeight.Bold else FontWeight.Medium),
                    color = if (on) Cozy.colors.ink else Cozy.colors.inkSoft,
                )
            }
        }
    }
    VerticalDivider(color = Cozy.colors.line)
}

/** Plain labels with line icons. The current tab is bold ink under a short orange bar: weight, not colour alone. */
@Composable
private fun BottomTabs(current: Tab, onOpen: (Tab) -> Unit) = Column(Modifier.background(Cozy.colors.paper)) {
    HorizontalDivider(color = Cozy.colors.line)
    Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).selectableGroup()) {
        Tab.entries.forEach { tab ->
            val on = tab == current
            Column(
                Modifier.weight(1f).selectable(on, role = Role.Tab) { onOpen(tab) }.heightIn(min = 60.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.width(36.dp).height(3.dp).background(if (on) Cozy.colors.lantern else Cozy.colors.paper))
                Spacer(Modifier.height(7.dp))
                Icon(tab.icon, null, Modifier.size(22.dp), tint = if (on) Cozy.colors.ink else Cozy.colors.inkSoft)
                Spacer(Modifier.height(3.dp))
                Text(
                    stringResource(tab.label),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = if (on) FontWeight.Bold else FontWeight.Medium),
                    maxLines = 1,
                    color = if (on) Cozy.colors.ink else Cozy.colors.inkSoft,
                )
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}
