package tech.hookin.vancsplora

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.data.Atlas
import tech.hookin.vancsplora.data.Beacon
import tech.hookin.vancsplora.data.KeepInStep
import tech.hookin.vancsplora.data.Live
import tech.hookin.vancsplora.data.LocalAtlas
import tech.hookin.vancsplora.data.LocalMembers
import tech.hookin.vancsplora.data.Members
import tech.hookin.vancsplora.data.Saved
import tech.hookin.vancsplora.data.Town
import tech.hookin.vancsplora.data.hasAccounts
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.screens.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.theme.CozyTheme
import tech.hookin.vancsplora.theme.SystemFollows
import tech.hookin.vancsplora.theme.isDark
import tech.hookin.vancsplora.ui.Chip
import tech.hookin.vancsplora.ui.CozyIcons
import tech.hookin.vancsplora.ui.LocalReduceMotion
import tech.hookin.vancsplora.ui.LocalWide
import tech.hookin.vancsplora.ui.TapClosesKeyboard
import tech.hookin.vancsplora.ui.map.Paper
import tech.hookin.vancsplora.ui.map.paperGrain
import tech.hookin.vancsplora.ui.systemReducesMotion

enum class Tab(val route: String, val label: StringResource, val icon: ImageVector) {
    Today("today", Res.string.tab_today, CozyIcons.Today),
    Explore("explore", Res.string.tab_explore, CozyIcons.Explore),
    Map("map", Res.string.tab_map, CozyIcons.Map),
    /** On phones only: without accounts there is no crew. */
    Crew("crew", Res.string.tab_crew, CozyIcons.Crew),
    Profile("profile", Res.string.tab_profile, CozyIcons.Profile),
}

/** The pages of Explore, side by side under one tab. */
private enum class Explore(val label: StringResource) {
    Search(Res.string.tab_search),
    Trips(Res.string.tab_trips),
    Events(Res.string.tab_events),
    Streaming(Res.string.tab_streaming),
    Store(Res.string.tab_store),
}

/** How long a page takes to leave and the next one to arrive, in milliseconds. */
private const val PAGE_OUT = 90
private const val PAGE_IN = 220

/** A trip's page sits under Explore, so the tab stays lit. */
private const val TRIP = "explore/trip"

/** "Where you live" is one of the settings, so it sits under Profile. */
private const val HOME = "profile/home"

/** Also a setting. A notification leads to it. */
private const val ALIEN = "profile/alien"

/** An invitation leads to the first, the second comes right after joining, and the third is one list of the household. */
private const val JOIN = "crew/join"
private const val WHERE = "crew/where"
private const val LIST = "crew/list"

/** The page of one of the others. */
private const val PERSON = "crew/person"

/**
 * [phone] is what the app runs on. Without one, as on the web, nothing about accounts shows. [onNavigationReady] lets
 * the web version tie navigation to the address bar and back button.
 */
@Composable
fun App(phone: Phone? = null, onNavigationReady: suspend (NavController) -> Unit = {}) {
    val saved = remember { Saved() }
    val dark = saved.look.isDark()
    SystemFollows(saved.look, dark)
    CozyTheme(dark) { Pages(phone, saved, onNavigationReady) }
}

@Composable
private fun Pages(phone: Phone?, saved: Saved, onNavigationReady: suspend (NavController) -> Unit) {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val current = Tab.entries.firstOrNull { entry?.destination?.route?.substringBefore('/') == it.route } ?: Tab.Today
    val live = remember { Live() }
    val atlas = remember { Atlas(live) }
    LaunchedEffect(atlas) { atlas.refresh() }
    // On phones the places are on the disk already, so the map finds them ready. On the web it waits until it is opened.
    if (phone != null) LaunchedEffect(Unit) { delay(2.seconds); Town.load() }
    val members = remember(phone) { phone?.takeIf { hasAccounts }?.let { Members(saved, it) } }
    members?.let { KeepInStep(it) }
    val tabs = Tab.entries.filter { it != Tab.Crew || members != null }
    /** The code from an invitation someone opened. */
    var invited by rememberSaveable { mutableStateOf("") }
    // The tour shows on first launch, before the tabs; a link at the end of it may name where to go next.
    val showIntro = !saved.introSeen
    var afterIntro by remember { mutableStateOf<AfterIntro?>(null) }

    val searched = remember { SearchMemory() }
    var explorePage by rememberSaveable { mutableStateOf(Explore.Search) }

    fun open(tab: Tab) {
        if (nav.currentDestination?.route == tab.route) return
        // A tab whose first page lies underneath goes back to it. Restoring it would only bring back what is on top.
        if (nav.popBackStack(tab.route, inclusive = false, saveState = tab == Tab.Today)) return
        nav.navigate(tab.route) {
            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
        // A tab may have been left from a page that belongs to another one, such as a saved trip opened in Profile.
        if (nav.currentDestination?.route?.substringBefore('/') != tab.route) nav.popBackStack(tab.route, inclusive = false)
    }

    fun openTrip(id: String) = nav.navigate("$TRIP/$id")

    fun explore(page: Explore) {
        explorePage = page
        open(Tab.Explore)
        nav.popBackStack(Tab.Explore.route, inclusive = false)
    }

    Surface(Modifier.fillMaxSize(), color = Cozy.colors.paper, contentColor = Cozy.colors.ink) { TapClosesKeyboard {
        val colours = Cozy.colors
        Spacer(Modifier.fillMaxSize().drawBehind { paperGrain(Paper.grain, colours) })
        BoxWithConstraints {
            val wide = maxWidth >= 800.dp
            CompositionLocalProvider(LocalWide provides wide, LocalReduceMotion provides systemReducesMotion(), LocalAtlas provides atlas, LocalMembers provides members) {
                members?.let { BellQuestion(it) }
                val still = LocalReduceMotion.current
                if (showIntro) IntroScreen(saved, live) { then -> afterIntro = then; saved.finishIntro() }
                else Row(Modifier.fillMaxSize()) {
                    if (wide) SideRail(tabs, current, ::open)
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        NavHost(
                            nav, Tab.Today.route, Modifier.weight(1f).fillMaxWidth(),
                            // One page is gone before the next one comes. They have no background of their own, so
                            // drawn over each other their texts would mix.
                            enterTransition = { if (still) EnterTransition.None else fadeIn(tween(PAGE_IN, delayMillis = PAGE_OUT)) },
                            exitTransition = { if (still) ExitTransition.None else fadeOut(tween(PAGE_OUT)) },
                        ) {
                            composable(Tab.Today.route) {
                                TodayScreen(
                                    saved = saved,
                                    live = live,
                                    onTrip = ::openTrip,
                                    onEvents = { explore(Explore.Events) },
                                    onPlaces = { open(Tab.Map) },
                                    onStreaming = { explore(Explore.Streaming) },
                                    onHome = { nav.navigate(HOME) },
                                )
                            }
                            composable(Tab.Explore.route) {
                                ExplorePages(explorePage, { explorePage = it }) { page ->
                                    when (page) {
                                        Explore.Search -> SearchScreen(saved, live, searched, ::openTrip)
                                        Explore.Trips -> TripsScreen(saved, ::openTrip)
                                        Explore.Events -> EventsScreen(live, saved)
                                        Explore.Streaming -> StreamingScreen(live, saved, onStore = { explorePage = Explore.Store })
                                        Explore.Store -> VideoStoreScreen(live, saved, onSearch = { explorePage = Explore.Streaming })
                                    }
                                }
                            }
                            composable("$TRIP/{id}") { stop ->
                                TripDetailScreen(stop.savedStateHandle.get<String>("id").orEmpty(), saved, live, onBack = { if (!nav.popBackStack()) explore(Explore.Trips) })
                            }
                            composable(Tab.Map.route) { PlacesScreen(live, saved, onChangeHome = { nav.navigate(HOME) }, onCrew = { open(Tab.Crew) }) }
                            composable(Tab.Profile.route) {
                                ProfileScreen(
                                    saved, ::openTrip, onTrips = { explore(Explore.Trips) }, onHome = { nav.navigate(HOME) }, onIntro = { saved.replayIntro() },
                                    onCrew = { open(Tab.Crew) }, onAlien = { nav.navigate(ALIEN) },
                                    onStore = { explore(Explore.Store) }, onMap = { open(Tab.Map) },
                                    onWhere = { nav.navigate(WHERE) { launchSingleTop = true } },
                                )
                            }
                            if (members != null) {
                                composable(Tab.Crew.route) {
                                    CrewScreen(members, onJoin = { invited = ""; nav.navigate(JOIN) }, onWhere = { nav.navigate(WHERE) { launchSingleTop = true } }, onList = { nav.navigate("$LIST/$it") }, onPerson = { nav.navigate("$PERSON/$it") { launchSingleTop = true } })
                                }
                                composable(JOIN) {
                                    JoinScreen(
                                        members, invited,
                                        onBack = { if (!nav.popBackStack()) open(Tab.Crew) },
                                        // An invitation may have been opened from anywhere.
                                        onCrew = { nav.popBackStack(JOIN, inclusive = true); open(Tab.Crew) },
                                        onJoined = {
                                            nav.popBackStack(JOIN, inclusive = true)
                                            open(Tab.Crew)
                                            // Not on a second phone, when the answer was given on the first.
                                            if (members.beacon.state == Beacon.State.Unasked) nav.navigate(WHERE)
                                        },
                                    )
                                }
                                composable(WHERE) { WhereScreen(members, onDone = { if (!nav.popBackStack(WHERE, inclusive = true)) open(Tab.Crew) }) }
                                composable("$LIST/{id}") { stop -> ListScreen(members, stop.savedStateHandle.get<String>("id").orEmpty(), onBack = { if (!nav.popBackStack()) open(Tab.Crew) }) }
                                composable("$PERSON/{id}") { stop -> PersonScreen(members, stop.savedStateHandle.get<String>("id").orEmpty(), onBack = { if (!nav.popBackStack()) open(Tab.Crew) }, onTrip = ::openTrip) }
                                composable(ALIEN) { AlienScreen(members, onBack = { if (!nav.popBackStack()) open(Tab.Profile) }, onJoin = { invited = ""; nav.navigate(JOIN) }) }
                            }
                            composable(HOME) { HomeScreen(saved, live, onBack = { if (!nav.popBackStack()) open(Tab.Profile) }) }
                        }
                        if (!wide) BottomTabs(tabs, current, ::open)
                    }
                }
            }
        }
    } }
    // The tabs, and with them the navigation graph, exist only once the tour is over.
    if (!showIntro) {
        LaunchedEffect(nav) {
            // The pages exist only once the first one is showing. Before that, an address to open would be refused.
            nav.currentBackStackEntryFlow.first()
            onNavigationReady(nav)
        }
        // Someone new opens an invitation, takes the tour, and only then gets to the page to join.
        if (members != null) LaunchedEffect(nav) {
            nav.currentBackStackEntryFlow.first()
            Arrivals.errand.collect { errand ->
                when (errand) {
                    is Errand.Join -> { invited = errand.code; nav.popBackStack(JOIN, inclusive = true); nav.navigate(JOIN) }
                    Errand.Wishes -> explore(Explore.Search)
                    Errand.Crew -> open(Tab.Crew)
                    Errand.Requests -> nav.navigate(ALIEN) { launchSingleTop = true }
                    null -> return@collect
                }
                Arrivals.errand.value = null
            }
        }
        LaunchedEffect(afterIntro) {
            if (afterIntro == AfterIntro.Streaming) explore(Explore.Streaming)
            // Someone who said in the tour who they are has not been asked yet whether they want to be seen.
            else if (afterIntro != null && members?.crew?.joined == true && members.beacon.state == Beacon.State.Unasked) {
                nav.currentBackStackEntryFlow.first()
                nav.navigate(WHERE) { launchSingleTop = true }
            }
            afterIntro = null
        }
    }
}

/**
 * The pages of [Explore] under the row that switches between them. Each keeps its filters and place in the list while
 * another shows. The row takes the status bar's space for the page.
 */
@Composable
private fun ExplorePages(current: Explore, onOpen: (Explore) -> Unit, content: @Composable (Explore) -> Unit) = Column(Modifier.fillMaxSize()) {
    val kept = rememberSaveableStateHolder()
    val still = LocalReduceMotion.current
    Row(
        Modifier.align(Alignment.CenterHorizontally).widthIn(max = 1000.dp).fillMaxWidth()
            .windowInsetsPadding(WindowInsets.statusBars).horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Explore.entries.forEach { page ->
            val sight = remember { BringIntoViewRequester() }
            // On a small phone the last ones are out of sight, also when something else on the page led there.
            if (page == current) LaunchedEffect(Unit) { sight.bringIntoView() }
            Box(Modifier.bringIntoViewRequester(sight)) { Chip(stringResource(page.label), page == current, single = true) { onOpen(page) } }
        }
    }
    HorizontalDivider(color = Cozy.colors.line)
    Box(Modifier.weight(1f).consumeWindowInsets(WindowInsets.statusBars)) {
        AnimatedContent(current, transitionSpec = { if (still) EnterTransition.None togetherWith ExitTransition.None else fadeIn(tween(PAGE_IN, delayMillis = PAGE_OUT)) togetherWith fadeOut(tween(PAGE_OUT)) }) { page ->
            kept.SaveableStateProvider(page.name) { content(page) }
        }
    }
}

@Composable
private fun SideRail(tabs: List<Tab>, current: Tab, onOpen: (Tab) -> Unit) = Row(Modifier.fillMaxHeight()) {
    Column(
        Modifier.width(208.dp).fillMaxHeight()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start))
            .verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 26.dp).selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            stringResource(Res.string.app_name),
            Modifier.padding(start = 12.dp, bottom = 22.dp),
            style = MaterialTheme.typography.titleLarge,
        )
        tabs.forEach { tab ->
            val on = tab == current
            Row(
                Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
                    .background(if (on) Cozy.colors.shade else Color.Transparent)
                    .selectable(on, role = Role.Tab) { onOpen(tab) }.heightIn(min = 48.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(tab.icon, null, tint = if (on) Cozy.colors.leather else Cozy.colors.inkSoft)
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

/**
 * Plain labels with line icons. The current tab is bold ink under a short leather bar: weight, not colour alone. The
 * labels grow with the reader's text only as far as five of them fit on a narrow phone.
 */
@Composable
private fun BottomTabs(tabs: List<Tab>, current: Tab, onOpen: (Tab) -> Unit) = Column {
    HorizontalDivider(color = Cozy.colors.line)
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.3f))) {
        Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).selectableGroup()) {
            tabs.forEach { tab ->
                val on = tab == current
                val label = stringResource(tab.label)
                Column(
                    // A long name on a narrow phone needs more room than the others.
                    Modifier.weight(label.length.coerceIn(7, 14).toFloat()).selectable(on, role = Role.Tab) { onOpen(tab) }.heightIn(min = 60.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.width(36.dp).height(3.dp).background(if (on) Cozy.colors.leather else Color.Transparent))
                    Spacer(Modifier.height(7.dp))
                    Icon(tab.icon, null, Modifier.size(22.dp), tint = if (on) Cozy.colors.ink else Cozy.colors.inkSoft)
                    Spacer(Modifier.height(3.dp))
                    Text(
                        label,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = if (on) FontWeight.Bold else FontWeight.Medium),
                        maxLines = 1,
                        color = if (on) Cozy.colors.ink else Cozy.colors.inkSoft,
                    )
                    Spacer(Modifier.height(6.dp))
                }
            }
        }
    }
}
