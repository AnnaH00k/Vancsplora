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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.toPath
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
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
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.log2
import kotlin.math.min
import kotlin.math.pow
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.model.GeoPoint
import tech.hookin.vancsplora.model.PlaceKind
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.theme.Palette
import tech.hookin.vancsplora.ui.LocalReduceMotion
import tech.hookin.vancsplora.ui.map.*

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

/** One place on the map. The little drawing says what kind it is, because the map has only two inks. */
class Pin(val id: String, val name: String, val kind: MapKind, val point: GeoPoint)

/** Drawn with a pen on a field of 24 by 24. */
private val MapKind.drawing
    get() = when (this) {
        MapKind.Groceries -> "M3.5 5.5 H6.5 L8.5 15 H17.5 L19.5 8.5 H7.2 M9.7 19 h0.01 M16.3 19 h0.01"
        MapKind.Restaurants -> "M8 4 V20 M5 4 V8 Q5 11 8 11 Q11 11 11 8 V4 M16.5 20 V4 Q13.5 6.5 13.5 12.5 H16.5"
        MapKind.Cafes -> "M5 9.5 H16 V14 Q16 18.5 10.5 18.5 Q5 18.5 5 14 Z M16 11 Q20 11 20 13 Q20 15 16 15 M8.5 6.5 V4 M12.5 6.5 V4"
        MapKind.Takeaway -> "M5 10.5 Q5 5.5 12 5.5 Q19 5.5 19 10.5 Z M4.5 14.2 H19.5 M6 18.3 H18"
        MapKind.Bars -> "M5.5 5 H18.5 L12 12.5 Z M12 12.5 V19 M8.5 19 H15.5"
        // A three-leaved clover, a price tag, an armchair, a hammer.
        MapKind.IrishPubs -> "M9.2 8 a2.8 2.8 0 1 1 5.6 0 Q14.8 9.5 12 12 Q9.2 9.5 9.2 8 M12 12 Q9.5 14.8 8 14.8 a2.8 2.8 0 1 1 0 -5.6 Q9.5 9.2 12 12 M12 12 Q14.5 9.2 16 9.2 a2.8 2.8 0 1 1 0 5.6 Q14.5 14.8 12 12 Q12 17 14.5 20"
        MapKind.SecondHand -> "M4.5 4.5 H11.5 L19.5 12.5 L12.5 19.5 L4.5 11.5 Z M8.5 8.5 h0.01"
        MapKind.Furniture -> "M7 11 V7 Q7 5 9 5 H15 Q17 5 17 7 V11 M4.5 11 H7.5 V14 H16.5 V11 H19.5 V17.5 H4.5 Z M6.5 17.5 V19.5 M17.5 17.5 V19.5"
        MapKind.Hardware -> "M6 5 H15 Q18 5 19 8.5 H15 V10 H6 Z M10.5 10 V20"
        MapKind.Pharmacies -> "M12 5 V19 M5 12 H19"
        MapKind.Shops -> "M6 9 H18 L17 20 H7 Z M9 9 V7 Q9 4 12 4 Q15 4 15 7 V9"
        MapKind.Pools -> "M4 9 Q6 6.5 8 9 Q10 11.5 12 9 Q14 6.5 16 9 Q18 11.5 20 9 M4 15 Q6 12.5 8 15 Q10 17.5 12 15 Q14 12.5 16 15 Q18 17.5 20 15"
        MapKind.Rinks -> "M7 4 V15.5 H18 Q18 12 14.5 11.8 L12.5 10.5 V4 M5 19.5 H19 M9 15.5 V19.5 M15.5 15.5 V19.5"
        MapKind.Libraries -> "M12 6.5 Q8.5 4.5 4.5 5.5 V18 Q8.5 17 12 19 Q15.5 17 19.5 18 V5.5 Q15.5 4.5 12 6.5 V19"
        MapKind.Community -> "M4.5 11 L12 4.5 L19.5 11 M6.5 9.5 V19.5 H17.5 V9.5"
    }

private val drawings = MapKind.entries.associateWith { addPathNodes(it.drawing).toPath() }

/** Where to eat and drink stands out from everything else. */
private fun MapKind.ink(c: Palette) = when (this) {
    MapKind.Restaurants, MapKind.Cafes, MapKind.Takeaway, MapKind.Bars, MapKind.IrishPubs -> c.leather
    else -> c.ink
}

/** The small key shown in the filters, drawn like the pin. */
@Composable
internal fun KindGlyph(kind: MapKind, modifier: Modifier = Modifier, faint: Boolean = false) {
    val c = Cozy.colors
    Canvas(modifier.size(20.dp)) { drawPin(kind, center, size.minDimension / 2, c, outline = false, alpha = if (faint) 0.55f else 1f) }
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

    // From far away only some have room. How many changes in steps, so that nothing flickers while someone zooms.
    var field by remember { mutableStateOf(IntSize.Zero) }
    val step = ceil(log2(view.radiusKm) * 2)
    val gapKm = with(LocalDensity.current) { if (field == IntSize.Zero) 0.0 else 2.0.pow(step / 2) * 2 * PIN_GAP.toPx() / minOf(field.width, field.height) }
    val everyone = pins
    val picked = remember(everyone, selected) { everyone.firstOrNull { it.id == selected } }
    val pins = remember(everyone, gapKm) { if (gapKm == 0.0) emptyList() else thinned(everyone, gapKm) }

    // Pins that have landed once do not fall again when a filter brings them back.
    val ids = remember(pins) { pins.map { it.id }.toSet() }
    val landed = remember { mutableSetOf<String>() }
    val fresh = remember(ids) { pins.filter { it.id !in landed }.mapIndexed { i, pin -> pin.id to i }.toMap() }
    val drop = remember(ids) { Animatable(if (reduce || fresh.isEmpty()) 1f else 0f) }
    LaunchedEffect(ids) {
        landed += ids
        if (!reduce) drop.animateTo(1f, tween(DROP_TOTAL, easing = LinearEasing))
    }
    val currentPins by rememberUpdatedState(pins)
    val rings = remember(origin) { Animatable(if (reduce) 1f else 0f) }
    LaunchedEffect(origin) { if (!reduce) rings.animateTo(1f, tween(800, delayMillis = 200)) }

    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium, color = c.inkSoft)
    // Only the colour is used: the halo is the same text drawn around itself (see drawRoadLabels).
    val haloStyle = labelStyle.copy(color = c.land)
    val figureStyle = Cozy.data.copy(fontSize = 10.sp, color = c.ink)
    val ringNames = listOf(stringResource(Res.string.places_km, "1"), stringResource(Res.string.places_km, "2"))
    val labels = remember(measurer, labelStyle) { HashMap<String, Pair<TextLayoutResult, TextLayoutResult>>() }

    val nameStyle = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, color = c.ink)
    val names = remember(measurer, nameStyle) { HashMap<String, TextLayoutResult>() }

    Box(modifier.onSizeChanged { field = it }) {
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
            val radius = 9.5.dp.toPx()
            val visible = Rect(-40f, -40f, size.width + 40f, size.height + 40f)
            val shown = pins.filter { it.id != selected && visible.contains(project(it.point)) }
            streets?.let { layer ->
                val plane = PlaneTransform(project)
                // How close the map is, the same measure the road widths follow.
                val f = (km / 60.dp.toPx()).coerceIn(0.3f, 1.5f)
                if (f > 0.8f) {
                    // Not under the start marker, the pins or the zoom buttons.
                    val home = project(origin)
                    val keepClear = listOf(
                        Rect(home, 16.dp.toPx()),
                        Rect(0f, size.height - 160.dp.toPx(), 64.dp.toPx(), size.height),
                    ) + shown.map { Rect(project(it.point), radius) }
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

            shown.asReversed().forEach { pin ->
                val at = project(pin.point)
                val p = progress(fresh[pin.id], drop.value)
                if (p > 0f) drawPin(pin.kind, at.copy(y = at.y - (1 - p) * 16.dp.toPx()), radius, c, outline = true, alpha = min(1f, p * 1.6f))
            }
            // Up close there is room for names, each beside its pin and none over another.
            if (view.radiusKm < NAMES_KM) {
                val taken = shown.mapTo(mutableListOf(Rect(home, 16.dp.toPx()))) { Rect(project(it.point), radius) }
                picked?.let { taken += Rect(project(it.point), radius * 1.6f) }
                shown.forEach { pin ->
                    val at = project(pin.point)
                    val text = names.getOrPut(pin.name) { measurer.measure(pin.name.let { if (it.length > 26) it.take(24).trimEnd() + "..." else it }, nameStyle, maxLines = 1) }
                    val box = Rect(Offset(at.x + radius + 4.dp.toPx(), at.y - text.size.height / 2f), Size(text.size.width.toFloat(), text.size.height.toFloat()))
                    if (box.right > size.width || taken.any { it.overlaps(box) }) return@forEach
                    taken += box
                    drawRect(c.land.copy(alpha = 0.75f), box.topLeft.copy(x = box.left - 2.dp.toPx()), box.size.copy(width = box.width + 4.dp.toPx()))
                    drawText(text, topLeft = box.topLeft)
                }
            }
            picked?.let { pin ->
                val at = project(pin.point)
                // The picked one is larger, ringed in ink, on top of the rest.
                drawCircle(c.paper, radius * 1.9f, at)
                drawCircle(c.ink, radius * 1.9f, at, style = Stroke(2.dp.toPx()))
                drawPin(pin.kind, at, radius * 1.4f, c, outline = false)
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

/** Room between two pins. */
private val PIN_GAP = 21.dp
/** Closer than this, pins have names. */
private const val NAMES_KM = 1.0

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

/** A dot of ink with the drawing left out of it. */
private fun DrawScope.drawPin(kind: MapKind, at: Offset, r: Float, c: Palette, outline: Boolean, alpha: Float = 1f) {
    if (outline) drawCircle(c.paper, r + 1.5.dp.toPx(), at, alpha = alpha)
    drawCircle(kind.ink(c), r, at, alpha = alpha)
    val k = r * 1.28f / 24
    withTransform({ translate(at.x - 12 * k, at.y - 12 * k); scale(k, k, Offset.Zero) }) {
        drawPath(drawings.getValue(kind), c.paper, alpha = alpha, style = Stroke(2.3f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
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
