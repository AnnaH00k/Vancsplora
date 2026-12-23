package tech.hookin.vancsplora.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.AppConfig
import tech.hookin.vancsplora.Arrivals
import tech.hookin.vancsplora.Errand
import tech.hookin.vancsplora.VancouverTime
import tech.hookin.vancsplora.data.Bundled
import tech.hookin.vancsplora.data.Live
import tech.hookin.vancsplora.data.LocalAtlas
import tech.hookin.vancsplora.data.LocalMembers
import tech.hookin.vancsplora.data.Members
import tech.hookin.vancsplora.data.Reply
import tech.hookin.vancsplora.data.Saved
import tech.hookin.vancsplora.data.isMember
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.model.JoinRequest
import tech.hookin.vancsplora.model.Member
import tech.hookin.vancsplora.model.MemberKind
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.*
import tech.hookin.vancsplora.ui.TextEntry
import tech.hookin.vancsplora.ui.map.GeoBounds
import tech.hookin.vancsplora.ui.map.GeoMap
import tech.hookin.vancsplora.ui.map.RouteMap

private enum class IntroPage { Welcome, Who, Home, Trips, Near, Done }

/** Where to go once the intro is over: Today, or straight to streaming. */
enum class AfterIntro { Today, Streaming }

/**
 * A short tour on first launch: what the app is, where you live (set right here), trips with prices, nearest places,
 * and done. Skip is always there. Each page's drawing plays when the page settles, and with reduce motion it is
 * simply finished. On phones every page scrolls, so large text is never cut off.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun IntroScreen(saved: Saved, live: Live, onDone: (AfterIntro) -> Unit) {
    val members = LocalMembers.current
    // The build for the family knows its code. Everyone else may have come through an invitation, which can be the same code.
    var family by remember { mutableStateOf(members?.takeIf { !it.crew.joined }?.let { it.phone.family ?: (Arrivals.errand.value as? Errand.Join)?.code?.takeIf(String::isNotEmpty) }) }
    // Whoever took a profile with an address does not need to be asked for it. It can be changed in the settings.
    var known by rememberSaveable { mutableStateOf(members?.crew?.joined == true && saved.home != null) }
    val pages = remember(family, known) { IntroPage.entries.filter { (it != IntroPage.Who || family != null) && (it != IntroPage.Home || !known) } }
    val pager = rememberPagerState { pages.size }
    val scope = rememberCoroutineScope()
    val reduce = LocalReduceMotion.current
    val last = pager.currentPage == pages.lastIndex

    val now by rememberUpdatedState(pages)
    fun go(index: Int) {
        scope.launch { if (reduce) pager.scrollToPage(index) else pager.animateScrollToPage(index) }
    }

    // On some phones the link that started the app arrives only now, and it can also be opened in the middle of the tour.
    if (members != null && family == null) LaunchedEffect(Unit) {
        val code = Arrivals.errand.mapNotNull { (it as? Errand.Join)?.code?.takeIf(String::isNotEmpty) }.first()
        if (members.crew.joined) return@LaunchedEffect
        val begun = pager.currentPage > 0
        family = code
        // In a job of its own: this one ends with the change.
        if (begun) scope.launch { snapshotFlow { pager.pageCount }.first { IntroPage.Who in now }; pager.scrollToPage(now.indexOf(IntroPage.Who)) }
    }

    // The system back button turns back a page; on the first page it leaves as usual.
    BackHandler(enabled = pager.currentPage > 0) { go(pager.currentPage - 1) }

    // While someone types, the room goes to the page and not to the buttons below it.
    val density = LocalDensity.current
    val keyboard = WindowInsets.ime
    val typing by remember(density) { derivedStateOf { keyboard.getBottom(density) > 0 } }
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(
            Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(start = 20.dp, end = 8.dp).heightIn(min = 56.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(Res.string.app_name),
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge,
            )
            if (!last) PlainButton(stringResource(Res.string.intro_skip)) { onDone(AfterIntro.Today) }
        }
        HorizontalDivider(color = Cozy.colors.line)
        HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), key = { pages[it].name }) { index ->
            // Off-screen pages hold their finished drawing; the settled one plays it.
            val active = pager.settledPage == index
            CompositionLocalProvider(LocalReduceMotion provides (reduce || !active)) {
                when (pages[index]) {
                    IntroPage.Welcome -> WelcomePage(active)
                    IntroPage.Who -> WhoPage(members!!, family!!) { known = saved.home != null }
                    IntroPage.Home -> HomePage(saved, live)
                    IntroPage.Trips -> TripsPage(saved.home, active)
                    IntroPage.Near -> NearPage(saved.origin, saved.home, active)
                    IntroPage.Done -> DonePage(saved.home, active) { onDone(AfterIntro.Streaming) }
                }
            }
        }
        if (!typing) HorizontalDivider(color = Cozy.colors.line)
        if (!typing) Row(
            Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                if (pager.currentPage > 0) PlainButton(stringResource(Res.string.intro_back)) { go(pager.currentPage - 1) }
            }
            Dots(pager.currentPage, pages.size)
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                if (last) PrimaryButton(stringResource(Res.string.intro_start)) { onDone(AfterIntro.Today) }
                else PrimaryButton(stringResource(Res.string.intro_next)) { go(pager.currentPage + 1) }
            }
        }
    }
}

/** A text-only button with a full-size touch target, for Skip and Back. */
@Composable
private fun PlainButton(label: String, onClick: () -> Unit) = Box(
    Modifier.clip(MaterialTheme.shapes.small).clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 48.dp).padding(horizontal = 12.dp),
    contentAlignment = Alignment.Center,
) { Text(label, style = MaterialTheme.typography.labelLarge, color = Cozy.colors.ink) }

/** Where the tour stands: short bars, the current one long and dark. Read out as "Page 2 of 5". */
@Composable
private fun Dots(current: Int, count: Int) {
    val words = stringResource(Res.string.intro_page, current + 1, count)
    Row(
        Modifier.padding(horizontal = 12.dp).clearAndSetSemantics { contentDescription = words },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(count) { i ->
            val width by animateDpAsState(if (i == current) 22.dp else 8.dp, if (LocalReduceMotion.current) snap() else tween(250))
            Box(Modifier.width(width).height(4.dp).background(if (i == current) Cozy.colors.leather else Cozy.colors.line))
        }
    }
}

/**
 * One page of the tour: the drawing above the words on phones, beside them on wide screens. The page scrolls,
 * so nothing is cut off with large text.
 */
@Composable
private fun TourPage(art: @Composable (Modifier) -> Unit, words: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    if (LocalWide.current) {
        Box(Modifier.fillMaxSize().verticalScroll(scroll), contentAlignment = Alignment.Center) {
            Row(
                Modifier.widthIn(max = 1000.dp).fillMaxWidth().padding(horizontal = 32.dp, vertical = 32.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(40.dp),
            ) {
                Column(Modifier.weight(1f), content = words)
                art(Modifier.weight(1.1f).height(420.dp).clip(MaterialTheme.shapes.medium))
            }
        }
    } else {
        Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
            art(Modifier.fillMaxWidth().height(260.dp))
            Column(Modifier.padding(horizontal = 20.dp).padding(top = 22.dp, bottom = 24.dp), content = words)
        }
    }
}

@Composable
private fun ColumnScope.Words(eyebrow: StringResource, title: StringResource, body: StringResource) {
    Eyebrow(stringResource(eyebrow).uppercase())
    Spacer(Modifier.height(6.dp))
    Text(stringResource(title), Modifier.semantics { heading() }, style = MaterialTheme.typography.displaySmall)
    Spacer(Modifier.height(10.dp))
    Text(stringResource(body), style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.inkSoft)
}

@Composable
private fun Aside(text: String) {
    Spacer(Modifier.height(14.dp))
    Text(text, style = MaterialTheme.typography.bodyMedium, color = Cozy.colors.inkSoft)
}

/** 0 to 1 over [millis] while [active]; already 1 with reduce motion, which is also how inactive pages are told. */
@Composable
private fun reveal(active: Boolean, millis: Int): Float {
    val reduce = LocalReduceMotion.current
    val value = remember(active) { Animatable(if (reduce) 1f else 0f) }
    LaunchedEffect(active, reduce) {
        if (reduce) value.snapTo(1f) else value.animateTo(1f, tween(millis, delayMillis = 200, easing = LinearEasing))
    }
    return value.value
}

// ---- 1. Welcome: every trip pops onto the region map, nearest first ----

@Composable
private fun WelcomePage(active: Boolean) = TourPage(
    art = { m -> WelcomeMap(active, m) },
) {
    Words(Res.string.intro_welcome_eyebrow, Res.string.intro_welcome_title, Res.string.intro_welcome_body)
    Aside(stringResource(Res.string.intro_welcome_offline))
}

@Composable
private fun WelcomeMap(active: Boolean, modifier: Modifier) {
    val points = LocalAtlas.current.trips().orEmpty().mapNotNull { it.point }.sortedBy { Geo.km(Geo.DOWNTOWN, it) }
    val shown = reveal(active, 1600)
    val c = Cozy.colors
    BoxWithConstraints(modifier) {
        val aspect = if (maxHeight.value > 0f) maxWidth.value / maxHeight.value else 1.5f
        val bounds = remember(points, aspect) { overviewBounds(points + Geo.DOWNTOWN, aspect) }
        GeoMap(bounds, stringResource(Res.string.intro_welcome_map), Modifier.fillMaxSize()) { project ->
            points.map { bounds.clamp(it) }.forEachIndexed { i, p ->
                // Each trip gets its moment, then grows in over a short stretch.
                val start = i.toFloat() / points.size.coerceAtLeast(1)
                val grow = ((shown - start) * points.size / 3f).coerceIn(0f, 1f)
                if (grow > 0f) {
                    drawCircle(c.paper, 7f * density * grow, project(p))
                    drawCircle(c.ink, 5.5f * density * grow, project(p), style = Stroke(2f * density))
                }
            }
            startMarker(project(Geo.DOWNTOWN), c)
        }
    }
}

// ---- Who are you: the accounts someone prepared, to be taken with one tap ----

/** [code] is that of a family, or of a single invitation. Only the server knows which. */
@Composable
private fun WhoPage(members: Members, code: String, onCome: () -> Unit) {
    val crew = members.crew
    var people by remember { mutableStateOf<List<Member>?>(null) }
    val asking = rememberAsking()
    fun look() = asking.start { crew.family(code).also { if (it is Reply.Yes) people = it.value } }
    LaunchedEffect(code) { if (!crew.joined) look() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 24.dp)) {
            val me = crew.account?.me
            if (me != null) {
                Eyebrow(stringResource(Res.string.intro_who_eyebrow).uppercase())
                Spacer(Modifier.height(6.dp))
                Text(stringResource(Res.string.intro_who_hello, me.name), Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.displaySmall)
                Spacer(Modifier.height(10.dp))
                Text(stringResource(if (me.kind == MemberKind.Alien) Res.string.intro_who_alien else Res.string.intro_who_vancouverite), style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.inkSoft)
                members.saved.home?.let { Aside(stringResource(Res.string.intro_who_home, it.label)) }
                Aside(stringResource(Res.string.intro_who_change))
                return@Column
            }
            Words(Res.string.intro_who_eyebrow, Res.string.intro_who_title, Res.string.intro_who_body)
            Spacer(Modifier.height(18.dp))
            val names = people
            when {
                names != null && names.isEmpty() -> Text(stringResource(Res.string.intro_who_nobody), style = MaterialTheme.typography.bodyLarge)
                names != null -> WhoChoice(members, code, names, { people = it }, onCome)
                asking.no is Reply.Refused -> Text(
                    stringResource(if (members.phone.family == code) Res.string.intro_who_ended else Res.string.intro_who_invited), style = MaterialTheme.typography.bodyLarge,
                )
                asking.no != null -> {
                    Notice(wordsFor(asking.no))
                    Aside(stringResource(Res.string.intro_who_later))
                    TextAction(stringResource(Res.string.places_retry), onClick = ::look)
                }
                else -> Text(stringResource(Res.string.crew_busy), style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.inkSoft)
            }
        }
    }
}

/** The names someone prepared, and what happens when one is picked. [onPeople] gets the names anew when somebody else was quicker. [onOther] is for someone who is none of them. */
@Composable
internal fun ColumnScope.WhoChoice(members: Members, code: String, people: List<Member>, onPeople: (List<Member>) -> Unit, onCome: () -> Unit = {}, onOther: () -> Unit = {}) {
    val crew = members.crew
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    var other by rememberSaveable { mutableStateOf(false) }
    // What went wrong belongs to the name it was said about, also when that one has left the list.
    val pin = rememberTextFieldState()
    var short by remember { mutableStateOf(false) }
    var tried by remember { mutableStateOf<Member?>(null) }
    val coming = rememberAsking {
        // The invitation has done its work.
        if ((Arrivals.errand.value as? Errand.Join)?.code == code) Arrivals.errand.value = null
        onCome()
    }
    // The button must not wait unseen below a long list of names.
    val button = remember { BringIntoViewRequester() }
    LaunchedEffect(chosen) { if (chosen != null) { repeat(2) { withFrameNanos { } }; button.bringIntoView() } }

    val person = people.firstOrNull { it.id == chosen }
    Column(Modifier.selectableGroup()) {
        people.forEach { each -> WhoRow(each.name, stringResource(each.kind.label), each.id == chosen) { if (!coming.busy && chosen != each.id) { chosen = each.id; other = false; short = false; pin.clearText() } } }
        WhoRow(stringResource(Res.string.intro_who_other), null, other) { if (!coming.busy) { other = true; chosen = null; onOther() } }
    }
    val no = coming.no?.takeIf { person == null && !other || person?.id == tried?.id }
    if (person == null) no?.let { Notice(wordsFor(it), Modifier.padding(vertical = 8.dp)) }
    if (other) Aside(stringResource(Res.string.intro_who_other_body))
    if (person != null) {
        val focus = LocalFocusManager.current
        fun go() {
            // Without the keyboard, what the server says has room to be seen.
            focus.clearFocus()
            val typed = pin.text.filter { it.isDigit() }.toString()
            short = typed.length != JoinRequest.PIN_LENGTH
            if (short) return
            tried = person
            coming.start {
                // Where they live is theirs to say. What somebody else wrote down only fills the gap.
                crew.claim(code, person, typed, members.phone.platform, members.phone.device) { if (members.saved.home == null) members.saved.chooseHome(it) }
                    // The PIN was wrong, or somebody else was quicker. The names tell which.
                    .also { if (it is Reply.Refused) crew.family(code).let { now -> if (now is Reply.Yes) { if (now.value.none { each -> each.id == person.id }) chosen = null; onPeople(now.value) } } }
            }
        }
        Text(stringResource(Res.string.intro_who_pin, person.name), Modifier.padding(top = 8.dp, bottom = 4.dp), style = MaterialTheme.typography.labelLarge, color = Cozy.colors.inkSoft)
        TextEntry(pin, stringResource(Res.string.intro_who_pin_hint), max = JoinRequest.PIN_LENGTH, keyboard = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done), onEnter = ::go)
        if (short) Notice(stringResource(Res.string.intro_who_pin_short), Modifier.padding(vertical = 8.dp))
        else no?.let { Notice(wordsFor(it), Modifier.padding(vertical = 8.dp)) }
        Aside(stringResource(Res.string.join_stores))
        LinkAction(stringResource(Res.string.privacy), AppConfig.privacyUrl)
        Spacer(Modifier.height(8.dp))
        PrimaryButton(if (coming.busy) stringResource(Res.string.crew_busy) else stringResource(Res.string.intro_who_me, person.name), Modifier.fillMaxWidth().bringIntoViewRequester(button), ::go)
    }
}

/** One name to choose, large enough for a thumb. */
@Composable
private fun WhoRow(name: String, sub: String?, selected: Boolean, onClick: () -> Unit) {
    val c = Cozy.colors
    Row(
        Modifier.padding(bottom = 10.dp).fillMaxWidth().clip(MaterialTheme.shapes.small)
            .border(if (selected) 2.dp else 1.dp, if (selected) c.leather else c.line, MaterialTheme.shapes.small)
            .selectable(selected, role = Role.RadioButton, onClick = onClick).heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleLarge)
            sub?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.inkSoft) }
        }
        if (selected) Icon(CozyIcons.Check, null, Modifier.size(24.dp), tint = c.leather)
    }
}

// ---- 2. Where you live: the real picker, under the tour's own words ----

@Composable
private fun HomePage(saved: Saved, live: Live) = HomePicker(saved, live, underStatusBar = false) { home, justSaved, onRemove ->
    Spacer(Modifier.height(if (LocalWide.current) 0.dp else 20.dp))
    // Aliens live elsewhere, but they sleep somewhere.
    if (LocalMembers.current?.crew?.account?.me?.kind == MemberKind.Alien) Words(Res.string.intro_stay_eyebrow, Res.string.intro_stay_title, Res.string.intro_stay_body)
    else Words(Res.string.intro_home_eyebrow, Res.string.intro_home_title, Res.string.intro_home_body)
    Spacer(Modifier.height(16.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(Res.string.intro_home_now, home?.label ?: stringResource(Res.string.home_now_downtown)),
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
        )
        if (home != null) TextAction(stringResource(Res.string.home_remove), CozyIcons.Clear, onClick = onRemove)
    }
    Text(
        stringResource(if (justSaved) Res.string.intro_home_saved else Res.string.intro_home_later),
        style = MaterialTheme.typography.bodyMedium,
        color = if (justSaved) Cozy.colors.leather else Cozy.colors.inkSoft,
    )
}

// ---- 3. Trips: this week's trip drawn from home, and how prices read ----

@Composable
private fun TripsPage(home: Home?, active: Boolean) {
    val trip = LocalAtlas.current.trips()?.let { weeklyTrip(it, remember { VancouverTime.now().date }) }
    TourPage(art = { m -> TripArt(trip, home, active, m) }) {
        Words(Res.string.intro_trips_eyebrow, Res.string.intro_trips_title, Res.string.intro_trips_body)
        Spacer(Modifier.height(22.dp))
        SectionTitle(stringResource(Res.string.intro_trips_price_title))
        Spacer(Modifier.height(8.dp))
        Text(stringResource(Res.string.intro_trips_price_body), style = MaterialTheme.typography.bodyMedium)
        val price = trip?.price
        if (trip != null && price != null) {
            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(
                    if (price.forTwo) Res.string.intro_trips_example_two else Res.string.intro_trips_example,
                    trip.name,
                    priceFigures(price.low, price.high),
                ),
                style = Cozy.data,
                color = Cozy.colors.ink,
            )
        }
    }
}

@Composable
private fun TripArt(trip: Trip?, home: Home?, active: Boolean, modifier: Modifier) {
    if (trip == null || trip.legs.isEmpty()) {
        GeoMap(GeoBounds.METRO, "", modifier)
        return
    }
    val from = stringResource(if (home != null) Res.string.intro_from_home else Res.string.intro_from_downtown)
    RouteMap(
        legs = trip.legs,
        description = stringResource(Res.string.intro_trips_map, trip.name, from),
        modifier = modifier,
        home = home?.point,
        playKey = trip.id to active,
    )
}

// ---- 4. Places and events: rings spread out from home and places appear, nearest first ----

@Composable
private fun NearPage(origin: GeoPoint, home: Home?, active: Boolean) = TourPage(
    art = { m -> NearMap(origin, home, active, m) },
) {
    Words(Res.string.intro_near_eyebrow, Res.string.intro_near_title, Res.string.intro_near_body)
    Aside(stringResource(Res.string.intro_near_events))
}

@Composable
private fun NearMap(origin: GeoPoint, home: Home?, active: Boolean, modifier: Modifier) {
    val places = Bundled.places.current().orEmpty()
    val near = remember(places, origin) {
        places.mapNotNull { p -> if (p.lat != null && p.lon != null) GeoPoint(p.lat!!, p.lon!!) else null }
            .map { it to Geo.km(origin, it) }.filter { it.second <= 2.6 }.sortedBy { it.second }.take(16)
    }
    val bounds = remember(origin) { GeoBounds(origin.lon, origin.lat, origin.lon, origin.lat).padded(2.8) }
    val shown = reveal(active, 1800)
    val c = Cozy.colors
    val where = home?.label ?: stringResource(Res.string.home_now_downtown)
    GeoMap(bounds, stringResource(Res.string.intro_near_map, where), modifier, streets = true) { project ->
        val at = project(origin)
        // The rings grow out to 2 km over the first half; each place appears when the wave reaches it.
        val reach = (FastOutSlowInEasing.transform((shown * 2f).coerceAtMost(1f))) * 2.6f
        listOf(1.0, 2.0).forEach { km ->
            if (reach >= km * 0.2) {
                val r = project.pxPerKm * minOf(km.toFloat(), reach)
                drawCircle(c.ink.copy(alpha = 0.55f), r, at, style = Stroke(1.2f * density))
            }
        }
        near.forEachIndexed { i, (p, km) ->
            val since = shown - 0.5f * (km / 2.6).toFloat()
            val grow = (since * 6f).coerceIn(0f, 1f)
            if (grow > 0f) {
                val o = project(p)
                drawCircle(c.paper, 6.5f * density * grow, o)
                drawCircle(if (i < 3) c.leather else c.ink, 5f * density * grow, o)
            }
        }
        startMarker(at, c)
    }
}

// ---- 5. Done ----

@Composable
private fun DonePage(home: Home?, active: Boolean, onStreaming: () -> Unit) = TourPage(
    art = { m -> DoneMap(home, active, m) },
) {
    Words(Res.string.intro_done_eyebrow, Res.string.intro_done_title, if (isMember) Res.string.intro_done_body_member else Res.string.intro_done_body)
    if (LocalMembers.current != null) Aside(stringResource(Res.string.intro_done_alien))
    Aside(stringResource(Res.string.intro_done_again))
    Spacer(Modifier.height(10.dp))
    TextAction(stringResource(Res.string.intro_done_streaming), onClick = onStreaming)
}

@Composable
private fun DoneMap(home: Home?, active: Boolean, modifier: Modifier) {
    val point = home?.point ?: Geo.DOWNTOWN
    // The map closes in on home: from the whole metro to the streets around it.
    val zoom = reveal(active, 1400)
    val ease = FastOutSlowInEasing.transform(zoom)
    val c = Cozy.colors
    val km = 22.0 - 16.0 * ease
    val bounds = GeoBounds(point.lon, point.lat, point.lon, point.lat).padded(km)
    val where = home?.label ?: stringResource(Res.string.home_now_downtown)
    GeoMap(bounds, stringResource(Res.string.intro_done_map, where), modifier, streets = true) { project ->
        startMarker(project(point), c)
    }
}

/** Where the reader starts: a filled ink ring with a paper centre, like the home marker on route maps. */
private fun DrawScope.startMarker(at: Offset, c: tech.hookin.vancsplora.theme.Palette) {
    drawCircle(c.paper, 10f * density, at)
    drawCircle(c.ink, 8f * density, at)
    drawCircle(c.paper, 3f * density, at)
}
