package tech.hookin.vancsplora.ui.map

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import tech.hookin.vancsplora.model.Geo
import tech.hookin.vancsplora.model.GeoPoint
import tech.hookin.vancsplora.model.Leg
import tech.hookin.vancsplora.model.TravelMode
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.LocalReduceMotion

/** A name drawn next to a point, such as "Horseshoe Bay". */
data class MapLabel(val point: GeoPoint, val text: String)

/**
 * A journey drawn like a transit map: roads and rails as solid lines with a white casing, sailings as dotted orange
 * lines over the water. When it first appears the line draws itself from [home] to the end and a small orange dot
 * travels along it, about two seconds in all; with reduce motion on, it is simply there, finished.
 *
 * [home] is where the reader starts. When it is more than a kilometre from downtown, where [legs] begin, a thin
 * dashed line joins the two.
 */
@Composable
fun RouteMap(
    legs: List<Leg>,
    description: String,
    modifier: Modifier = Modifier,
    home: GeoPoint? = null,
    labels: List<MapLabel> = emptyList(),
    /** Change it to play the journey again. */
    playKey: Any? = legs,
) {
    val c = Cozy.colors
    val reduce = LocalReduceMotion.current
    val start = legs.firstOrNull()?.path?.firstOrNull() ?: Geo.DOWNTOWN
    val lead = home?.takeIf { Geo.km(it, start) > 1.0 }
    val bounds = remember(legs, home) { routeBounds(legs, home) }
    val progress = remember(playKey) { Animatable(if (reduce) 1f else 0f) }
    LaunchedEffect(playKey, reduce) {
        if (reduce) progress.snapTo(1f)
        else progress.animateTo(1f, tween(durationMillis = 2200, delayMillis = 250, easing = CubicBezierEasing(0.5f, 0f, 0.3f, 1f)))
    }
    val text = rememberTextMeasurer()
    val labelStyle = TextStyle(fontFamily = Cozy.eyebrow.fontFamily, fontWeight = FontWeight.Medium, fontSize = 11.sp, color = c.ink)

    GeoMap(bounds, description, modifier) { project ->
        val strokes = buildList {
            lead?.let { add(Stroke(project.path(listOf(it, start)), null)) }
            legs.forEach { add(Stroke(project.path(it.path), it.mode)) }
        }
        // Each stroke gets a share of the animation by its drawn length, so the dot moves at an even pace.
        val lengths = strokes.map { PathMeasure().apply { setPath(it.path, false) }.length }
        val total = lengths.sum().coerceAtLeast(1f)
        var left = progress.value * total
        var dot: Offset? = null
        strokes.forEachIndexed { i, s ->
            val share = left.coerceIn(0f, lengths[i])
            left -= lengths[i]
            if (share <= 0f) return@forEachIndexed
            val measure = PathMeasure().apply { setPath(s.path, false) }
            val part = Path().also { measure.getSegment(0f, share, it, true) }
            drawLeg(part, s.mode, c.road, c.ink, c.go, c.lantern)
            if (share < lengths[i] || i == strokes.lastIndex) dot = measure.getPosition(share)
        }
        // Stops: home filled, every change a ring, the end orange.
        lead?.let { homeMarker(project(it), c.ink, c.paper) }
        legs.forEachIndexed { i, leg ->
            val first = leg.path.firstOrNull() ?: return@forEachIndexed
            if (i == 0 && lead == null) homeMarker(project(first), c.ink, c.paper)
            else stop(project(first), c.ink, c.road)
        }
        legs.lastOrNull()?.path?.lastOrNull()?.let { stop(project(it), c.lantern, c.road) }
        labels.forEach { label ->
            val at = project(label.point)
            // Measured without wrapping, then placed right of the point, or left of it when it would run off the map.
            val m = text.measure(label.text, labelStyle, softWrap = false, maxLines = 1)
            val gap = 9f * density
            val x = if (at.x + gap + m.size.width <= size.width) at.x + gap else at.x - gap - m.size.width
            val y = (at.y - 18f * density).coerceIn(2f * density, size.height - m.size.height - 2f * density)
            drawText(m, topLeft = Offset(x.coerceAtLeast(2f * density), y))
        }
        dot?.let {
            drawCircle(c.road, 8f * density, it)
            drawCircle(c.lantern, 6f * density, it)
        }
    }
}

/**
 * The box a [RouteMap] shows for these legs and this home. Public so a screen can draw its own labels on top and
 * have them land on the same spots.
 */
fun routeBounds(legs: List<Leg>, home: GeoPoint?): GeoBounds {
    val start = legs.firstOrNull()?.path?.firstOrNull() ?: Geo.DOWNTOWN
    val lead = home?.takeIf { Geo.km(it, start) > 1.0 }
    val box = GeoBounds.around(legs.flatMap { it.path } + listOfNotNull(lead)) ?: GeoBounds.METRO
    // An eighth of the route's size on every side, at least 3 km, so end markers and their labels fit.
    val span = Geo.km(GeoPoint(box.south, box.west), GeoPoint(box.north, box.east))
    return box.padded(maxOf(3.0, span / 8))
}

/** A line to draw: a leg of the journey, or (mode null) the walk-or-ride from home to the start. */
private class Stroke(val path: Path, val mode: TravelMode?)

private fun DrawScope.drawLeg(path: Path, mode: TravelMode?, casing: Color, ink: Color, road: Color, sea: Color) {
    val w = density
    when (mode) {
        TravelMode.Ferry, TravelMode.SeaBus -> drawPath(
            path, sea,
            style = Stroke(3.5f * w, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.1f, 7f * w))),
        )
        null, TravelMode.Walk -> drawPath(
            path, ink,
            style = Stroke(2f * w, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f * w, 4f * w))),
        )
        else -> {
            // Car and shuttle in green, so a car-free trip reads as all ink at a glance.
            val color = if (mode == TravelMode.Car || mode == TravelMode.Shuttle) road else ink
            drawPath(path, casing, style = Stroke(8f * w, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(path, color, style = Stroke(4f * w, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

private fun DrawScope.homeMarker(at: Offset, ink: Color, paper: Color) {
    drawCircle(ink, 8f * density, at)
    drawCircle(paper, 3f * density, at)
}

private fun DrawScope.stop(at: Offset, edge: Color, fill: Color) {
    drawCircle(fill, 5f * density, at)
    drawCircle(edge, 5f * density, at, style = Stroke(2.5f * density))
}
