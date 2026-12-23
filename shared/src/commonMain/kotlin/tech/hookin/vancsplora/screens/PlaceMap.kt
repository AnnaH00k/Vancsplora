package tech.hookin.vancsplora.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOutBack
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.model.GeoPoint
import tech.hookin.vancsplora.model.PlaceKind
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.LocalReduceMotion
import tech.hookin.vancsplora.ui.map.*
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.min

/** What the map looks at: a point and how many km fit from it to the nearest edge. Kept inside Metro Vancouver. */
data class MapView(val centre: GeoPoint, val radiusKm: Double) {
    val bounds: GeoBounds get() = GeoBounds(centre.lon, centre.lat, centre.lon, centre.lat).padded(radiusKm)

    fun clamped(): MapView {
        val m = GeoBounds.METRO
        return MapView(GeoPoint(centre.lat.coerceIn(m.south, m.north), centre.lon.coerceIn(m.west, m.east)), radiusKm.coerceIn(MIN_KM, MAX_KM))
    }

    /** Zoomed by [factor] (above 1 is closer) with [focus] staying under the finger. */
    fun zoomedAround(focus: GeoPoint, factor: Double): MapView {
        val radius = (radiusKm / factor).coerceIn(MIN_KM, MAX_KM)
        val k = radius / radiusKm
        return MapView(GeoPoint(focus.lat + (centre.lat - focus.lat) * k, focus.lon + (centre.lon - focus.lon) * k), radius).clamped()
    }

    fun contains(p: GeoPoint, marginKm: Double = 0.0) = bounds.padded(-marginKm).let { p.lat in it.south..it.north && p.lon in it.west..it.east }

    companion object {
        const val MIN_KM = 0.4
        const val MAX_KM = 24.0
        /** Enough to see both distance rings. */
        const val START_KM = 2.4

        fun around(origin: GeoPoint) = MapView(origin, START_KM).clamped()
    }
}

/** One place on the map. Its shape alone says what kind it is, because the map has only one ink. */
class Pin(val id: String, val kind: PlaceKind, val point: GeoPoint)

private enum class Shape { Square, Diamond, Circle, Ring, Triangle, House }

private val PlaceKind.shape
    get() = when (this) {
        PlaceKind.Pool -> Shape.Square
        PlaceKind.Rink -> Shape.Diamond
        PlaceKind.Shop -> Shape.Circle
        PlaceKind.Food -> Shape.Ring
        PlaceKind.Library -> Shape.Triangle
        PlaceKind.Community -> Shape.House
    }

/** The small key shown in the kind tabs, drawn like the pin. */
@Composable
internal fun KindGlyph(kind: PlaceKind, modifier: Modifier = Modifier) {
    val colour = Cozy.colors.ink
    Canvas(modifier.size(11.dp).graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) { drawPin(kind.shape, center, size.minDimension / 2, colour, null, 0f) }
}

/**
 * The street map of the reader's part of town: their start point with 1 and 2 km rings, and a pin for every place
 * listed. Drag to move, pinch or scroll to zoom, tap a pin to pick it. New pins drop in nearest first.
 */
@Composable
fun PlaceMap(
    origin: GeoPoint,
    pins: List<Pin>,
    selected: String?,
    description: String,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
    view: MapView,
    onView: (MapView) -> Unit,
) {
    val c = Cozy.colors
    val reduce = LocalReduceMotion.current
    val streets = Streets.layer.current()
    val currentView by rememberUpdatedState(view)
    val currentPins by rememberUpdatedState(pins)

    // Pins that have landed once do not fall again when a filter brings them back.
    val ids = remember(pins) { pins.map { it.id }.toSet() }
    val landed = remember { mutableSetOf<String>() }
    val fresh = remember(ids) { pins.filter { it.id !in landed }.mapIndexed { i, pin -> pin.id to i }.toMap() }
    val drop = remember(ids) { Animatable(if (reduce || fresh.isEmpty()) 1f else 0f) }
    LaunchedEffect(ids) {
        landed += ids
        if (!reduce) drop.animateTo(1f, tween(DROP_TOTAL, easing = LinearEasing))
    }
    val rings = remember(origin) { Animatable(if (reduce) 1f else 0f) }
    LaunchedEffect(origin) { if (!reduce) rings.animateTo(1f, tween(800, delayMillis = 200)) }

    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium, color = c.inkSoft)
    // Only the colour is used: the halo is the same text drawn around itself (see drawRoadLabels).
    val haloStyle = labelStyle.copy(color = c.land)
    val figureStyle = Cozy.data.copy(fontSize = 10.sp, color = c.ink)
    val ringNames = listOf(stringResource(Res.string.places_km, "1"), stringResource(Res.string.places_km, "2"))
    val labels = remember(measurer, labelStyle) { HashMap<String, Pair<TextLayoutResult, TextLayoutResult>>() }

    Box(modifier) {
        GeoMap(
            view.bounds,
            description,
            Modifier.matchParentSize()
                .pointerInput(Unit) {
                    detectTapGestures { at ->
                        val project = Projection(currentView.bounds, size.toSize())
                        val near = currentPins.minByOrNull { (project(it.point) - at).getDistance() }
                        if (near != null && (project(near.point) - at).getDistance() < 28.dp.toPx()) onPick(near.id)
                    }
                }
                .pointerInput(Unit) {
                    detectTransformGestures { centroid, pan, zoom, _ ->
                        onView(currentView.moved(pan, centroid, zoom.toDouble(), size))
                    }
                }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.type != PointerEventType.Scroll) continue
                            val change = event.changes.firstOrNull() ?: continue
                            // Wheels report lines on some platforms and pixels on others; one notch is one step either way.
                            val step = change.scrollDelta.y.coerceIn(-3f, 3f)
                            onView(currentView.moved(Offset.Zero, change.position, exp(-step * 0.18), size))
                            change.consume()
                        }
                    }
                },
            streets = true,
            roams = true,
        ) { project ->
            val km = project.pxPerKm
            streets?.let { layer ->
                val plane = PlaneTransform(project)
                // How close the map is, the same measure the road widths follow.
                val f = (km / 60.dp.toPx()).coerceIn(0.3f, 1.5f)
                if (f > 0.8f) {
                    // Not under the start marker or the zoom buttons.
                    val home = project(origin)
                    val keepClear = listOf(
                        Rect(home, 16.dp.toPx()),
                        Rect(0f, size.height - 160.dp.toPx(), 64.dp.toPx(), size.height),
                    )
                    drawRoadLabels(layer, plane, labels, keepClear) { name -> measurer.measure(name, haloStyle) to measurer.measure(name, labelStyle) }
                }
            }

            val home = project(origin)
            val dash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx()))
            listOf(1, 2).forEach { ring ->
                val r = km * ring
                drawCircle(c.ink.copy(alpha = 0.8f * rings.value), r, home, style = Stroke(1.2.dp.toPx(), pathEffect = dash))
                if (r > 30.dp.toPx()) {
                    val text = measurer.measure(ringNames[ring - 1], figureStyle.copy(color = figureStyle.color.copy(alpha = rings.value)))
                    drawText(text, topLeft = Offset(home.x + 6.dp.toPx(), home.y - r - text.size.height - 2.dp.toPx()))
                }
            }

            val radius = 7.dp.toPx()
            val outline = c.paper
            val visible = project.size.let { Rect(-40f, -40f, it.width + 40f, it.height + 40f) }
            pins.asReversed().forEach { pin ->
                if (pin.id == selected) return@forEach
                val at = project(pin.point)
                if (!visible.contains(at)) return@forEach
                val p = progress(fresh[pin.id], drop.value)
                if (p <= 0f) return@forEach
                drawPin(pin.kind.shape, at.copy(y = at.y - (1 - p) * 16.dp.toPx()), radius, c.ink, outline, 2.dp.toPx(), alpha = min(1f, p * 1.6f))
            }
            pins.firstOrNull { it.id == selected }?.let { pin ->
                val at = project(pin.point)
                // The picked one is larger, ringed in ink, on top of the rest.
                drawCircle(c.paper, radius * 2.2f, at)
                drawCircle(c.ink, radius * 2.2f, at, style = Stroke(2.dp.toPx()))
                drawPin(pin.kind.shape, at, radius * 1.3f, c.ink, outline, 2.dp.toPx())
            }

            drawCircle(c.ink, 10.dp.toPx(), home)
            drawCircle(c.paper, 4.dp.toPx(), home)
        }
        ZoomButtons(
            Modifier.align(Alignment.BottomStart).padding(8.dp),
            onIn = { onView(view.zoomedAround(view.centre, 1.6)) },
            onOut = { onView(view.zoomedAround(view.centre, 1 / 1.6)) },
            onHome = { onView(MapView.around(origin)) },
        )
    }
}

private fun IntSize.toSize() = Size(width.toFloat(), height.toFloat())

/** A drag by [pan] pixels and a pinch by [zoom] around [focus], on a map of [size]. */
private fun MapView.moved(pan: Offset, focus: Offset, zoom: Double, size: IntSize): MapView {
    val project = Projection(bounds, size.toSize())
    val zoomed = if (zoom == 1.0) this else zoomedAround(project.point(focus), zoom)
    val a = project.point(Offset.Zero)
    val b = project.point(pan)
    val k = zoomed.radiusKm / radiusKm
    return MapView(GeoPoint(zoomed.centre.lat - (b.lat - a.lat) * k, zoomed.centre.lon - (b.lon - a.lon) * k), zoomed.radiusKm).clamped()
}

private const val DROP_ONE = 450
private const val DROP_STAGGER = 35
private const val DROP_TOTAL = 1000

/** How far one pin has dropped, 0 to 1 (with a little overshoot). Pins that were already there are down. */
private fun progress(order: Int?, t: Float): Float {
    order ?: return 1f
    val start = min(order * DROP_STAGGER, DROP_TOTAL - DROP_ONE)
    val p = ((t * DROP_TOTAL - start) / DROP_ONE).coerceIn(0f, 1f)
    return EaseOutBack.transform(p)
}

private fun DrawScope.drawPin(shape: Shape, at: Offset, r: Float, fill: Color, outline: Color?, outlineWidth: Float, alpha: Float = 1f) {
    fun corners(vararg points: Pair<Float, Float>) = Path().apply {
        points.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(at.x + x * r, at.y + y * r) else lineTo(at.x + x * r, at.y + y * r) }
        close()
    }
    val path = when (shape) {
        Shape.Square -> corners(-0.9f to -0.9f, 0.9f to -0.9f, 0.9f to 0.9f, -0.9f to 0.9f)
        Shape.Diamond -> corners(0f to -1.25f, 1.25f to 0f, 0f to 1.25f, -1.25f to 0f)
        Shape.Triangle -> corners(0f to -1.15f, 1.15f to 0.85f, -1.15f to 0.85f)
        Shape.House -> corners(0f to -1.2f, 1f to -0.25f, 1f to 0.95f, -1f to 0.95f, -1f to -0.25f)
        Shape.Circle, Shape.Ring -> Path().apply { addOval(Rect(at, r)) }
    }
    if (outline != null) drawPath(path, outline, alpha = alpha, style = Stroke(outlineWidth * 2))
    drawPath(path, fill, alpha = alpha)
    if (shape == Shape.Ring) drawCircle(outline ?: Color.Transparent, r * 0.5f, at, alpha = alpha, blendMode = if (outline == null) BlendMode.Clear else BlendMode.SrcOver)
}

/**
 * Names of motorways and main roads, each once, laid along the road where it crosses the view. Labels that would
 * overlap are left out.
 */
private fun DrawScope.drawRoadLabels(
    layer: StreetLayer,
    plane: PlaneTransform,
    cache: HashMap<String, Pair<TextLayoutResult, TextLayoutResult>>,
    keepClear: List<Rect>,
    measure: (String) -> Pair<TextLayoutResult, TextLayoutResult>,
) {
    val taken = keepClear.toMutableList()
    val room = Rect(4.dp.toPx(), 70.dp.toPx(), size.width - 4.dp.toPx(), size.height - 24.dp.toPx())
    val done = HashSet<String>()
    val inner = Rect(24.dp.toPx(), 70.dp.toPx(), size.width - 24.dp.toPx(), size.height - 30.dp.toPx())
    for (rank in 1..2) for (line in layer.named) {
        if (line.rank != rank || line.name in done || done.size >= 9) continue
        // The middle of the stretch inside the view.
        var first = -1; var last = -1
        for (i in 0 until line.xy.size / 2) {
            if (inner.contains(plane.toScreen(line.xy[i * 2], line.xy[i * 2 + 1]))) { if (first < 0) first = i; last = i }
        }
        if (first < 0 || last == first) continue
        val mid = (first + last) / 2
        val a = plane.toScreen(line.xy[mid * 2], line.xy[mid * 2 + 1])
        val b = plane.toScreen(line.xy[(mid + 1) * 2], line.xy[(mid + 1) * 2 + 1])
        val (halo, text) = cache.getOrPut(line.name) { measure(line.name) }
        val centre = Offset((a.x + b.x) / 2, (a.y + b.y) / 2)
        val box = Rect(centre.x - text.size.width / 2f - 4, centre.y - text.size.height / 2f - 4, centre.x + text.size.width / 2f + 4, centre.y + text.size.height / 2f + 4)
        if (!room.contains(box.topLeft) || !room.contains(box.bottomRight) || taken.any { it.overlaps(box) }) continue
        var angle = atan2(b.y - a.y, b.x - a.x) * 180 / kotlin.math.PI.toFloat()
        if (angle > 90) angle -= 180
        if (angle < -90) angle += 180
        // Steep roads get a level label; reading sideways is harder than a slight mismatch.
        if (abs(angle) > 60) angle = 0f
        taken += box
        done += line.name
        val topLeft = Offset(centre.x - text.size.width / 2f, centre.y - text.size.height / 2f)
        rotate(angle, centre) {
            // A halo from the same text drawn around it in the land colour. A stroked text style draws dark on
            // Android, so it is not used.
            val glow = halo.layoutInput.style.color
            val d = 1.5f * density
            for (dx in -1..1) for (dy in -1..1) if (dx != 0 || dy != 0) drawText(text, color = glow, topLeft = topLeft + Offset(dx * d, dy * d))
            drawText(text, topLeft = topLeft)
        }
    }
}

/** Zoom without pinching: for mice, keyboards and screen readers. */
@Composable
private fun ZoomButtons(modifier: Modifier, onIn: () -> Unit, onOut: () -> Unit, onHome: () -> Unit) {
    val c = Cozy.colors
    Column(modifier, verticalArrangement = Arrangement.spacedBy(0.dp)) {
        MapButton(stringResource(Res.string.places_zoom_in), onIn) { o, r -> drawLine(c.ink, o.copy(x = o.x - r), o.copy(x = o.x + r), 2.dp.toPx(), StrokeCap.Round); drawLine(c.ink, o.copy(y = o.y - r), o.copy(y = o.y + r), 2.dp.toPx(), StrokeCap.Round) }
        MapButton(stringResource(Res.string.places_zoom_out), onOut) { o, r -> drawLine(c.ink, o.copy(x = o.x - r), o.copy(x = o.x + r), 2.dp.toPx(), StrokeCap.Round) }
        MapButton(stringResource(Res.string.places_recentre), onHome) { o, r ->
            drawCircle(c.ink, r * 0.95f, o)
            drawCircle(c.paper, r * 0.38f, o)
        }
    }
}

@Composable
private fun MapButton(label: String, onClick: () -> Unit, glyph: DrawScope.(Offset, Float) -> Unit) {
    val c = Cozy.colors
    Box(
        Modifier.size(48.dp).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            Modifier.size(36.dp).clip(MaterialTheme.shapes.small).background(c.paper.copy(alpha = 0.94f))
                .border(1.dp, c.line, MaterialTheme.shapes.small),
        ) { glyph(center, 6.dp.toPx()) }
    }
}
