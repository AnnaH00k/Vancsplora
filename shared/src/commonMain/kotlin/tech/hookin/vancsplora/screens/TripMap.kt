package tech.hookin.vancsplora.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.model.GeoPoint
import tech.hookin.vancsplora.model.TravelMode
import tech.hookin.vancsplora.model.Trip
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.LocalReduceMotion
import tech.hookin.vancsplora.ui.map.GeoBounds
import tech.hookin.vancsplora.ui.map.GeoMap
import tech.hookin.vancsplora.ui.map.Projection
import tech.hookin.vancsplora.ui.map.cross
import kotlin.math.PI
import kotlin.math.cos

// ---- Overview map ----

/**
 * Every destination as a small pin around the reader's starting point. Saved trips are diamonds, the rest rings, so
 * saving reads by shape. Trips the filters leave out fade back. Pins drop in one after another when the map first
 * shows; with reduce motion they are simply there. A tap near a pin opens that trip; the list below does the same
 * for everyone else.
 */
@Composable
internal fun TripsOverviewMap(
    trips: List<Trip>,
    shown: Set<String>,
    saved: Set<String>,
    origin: GeoPoint,
    originLabel: String,
    description: String,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier) {
        val aspect = if (maxHeight.value > 0f) maxWidth.value / maxHeight.value else 1.5f
        OverviewCanvas(trips, shown, saved, origin, originLabel, description, onOpen, aspect)
    }
}

@Composable
private fun OverviewCanvas(
    trips: List<Trip>,
    shown: Set<String>,
    saved: Set<String>,
    origin: GeoPoint,
    originLabel: String,
    description: String,
    onOpen: (String) -> Unit,
    aspect: Float,
) {
    val c = Cozy.colors
    val reduce = LocalReduceMotion.current
    val pins = remember(trips) { trips.mapNotNull { t -> t.point?.let { t.id to it } } }
    val names = remember(trips) { trips.associate { it.id to it.name } }
    val bounds = remember(pins, origin, aspect) { overviewBounds(pins.map { it.second } + origin, aspect) }
    val drop = remember { Animatable(if (reduce) 1f else 0f) }
    LaunchedEffect(reduce) {
        if (reduce) drop.snapTo(1f) else drop.animateTo(1f, tween(1100, delayMillis = 200, easing = CubicBezierEasing(0.3f, 0f, 0.2f, 1f)))
    }
    // How strongly each pin is drawn: 1 when the filters keep it, 0 when they leave it out.
    val emphasis = pins.map { (id, _) ->
        key(id) { animateFloatAsState(if (id in shown) 1f else 0f, if (reduce) snap() else tween(350), label = "pin").value }
    }
    val text = rememberTextMeasurer()
    val nameStyle = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, color = c.ink)
    // Names only when few are left, so they do not pile up.
    val named = shown.size in 1..5

    GeoMap(
        bounds, description,
        Modifier.fillMaxSize().pointerInput(pins, bounds) {
            detectTapGestures { at ->
                val project = Projection(bounds, size.toSize())
                val reach = 24.dp.toPx()
                fun spot(p: GeoPoint) = project(bounds.clamp(p))
                pins.minByOrNull { (spot(it.second) - at).getDistance() }
                    ?.takeIf { (spot(it.second) - at).getDistance() <= reach }
                    ?.let { onOpen(it.first) }
            }
        },
        overlay = { Legend(originLabel, Modifier.align(Alignment.BottomStart).padding(10.dp)) },
    ) { project ->
        val home = project(bounds.clamp(origin))
        homePin(home, c.ink, c.paper)
        placeName(text, originLabel, home + Offset(10f * density, -8f * density), nameStyle, c.land)
        val step = 0.55f / pins.size.coerceAtLeast(1)
        pins.forEachIndexed { i, (id, point) ->
            val t = ((drop.value - i * step) / 0.45f).coerceIn(0f, 1f)
            if (t <= 0f) return@forEachIndexed
            val e = emphasis[i]
            // A trip past the edge of the drawn region sits on the edge, with a short tick pointing on.
            val inside = bounds.clamp(point)
            val spot = project(inside)
            if (inside != point) {
                val away = project(point) - spot
                val unit = away / away.getDistance().coerceAtLeast(1f)
                drawLine(c.ink.copy(alpha = t * (0.35f + 0.65f * emphasis[i])), spot + unit * 7f * density, spot + unit * 14f * density, 2f * density, StrokeCap.Round)
            }
            val at = spot - Offset(0f, (1f - t) * 14f * density)
            val alpha = t * (0.35f + 0.65f * e)
            val r = (3.5f + 1.5f * e) * density
            if (id in saved) diamond(at, r * 1.4f, c.ink.copy(alpha = alpha), c.paper.copy(alpha = alpha))
            else ring(at, r, c.ink.copy(alpha = alpha), c.paper.copy(alpha = alpha))
            if (named && id in shown) {
                placeName(text, names[id].orEmpty(), at + Offset(8f * density, -8f * density), nameStyle.copy(color = c.ink.copy(alpha = t)), c.land.copy(alpha = t))
            }
        }
    }
}

/** A name with paper left clear around it, so mountains and coast do not run through the letters. */
private fun DrawScope.placeName(text: TextMeasurer, name: String, at: Offset, style: TextStyle, paper: Color) {
    val words = text.measure(name, style, softWrap = false, maxLines = 1)
    drawText(words, paper, at, drawStyle = Stroke(4f * density, join = StrokeJoin.Round))
    drawText(words, topLeft = at, drawStyle = Fill)
}

/** Where the bundled outline of land and sea ends: files/maps/region.json. Outside it everything would read as sea. */
internal val DRAWN = GeoBounds(-126.15, 48.25, -120.45, 50.55)

/**
 * A box around [points] with the map's own [aspect] (width over height), kept inside [DRAWN] so the coast never
 * stops at a straight edge. When the points need more room than that, the box is as large as it can be.
 */
internal fun overviewBounds(points: List<GeoPoint>, aspect: Float): GeoBounds {
    val squeeze = cos(DRAWN.centre.lat * PI / 180)
    val around = (GeoBounds.around(points) ?: GeoBounds.METRO).padded(12.0)
    val c = around.centre
    var w = (around.east - around.west) * squeeze
    var h = around.north - around.south
    if (w / h < aspect) w = h * aspect else h = w / aspect
    val maxW = (DRAWN.east - DRAWN.west) * squeeze
    val maxH = DRAWN.north - DRAWN.south
    if (w > maxW) { w = maxW; h = w / aspect }
    if (h > maxH) { h = maxH; w = h * aspect }
    val dLon = w / squeeze / 2
    val dLat = h / 2
    val lon = c.lon.coerceIn(DRAWN.west + dLon, DRAWN.east - dLon)
    val lat = c.lat.coerceIn(DRAWN.south + dLat, DRAWN.north - dLat)
    return GeoBounds(lon - dLon, lat - dLat, lon + dLon, lat + dLat)
}

/** [p] moved onto the edge of the box when it lies outside, a little inside so a pin is whole. */
internal fun GeoBounds.clamp(p: GeoPoint): GeoPoint {
    val mLat = (north - south) * 0.07
    val mLon = (east - west) * 0.04
    return GeoPoint(p.lat.coerceIn(south + mLat, north - mLat), p.lon.coerceIn(west + mLon, east - mLon))
}

/** Says what each shape means, since a canvas cannot. Hidden from screen readers: the map's description covers it. */
@Composable
private fun Legend(originLabel: String, modifier: Modifier) {
    val c = Cozy.colors
    val style = Cozy.data.copy(fontSize = 11.sp)
    Row(
        modifier.background(c.paper.copy(alpha = 0.9f), MaterialTheme.shapes.small).padding(horizontal = 8.dp, vertical = 5.dp)
            .clearAndSetSemantics {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Canvas(Modifier.size(10.dp)) { ring(center, 4f * density, c.ink, c.paper) }
        Text(stringResource(Res.string.trips_legend_trip), style = style, color = c.ink)
        Spacer(Modifier.width(4.dp))
        Canvas(Modifier.size(12.dp)) { diamond(center, 5.5f * density, c.ink, c.paper) }
        Text(stringResource(Res.string.trips_legend_saved), style = style, color = c.ink)
        Spacer(Modifier.width(4.dp))
        Canvas(Modifier.size(12.dp)) { homePin(center, c.ink, c.paper, 5f) }
        Text(originLabel, style = style, color = c.ink)
    }
}

private fun DrawScope.ring(at: Offset, r: Float, ink: Color, fill: Color) {
    drawCircle(fill, r, at)
    drawCircle(ink, r, at, style = Stroke(1.8f * density))
}

private fun DrawScope.diamond(at: Offset, r: Float, ink: Color, edge: Color) {
    val path = Path().apply {
        moveTo(at.x, at.y - r); lineTo(at.x + r, at.y); lineTo(at.x, at.y + r); lineTo(at.x - r, at.y); close()
    }
    drawPath(path, edge, style = Stroke(2.5f * density))
    drawPath(path, ink)
}

private fun DrawScope.homePin(at: Offset, ink: Color, paper: Color, r: Float = 7f) {
    drawCircle(ink, r * density, at)
    drawCircle(paper, r * 0.38f * density, at)
}

// ---- Save mark ----

/** The same diamond as on the map: hollow until saved, then filled. */
@Composable
internal fun SaveMark(saved: Boolean, modifier: Modifier = Modifier) {
    val c = Cozy.colors
    Canvas(modifier.size(14.dp)) {
        val r = size.minDimension / 2 - 1.5f * density
        val path = Path().apply {
            moveTo(center.x, center.y - r); lineTo(center.x + r, center.y); lineTo(center.x, center.y + r); lineTo(center.x - r, center.y); close()
        }
        if (saved) drawPath(path, c.ink)
        drawPath(path, c.ink, style = Stroke(1.8f * density))
    }
}

// ---- Journey diagram ----

/** One stop of the vertical transit diagram. [mode] null is the rough ride downtown; [last] is the destination. */
internal data class JourneyRow(val mode: TravelMode?, val title: String, val note: String?, val time: String?, val last: Boolean = false)

/**
 * The journey as a strip map, top to bottom: a marker per leg in the same style as on the route map (ink dot for bus
 * and train, dotted ring for a sailing, square for driving, dashed ring for walking), joined by that leg's
 * line, then the destination.
 */
@Composable
internal fun JourneyDiagram(rows: List<JourneyRow>) = Column {
    rows.forEach { row ->
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).semantics(mergeDescendants = true) {}) {
            ModeLine(row.mode, row.last, Modifier.width(28.dp).fillMaxHeight())
            Column(Modifier.weight(1f).padding(bottom = 20.dp)) {
                Text(row.title, style = MaterialTheme.typography.titleSmall)
                row.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Cozy.colors.inkSoft) }
            }
            row.time?.let {
                Spacer(Modifier.width(12.dp))
                Text(it, Modifier.padding(top = 2.dp), style = Cozy.data, color = Cozy.colors.ink)
            }
        }
    }
}

@Composable
private fun ModeLine(mode: TravelMode?, last: Boolean, modifier: Modifier) {
    val c = Cozy.colors
    Canvas(modifier) {
        val w = density
        val at = Offset(9f * w, 11f * w)
        if (!last) {
            val end = Offset(at.x, size.height + 11f * w)
            when (mode) {
                TravelMode.Ferry, TravelMode.SeaBus -> drawLine(
                    c.leather, at, end, 3f * w, StrokeCap.Round, PathEffect.dashPathEffect(floatArrayOf(0.1f, 6f * w)),
                )
                null, TravelMode.Walk -> drawLine(c.ink, at, end, 2f * w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f * w, 4f * w)))
                TravelMode.Car, TravelMode.Shuttle -> drawLine(c.ink, at, end, 3f * w, StrokeCap.Round, PathEffect.dashPathEffect(floatArrayOf(9f * w, 6f * w)))
                else -> drawLine(c.ink, at, end, 3f * w)
            }
        }
        val r = 6f * w
        when {
            last -> cross(at, r * 0.9f, c.ink, c.paper)
            mode == TravelMode.Ferry || mode == TravelMode.SeaBus -> {
                drawCircle(c.paper, r, at)
                drawCircle(c.leather, r - 1.5f * w, at, style = Stroke(3f * w, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.1f, 4.5f * w))))
            }
            mode == null || mode == TravelMode.Walk -> {
                drawCircle(c.paper, r, at)
                drawCircle(c.ink, r - 1f * w, at, style = Stroke(2f * w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f * w, 2.5f * w))))
            }
            mode == TravelMode.Car || mode == TravelMode.Shuttle -> drawRect(c.ink, at - Offset(r * 0.85f, r * 0.85f), Size(r * 1.7f, r * 1.7f))
            else -> drawCircle(c.ink, r, at)
        }
    }
}
