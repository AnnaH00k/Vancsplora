package tech.hookin.vancsplora.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.decodeToImageBitmap
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.data.Live
import tech.hookin.vancsplora.data.Saved
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.*
import tech.hookin.vancsplora.ui.shelf.*

internal val TitleKind.label: StringResource get() = if (this == TitleKind.Movie) Res.string.stream_movie else Res.string.stream_series

private val Film.State.label: StringResource
    get() = when (this) {
        Film.State.ToWatch -> Res.string.store_to_watch
        Film.State.Watching -> Res.string.store_watching
        Film.State.Seen -> Res.string.store_seen
    }

private val Genre.label: StringResource
    get() = when (this) {
        Genre.Comedy -> Res.string.genre_comedy
        Genre.Romance -> Res.string.genre_romance
        Genre.Drama -> Res.string.genre_drama
        Genre.Action -> Res.string.genre_action
        Genre.Fantasy -> Res.string.genre_fantasy
        Genre.Crime -> Res.string.genre_crime
        Genre.Thriller -> Res.string.genre_thriller
        Genre.Horror -> Res.string.genre_horror
        Genre.Animation -> Res.string.genre_animation
        Genre.Documentary -> Res.string.genre_documentary
        Genre.Music -> Res.string.genre_music
        Genre.History -> Res.string.genre_history
        Genre.Other -> Res.string.genre_other
    }

/** The episode to go on with, or null when there is none to remember. */
@Composable
internal fun progressText(film: Film): String? = film.season?.let { season -> film.episode?.let { stringResource(Res.string.store_progress, season, it) } }

/** Takes a movie out of the store, and asks first when a rating or an episode would be lost. */
@Composable
internal fun rememberTakeOff(saved: Saved): (Film) -> Unit {
    var asked by remember { mutableStateOf<Film?>(null) }
    asked?.let { film ->
        PaperDialog(film.name, { asked = null }) {
            Text(stringResource(Res.string.store_drop_ask), Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.ink)
            PrimaryButton(stringResource(Res.string.store_drop), Modifier.fillMaxWidth()) { asked = null; saved.dropFilm(film.id) }
            TextAction(stringResource(Res.string.back), CozyIcons.Back) { asked = null }
        }
    }
    return { film -> if (film.rating == null && film.season == null) saved.dropFilm(film.id) else asked = film }
}

private val SPINE_HEIGHT = 216.dp
private val STAGE_HEIGHT = 300.dp
/** Turned a little, so that one sees it is a thing and not a picture. */
private const val REST = 16f
private const val WIDE_OPEN = 158f
private val SPINE_GAP = 2.dp
/** Wood left free at both ends of a board. */
private val BOARD_END = 12.dp

/** The pictures on the cases, the last few of them. Without the internet the drawn cover stays. */
private class Covers(private val live: Live) {
    private val kept = LinkedHashMap<String, ImageBitmap>()

    fun known(name: String?): ImageBitmap? = kept[name]

    suspend fun get(name: String?): ImageBitmap? {
        if (name == null) return null
        kept[name]?.let { return it }
        val bytes = live.poster(name) ?: return null
        val picture = try {
            withContext(Dispatchers.Default) { bytes.decodeToImageBitmap() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        if (kept.size >= 12) kept.remove(kept.keys.first())
        kept[name] = picture
        return picture
    }
}

/** Where every spine is on the page, so a case can fly out of its gap and back into it. */
private class Places {
    var room: LayoutCoordinates? = null
    val spines = HashMap<String, Rect>()

    fun of(at: LayoutCoordinates): Rect? = room?.takeIf { it.isAttached && at.isAttached }?.localBoundingBoxOf(at, clipBounds = false)
}

/**
 * The reader's own video store: one wooden bookcase with all the spines side by side, or, sorted by genre, a shelf for
 * each genre. A tap pulls a case out, and then it can be turned, opened, rated and put back.
 */
@Composable
fun VideoStoreScreen(live: Live, saved: Saved, onSearch: () -> Unit) {
    var state by rememberSaveable { mutableStateOf<Film.State?>(null) }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    var last by rememberSaveable { mutableStateOf<String?>(null) }
    var byGenre by rememberSaveable { mutableStateOf(false) }
    val shown = remember(saved.films, state) { saved.films.filter { state == null || it.state == state } }
    val shelves = remember(shown) { shelves(shown) }
    val places = remember { Places() }
    val covers = remember(live) { Covers(live) }
    val rows = remember { HashMap<Genre, LazyListState>() }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val still = LocalReduceMotion.current
    var rolling by remember { mutableStateOf(false) }
    val tilt = rememberTilt(on = !still && saved.films.isNotEmpty())
    val film = picked?.let { id -> saved.films.find { it.id == id } }

    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds().onGloballyPositioned { places.room = it }) {
        // All together they fill board after board, so none is out of sight to the side.
        val wood = minOf(maxWidth, 1000.dp) - 40.dp
        val spine = SPINE_HEIGHT * CaseShape.DEPTH
        val perBoard = ((wood - BOARD_END * 2 + SPINE_GAP) / (spine + SPINE_GAP)).toInt().coerceAtLeast(1)
        // What is left over goes to both ends, so a full board stands in the middle.
        val end = ((wood - (spine + SPINE_GAP) * perBoard + SPINE_GAP) / 2).coerceAtLeast(0.dp)
        val boards = remember(shown, perBoard) { inStoreOrder(shown).chunked(perBoard) }

        fun surpriseMe() {
            if (rolling) return
            val lucky = surprise(shown, last) ?: return
            last = lucky.id
            rolling = true
            scope.launch {
                try {
                    // First to the shelf, then along it. The shelf is only there to be moved once it is on the page.
                    val shelf = if (byGenre) shelves.indexOfFirst { (_, films) -> films.any { it.id == lucky.id } }
                    else boards.indexOfFirst { films -> films.any { it.id == lucky.id } }
                    if (still) list.scrollToItem(shelf + 1) else list.animateScrollToItem(shelf + 1)
                    withFrameNanos {}
                    if (byGenre) {
                        val (genre, films) = shelves[shelf]
                        val at = films.indexOfFirst { it.id == lucky.id }
                        rows[genre]?.let { row -> (at - 2).coerceAtLeast(0).let { if (still) row.scrollToItem(it) else row.animateScrollToItem(it) } }
                        withFrameNanos {}
                    }
                    picked = lucky.id
                } finally {
                    rolling = false
                }
            }
        }

        // While a case is in the hand, a screen reader must not wander along the shelves behind it.
        Box(if (film != null) Modifier.clearAndSetSemantics {} else Modifier) {
            Page(list) {
                block(key = "top") {
                    Spacer(Modifier.windowInsetsPadding(WindowInsets.statusBars))
                    Spacer(Modifier.height(if (LocalWide.current) 24.dp else 8.dp))
                    Eyebrow(stringResource(Res.string.store_eyebrow).uppercase())
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(Res.string.store_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.displaySmall)
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(if (saved.films.isEmpty()) Res.string.store_empty else Res.string.store_intro), style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.inkSoft)
                    Spacer(Modifier.height(14.dp))
                    if (saved.films.isEmpty()) PrimaryButton(stringResource(Res.string.store_find), onClick = onSearch)
                    else {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                            if (shown.isNotEmpty()) TextAction(stringResource(Res.string.store_surprise), CozyIcons.Dice, ::surpriseMe)
                            TextAction(stringResource(Res.string.store_find), onClick = onSearch)
                        }
                        Box(Modifier.selectableGroup()) {
                            ChipRow {
                                Chip(stringResource(Res.string.store_filter_all), state == null, single = true) { state = null }
                                Film.State.entries.forEach { Chip(stringResource(it.label), state == it, single = true) { state = it } }
                            }
                        }
                        if (shown.isEmpty()) Text(stringResource(Res.string.store_none), Modifier.padding(top = 18.dp), style = MaterialTheme.typography.bodyLarge)
                        else SecondaryButton(stringResource(if (byGenre) Res.string.store_mixed else Res.string.store_by_genre), Modifier.padding(top = 10.dp)) { byGenre = !byGenre }
                    }
                }
                if (byGenre) shelves.forEach { (genre, films) ->
                    block(top = 22, key = genre.name) {
                        val row = rememberLazyListState()
                        DisposableEffect(row) { rows[genre] = row; onDispose { if (rows[genre] === row) rows.remove(genre) } }
                        Shelf(genre, films, row, places, tilt, picked) { picked = it }
                    }
                } else boards.forEachIndexed { i, films ->
                    // No space between the boards: together they are one bookcase.
                    block(top = if (i == 0) 22 else 0, key = "board $i") {
                        if (i == 0) ShelfName(stringResource(Res.string.store_all_shelf), shown.size)
                        Board(films, end, first = i == 0, last = i == boards.lastIndex, places, tilt, picked) { picked = it }
                    }
                }
                if (saved.films.isNotEmpty()) block(top = 18, key = "credits") { Credits() }
            }
        }
        if (film != null) InHand(film, saved, live, covers, places, tilt) { picked = null }
        else if (picked != null) SideEffect { picked = null }
    }
}

private val WOOD = Color(0xFF4E2927)
private val DARK = Color(0xFF240403)
private val LIGHT = Color(0xFFF6EEDC)

@Composable
private fun ShelfName(name: String, count: Int) = Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.Bottom) {
    Text(name, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
    Text("$count", style = Cozy.data, color = Cozy.colors.inkSoft)
}

/** The shelf of one genre, to be pushed along. The wood keeps its colour at night, like the cases. */
@Composable
private fun Shelf(genre: Genre, films: List<Film>, row: LazyListState, places: Places, tilt: State<Offset>, out: String?, onPick: (String) -> Unit) {
    ShelfName(stringResource(genre.label), films.size)
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)) {
        LazyRow(
            Modifier.fillMaxWidth().backWall(), row,
            contentPadding = PaddingValues(horizontal = BOARD_END), horizontalArrangement = Arrangement.spacedBy(SPINE_GAP),
        ) {
            items(films, key = { it.id }) { film -> Spine(film, places, tilt, film.id == out) { onPick(film.id) } }
        }
        Plank()
    }
}

/** One board of the bookcase that holds everything. */
@Composable
private fun Board(films: List<Film>, end: Dp, first: Boolean, last: Boolean, places: Places, tilt: State<Offset>, out: String?, onPick: (String) -> Unit) {
    val square = CornerSize(0.dp)
    var shape = MaterialTheme.shapes.small
    if (!first) shape = shape.copy(topStart = square, topEnd = square)
    if (!last) shape = shape.copy(bottomStart = square, bottomEnd = square)
    Column(Modifier.fillMaxWidth().clip(shape)) {
        Row(Modifier.fillMaxWidth().backWall().padding(horizontal = end), horizontalArrangement = Arrangement.spacedBy(SPINE_GAP)) {
            films.forEach { film -> key(film.id) { Spine(film, places, tilt, film.id == out) { onPick(film.id) } } }
        }
        Plank()
    }
}

/** The dark wood behind the cases, with room above them. */
private fun Modifier.backWall() = drawBehind {
    drawRect(WOOD)
    drawRect(DARK, alpha = 0.5f)
    // Dark at the top, where the next board keeps the light away.
    drawRect(Brush.verticalGradient(0f to DARK.copy(alpha = 0.6f), 0.35f to Color.Transparent))
}.padding(top = 16.dp)

/** What the cases stand on. */
@Composable
private fun Plank() = Canvas(Modifier.fillMaxWidth().height(16.dp)) {
    drawRect(WOOD)
    drawRect(LIGHT, size = Size(size.width, 1.5.dp.toPx()), alpha = 0.3f)
    for (i in 1..3) drawLine(DARK, Offset(size.width * (i * 0.13f % 0.4f), size.height * i / 4), Offset(size.width * (0.55f + i * 0.14f), size.height * i / 4), 1.dp.toPx(), alpha = 0.35f)
    drawRect(Brush.verticalGradient(0f to Color.Transparent, 1f to DARK.copy(alpha = 0.45f)))
}

@Composable
private fun Spine(film: Film, places: Places, tilt: State<Offset>, out: Boolean, onPick: () -> Unit) {
    val art = rememberCaseArt(film, "")
    val spoken = listOfNotNull(film.name, stringResource(film.kind.label), film.year?.toString(), stringResource(film.state.label), progressText(film), film.rating?.let { stringResource(Res.string.store_stars, it) }).joinToString(", ")
    DisposableEffect(film.id) { onDispose { places.spines.remove(film.id) } }
    Canvas(
        Modifier.height(SPINE_HEIGHT).width(SPINE_HEIGHT * CaseShape.DEPTH)
            .onGloballyPositioned { at -> places.of(at)?.let { places.spines[film.id] = it } }
            .clickable(role = Role.Button, onClick = onPick).semantics { contentDescription = spoken }
            // The cases stand in front of the wood, so they move a little against it.
            .graphicsLayer { translationX = tilt.value.x * 4.dp.toPx(); alpha = if (out) 0f else 1f },
    ) {
        scale(size.height / CASE_H, Offset.Zero) { drawSpine(art) }
    }
}

/** A case in the hand, large, and under it all there is to do with it. [onGone] is called when it stands in its gap again. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun InHand(film: Film, saved: Saved, live: Live, covers: Covers, places: Places, tilt: State<Offset>, onGone: () -> Unit) {
    val c = Cozy.colors
    val still = LocalReduceMotion.current
    val scope = rememberCoroutineScope()
    val touch = LocalHapticFeedback.current
    /** 0 on the shelf, 1 in the hand. */
    val out = remember(film.id) { Animatable(0f) }
    val turn = remember(film.id) { Animatable(0f) }
    val lid = remember(film.id) { Animatable(0f) }
    var isOpen by remember(film.id) { mutableStateOf(false) }
    var leaving by remember(film.id) { mutableStateOf(false) }
    var stage by remember { mutableStateOf<Rect?>(null) }
    var gap by remember(film.id) { mutableStateOf(places.spines[film.id]) }
    val poster by produceState(covers.known(film.poster), film.poster) { value = covers.get(film.poster) }
    val printed by animateFloatAsState(if (poster == null) 0f else 1f, tween(if (still) 0 else 450))
    /** What the server says about it. The first is whether it has answered. */
    val story by produceState<Pair<Boolean, TitleStory?>>(false to null, film.id) {
        val found = live.story(film.id)
        value = true to found
        // Kept with the movie, so that it can be read without the internet, too.
        found?.about?.take(Film.LONGEST_ABOUT)?.let { words -> saved.films.find { it.id == film.id && it.about != words }?.let { saved.keepFilm(it.copy(about = words)) } }
    }
    val videos = story.second?.trailers.orEmpty().filter(Api.TRAILER_KEY::matches)
    val about = film.about ?: story.second?.about
    val art = rememberCaseArt(film, backText(film), about ?: if (story.first) stringResource(if (story.second == null) Res.string.store_about_offline else Res.string.store_no_about) else null)
    /** 0 while the trailer is still in the disc, 1 when its screen stands above the case. */
    val screen = remember(film.id) { Animatable(0f) }
    var playing by remember(film.id) { mutableStateOf(false) }
    val screenIsUp by remember(film.id) { derivedStateOf { screen.value == 1f } }
    val screenIsOut by remember(film.id) { derivedStateOf { screen.value > 0f } }
    var slot by remember { mutableStateOf<Rect?>(null) }
    val spin = remember(film.id) { mutableFloatStateOf(0f) }
    /** Only looked at when someone taps, so it need not be a state. */
    val seen = remember(film.id) { object { var disc: Disc? = null; var tap: Offset? = null } }
    val scroll = rememberScrollState()

    suspend fun Animatable<Float, *>.go(to: Float, millis: Int) { if (still) snapTo(to) else animateTo(to, tween(millis, easing = FastOutSlowInEasing)) }

    LaunchedEffect(film.id) {
        if (!still) touch.performHapticFeedback(HapticFeedbackType.LongPress)
        out.go(1f, 900)
    }
    // The disc turns slowly while it waits, and fast while the trailer comes out of it. Then it rests, to save the battery.
    LaunchedEffect(film.id, isOpen, screenIsUp, still) {
        if (!isOpen || screenIsUp || still) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) withFrameNanos { now ->
            spin.floatValue = (spin.floatValue + ((now - last) / 1e9f).coerceAtMost(0.05f) * (36f + 1000f * screen.value)).mod(360f)
            last = now
        }
    }
    suspend fun stop() {
        playing = false
        screen.go(0f, 450)
    }
    fun play() {
        if (playing || leaving || videos.isEmpty()) return
        playing = true
        scope.launch {
            if (!still) touch.performHapticFeedback(HapticFeedbackType.LongPress)
            // The player may only start where it can be seen.
            launch { if (still) scroll.scrollTo(0) else scroll.animateScrollTo(0) }
            if (!isOpen) {
                turn.go(nearestFront(turn.value), 400)
                isOpen = true
                lid.go(WIDE_OPEN, 600)
            }
            if (playing) screen.go(1f, 1300)
        }
    }
    fun putBack() {
        if (leaving) return
        leaving = true
        scope.launch {
            stop()
            isOpen = false
            lid.go(0f, 260)
            // The shelf may have moved, or the case has changed its place by what was said about it.
            gap = places.spines[film.id]
            turn.snapTo(turn.value.mod(360f).let { if (it > 180) it - 360 else it })
            out.go(0f, 650)
            onGone()
        }
    }
    fun flip() = scope.launch {
        stop()
        if (isOpen) { isOpen = false; lid.go(0f, 260) }
        turn.go(((turn.value / 180).roundToInt() + 1) * 180f, 600)
    }
    fun tapped() = scope.launch {
        // The lid is at the front, so that comes round first.
        val half = (turn.value / 180).roundToInt()
        if (half % 2 != 0) { turn.go((half + 1) * 180f, 500); return@launch }
        // A screen reader or a keyboard taps nowhere in particular. For them there is a button under the case.
        val onDisc = isOpen && videos.isNotEmpty() && seen.tap?.let { tap -> stage?.let { seen.disc?.contains(it.topLeft + tap) } } == true
        seen.tap = null
        if (onDisc) { if (playing) stop() else play(); return@launch }
        stop()
        isOpen = !isOpen
        if (isOpen && !still) touch.performHapticFeedback(HapticFeedbackType.LongPress)
        lid.go(if (isOpen) WIDE_OPEN else 0f, 600)
    }
    BackHandler { if (playing) scope.launch { stop() } else putBack() }

    val drag = rememberDraggableState { dx ->
        scope.launch { (turn.value + dx * 0.35f).let { to -> turn.snapTo(if (isOpen) to.coerceIn(nearest(turn.value) - 30, nearest(turn.value) + 30) else to) } }
    }
    val caseName = stringResource(Res.string.store_case, film.name)
    val stageBox: @Composable (Modifier) -> Unit = { m ->
        Box(
            m.height(STAGE_HEIGHT + 56.dp).onGloballyPositioned { at -> places.of(at)?.let { stage = it } }
                .draggable(drag, Orientation.Horizontal, onDragStopped = { speed ->
                    val to = if (isOpen) nearest(turn.value) else nearest(turn.value + (speed * 0.06f).coerceIn(-200f, 200f))
                    if (still) turn.snapTo(to) else turn.animateTo(to, spring(Spring.DampingRatioLowBouncy, Spring.StiffnessLow), speed * 0.35f)
                })
                .pointerInput(film.id) { awaitEachGesture { seen.tap = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).position } }
                .clickable(remember { MutableInteractionSource() }, null, onClickLabel = stringResource(if (isOpen) Res.string.store_case_shut else Res.string.store_case_open), role = Role.Button) { tapped() }
                .semantics { contentDescription = caseName },
        )
    }

    val under: @Composable () -> Unit = {
        val trailer = when {
            playing || !story.first || videos.isNotEmpty() -> null
            story.second == null -> stringResource(Res.string.store_trailer_offline)
            else -> stringResource(Res.string.store_trailer_none)
        }
        val hint = when {
            playing -> Res.string.store_hint_playing
            isOpen && videos.isNotEmpty() -> Res.string.store_hint_disc
            else -> Res.string.store_hint
        }
        UnderTheCase(stringResource(hint), trailer, onPlay = if (videos.isEmpty() || playing) null else ::play) { flip() }
    }
    val window = LocalWindowInfo.current.containerSize.height
    val wideOpen = if (LocalWide.current) 0f else with(LocalDensity.current) { 32.dp.toPx() }

    Box(Modifier.fillMaxSize()) {
        // The page fades in behind the case, and takes every touch from the shelves.
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = (out.value * 1.6f - 0.3f).coerceIn(0f, 1f) }.background(c.paper).pointerInput(Unit) {}) {
            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.widthIn(max = 1000.dp).fillMaxWidth()) {
                    Spacer(Modifier.windowInsetsPadding(WindowInsets.statusBars))
                    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        TextAction(stringResource(Res.string.store_back), CozyIcons.Back, ::putBack)
                        if (playing) TextAction(stringResource(Res.string.store_trailer_close), CozyIcons.Clear) { scope.launch { stop() } }
                    }
                    // Always here, or the trailer would start anew when the phone is turned.
                    if (playing || screenIsOut) Box(Modifier.screenAbove(window, if (LocalWide.current) 20.dp else 0.dp) { screen.value }.onGloballyPositioned { at -> places.of(at)?.let { slot = it } }) {
                        if (playing && screenIsUp) Trailer(videos, stringResource(Res.string.store_trailer_sorry), stringResource(Res.string.store_trailer_link), Modifier.fillMaxSize().background(DARK))
                    }
                    if (LocalWide.current) Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                        Column(Modifier.weight(1f)) { stageBox(Modifier.fillMaxWidth()); under() }
                        Column(Modifier.weight(1f)) { Controls(film, about, saved, live) }
                    } else {
                        stageBox(Modifier.fillMaxWidth())
                        under()
                        Controls(film, about, saved, live)
                    }
                    Spacer(Modifier.height(40.dp))
                }
            }
        }
        // Over everything, because on its way it leaves the shelf and is not yet on the page.
        Canvas(Modifier.fillMaxSize().clearAndSetSemantics {}) {
            val to = stage ?: return@Canvas
            val from = gap ?: to
            // It is drawn out of the row first, and only then turns and flies.
            val pull = (out.value / 0.3f).coerceIn(0f, 1f)
            val fly = ((out.value - 0.2f) / 0.8f).coerceIn(0f, 1f)
            val opened = lid.value / WIDE_OPEN
            // An open case is twice as wide.
            val full = minOf(STAGE_HEIGHT.toPx(), to.width * 0.86f / CaseShape.WIDTH)
            val room = minOf(full, (to.width + wideOpen) / (2.1f * CaseShape.WIDTH))
            val inHand = full + (room - full) * opened
            // On the shelf the spine is half a case nearer to the reader than the middle, and looks that much larger.
            val onShelf = if (gap == null) full * 0.8f else SPINE_HEIGHT.toPx() * (1 - CaseShape.WIDTH / 2 / CaseShape.EYE)
            val height = (onShelf + (inHand - onShelf) * fly) * (1 + 0.1f * pull * (1 - fly))
            val lean = tilt.value * fly
            val centre = from.center + (to.center - from.center) * fly + Offset(height * CaseShape.WIDTH / 2 * opened, -10.dp.toPx() * pull * (1 - fly))
            val start = if (gap == null) REST else 90f
            val yaw = start + (REST * (1 - opened) + turn.value + lean.x * 16 - start) * fly
            val shape = CaseShape(height * CaseShape.WIDTH, height, height * CaseShape.DEPTH, yaw, lean.y * 12 - 4 * fly, lid.value)
            // With its gap out of sight there is nowhere to fly to, so it only fades.
            if (gap == null && fly < 0.5f) return@Canvas
            drawCaseShadow(centre, height, fly, opened)
            drawCase(shape, art, centre, poster, printed, shine = (lean.x + (yaw - REST) / 90).coerceIn(-1.4f, 1.4f), spin = spin.floatValue, sign = if (playing) DiscSign.Stop else if (videos.isEmpty()) DiscSign.None else DiscSign.Play)
            val disc = shape.disc(centre).also { seen.disc = it }
            slot?.let { drawGrowing(disc, it, screen.value) }
        }
    }
}

private fun nearest(turned: Float) = (turned / 180).roundToInt() * 180f
private fun nearestFront(turned: Float) = (turned / 360).roundToInt() * 360f

/**
 * Room for the trailer, which opens as far as [out] says. It is as wide as the page and on a phone goes to the edges, but
 * never higher than leaves the case in sight in a window [window] pixels high, with [gap] under it. YouTube's player needs 200 each way.
 */
private fun Modifier.screenAbove(window: Int, gap: Dp, out: () -> Float) = layout { content, room ->
    val widest = room.maxWidth + (if (room.maxWidth < 760.dp.roundToPx()) 40.dp.roundToPx() else 0)
    val height = (widest * 9 / 16).coerceAtMost(window * 9 / 20).coerceAtLeast(200.dp.roundToPx())
    val width = (height * 16 / 9).coerceAtMost(widest)
    val placed = content.measure(Constraints.fixed(width, height))
    layout(room.maxWidth, ((height + gap.roundToPx()) * out()).roundToInt()) { placed.place((room.maxWidth - width) / 2, 0) }
}

@Composable
private fun backText(film: Film): String = listOfNotNull(
    listOfNotNull(stringResource(film.kind.label), film.year?.toString()).joinToString(" · "), stringResource(film.shelf.label), stringResource(film.state.label), progressText(film),
).joinToString("\n")

@Composable
private fun UnderTheCase(hint: String, trailer: String?, onPlay: (() -> Unit)?, onFlip: () -> Unit) = Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
    Quiet(hint)
    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        onPlay?.let { TextAction(stringResource(Res.string.store_trailer), CozyIcons.Play, it) }
        TextAction(stringResource(Res.string.store_turn), CozyIcons.Turn, onFlip)
    }
    trailer?.let { Quiet(it, Modifier.padding(bottom = 14.dp)) }
}

@Composable
private fun Controls(film: Film, about: String?, saved: Saved, live: Live) {
    val c = Cozy.colors
    val drop = rememberTakeOff(saved)
    Text(film.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
    Text(listOfNotNull(stringResource(film.kind.label), film.year?.toString(), stringResource(film.shelf.label)).joinToString(" · "), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = c.inkSoft)

    about?.let {
        Heading(stringResource(Res.string.store_about))
        Text(it, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyLarge)
    }

    Heading(stringResource(Res.string.store_rating))
    Row(Modifier.selectableGroup()) {
        for (stars in 1..Film.MOST_STARS) {
            val spoken = stringResource(Res.string.store_stars, stars)
            Box(
                Modifier.size(48.dp).selectable(film.rating == stars, role = Role.RadioButton) { saved.keepFilm(film.rated(stars)) }.semantics { contentDescription = spoken },
                contentAlignment = Alignment.CenterStart,
            ) { Icon(if (stars <= (film.rating ?: 0)) CozyIcons.StarFull else CozyIcons.Star, null, Modifier.size(32.dp), tint = c.leather) }
        }
    }

    Heading(stringResource(Res.string.store_state))
    Box(Modifier.selectableGroup()) {
        ChipRow { Film.State.entries.forEach { Chip(stringResource(it.label), film.state == it, single = true) { saved.keepFilm(film.copy(state = it)) } } }
    }

    if (film.kind == TitleKind.Series) {
        val season = film.season
        val episode = film.episode
        if (season == null || episode == null) {
            if (film.state != Film.State.Seen) TextAction(stringResource(Res.string.store_start_series)) { saved.keepFilm(film.at(1, 1)) }
        } else {
            Heading(stringResource(Res.string.store_next_is))
            ChipRow {
                Stepper(stringResource(Res.string.store_season), season) { saved.keepFilm(film.at(it, episode)) }
                Stepper(stringResource(Res.string.store_episode), episode) { saved.keepFilm(film.at(season, it)) }
            }
            Spacer(Modifier.height(8.dp))
            PrimaryButton(stringResource(Res.string.store_next_episode)) { saved.keepFilm(film.nextEpisode()) }
            TextAction(stringResource(Res.string.store_next_season)) { saved.keepFilm(film.nextSeason()) }
        }
    }

    Heading(stringResource(Res.string.store_where))
    // Asked anew each time: what is on a service changes every week.
    val offers by produceState<Pair<Boolean, Offers?>>(false to null, film.id) { value = true to live.titles(film.name, 1)?.items?.find { it.id == film.id }?.offers }
    Box(Modifier.padding(top = 6.dp)) { if (offers.first) Where(offers.second) else Quiet(stringResource(Res.string.store_asking)) }
    LinkAction(stringResource(Res.string.store_details), film.link)
    TextAction(stringResource(Res.string.store_drop), CozyIcons.Clear) { drop(film) }
    Credits()
}

/** A number with a step down and a step up. */
@Composable
private fun Stepper(name: String, value: Int, onChange: (Int) -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
    val c = Cozy.colors
    val less = stringResource(Res.string.store_less, name)
    val more = stringResource(Res.string.store_more, name)
    Text(name, style = MaterialTheme.typography.bodyMedium)
    Box(Modifier.size(48.dp).clickable(enabled = value > 1, role = Role.Button) { onChange(value - 1) }.semantics { contentDescription = less }, contentAlignment = Alignment.Center) {
        Icon(CozyIcons.Minus, null, Modifier.size(20.dp), tint = if (value > 1) c.leather else c.line)
    }
    Text("$value", style = Cozy.data, color = c.ink)
    Box(Modifier.size(48.dp).clickable(role = Role.Button) { onChange(value + 1) }.semantics { contentDescription = more }, contentAlignment = Alignment.Center) {
        Icon(CozyIcons.Plus, null, Modifier.size(20.dp), tint = c.leather)
    }
}
