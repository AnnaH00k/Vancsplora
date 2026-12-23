package tech.hookin.vancsplora.ui.map

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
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
import kotlin.math.sin

/** A name drawn next to a point, such as "Horseshoe Bay". */
data class MapLabel(val point: GeoPoint, val text: String)

/**
 * A journey inked onto the map: the pen follows the way from [home] to the end in about two seconds, a small ship
 * sails the ferry legs, and an X marks the spot. With reduce motion on, it is simply there, finished. Buses and trains
 * are a solid line, driving long dashes, walking short ones, sailings dots.
 *
 * [home] is where the reader starts. When it is more than a kilometre from downtown, where [legs] begin, a line of
 * short dashes joins the two.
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
    bounds: GeoBounds = remember(legs, home) { routeBounds(legs, home) },
) {
    val c = Cozy.colors
    val reduce = LocalReduceMotion.current
    val start = legs.firstOrNull()?.path?.firstOrNull() ?: Geo.DOWNTOWN
    val lead = home?.takeIf { Geo.km(it, start) > 1.0 }
    // The way takes the first part, up to 1; what is left draws the X.
    val progress = remember(playKey) { Animatable(if (reduce) DONE else 0f) }
    LaunchedEffect(playKey, reduce) {
        if (reduce) progress.snapTo(DONE)
        else {
            progress.animateTo(1f, tween(durationMillis = 2200, delayMillis = 250, easing = CubicBezierEasing(0.5f, 0f, 0.3f, 1f)))
            progress.animateTo(DONE, tween(durationMillis = 380, easing = LinearEasing))
        }
    }
    val text = rememberTextMeasurer()
    val labelStyle = TextStyle(fontFamily = Cozy.eyebrow.fontFamily, fontWeight = FontWeight.Medium, fontSize = 11.sp, color = c.ink)

    // Inside the city the land would be bare without its roads and parks.
    GeoMap(bounds, description, modifier, streets = bounds.isTown) { project ->
        fun line(points: List<GeoPoint>, seed: Int) = handPath(points.map { project(it) }, 1.3f * density, 11f * density, seed = seed)
        val strokes = buildList {
            lead?.let { add(Inked(line(listOf(it, start), 90), null)) }
            legs.forEachIndexed { i, leg -> add(Inked(line(leg.path, 91 + i), leg.mode)) }
        }
        // Each stroke gets a share of the animation by its drawn length, so the pen moves at an even pace.
        val measures = strokes.map { PathMeasure().apply { setPath(it.path, false) } }
        val lengths = measures.map { it.length }
        var left = progress.value.coerceAtMost(1f) * lengths.sum().coerceAtLeast(1f)
        var tip: Offset? = null
        val ships = mutableListOf<() -> Unit>()
        strokes.forEachIndexed { i, s ->
            val share = left.coerceIn(0f, lengths[i])
            left -= lengths[i]
            if (share <= 0f) return@forEachIndexed
            val part = Path().also { measures[i].getSegment(0f, share, it, true) }
            drawLeg(part, s.mode, c.land, c.ink)
            if (progress.value < 1f && share < lengths[i]) tip = measures[i].getPosition(share)
            if (s.mode?.sails == true && lengths[i] > 34f * density) {
                // It sails to the middle of the crossing and stays there, so a finished map still shows a ship.
                val sailed = minOf(share, lengths[i] * 0.5f)
                val at = measures[i].getPosition(sailed)
                val bow = if (measures[i].getTangent(sailed).x < 0) -1f else 1f
                val sway = 5f * sin(sailed / (9f * density))
                ships += { ship(at - Offset(0f, 3f * density), 15f * density, c.ink, c.card, bow, sway) }
            }
        }
        // Stops: home filled, every change a ring, and the X where the treasure is.
        lead?.let { homeMarker(project(it), c.ink, c.land) }
        legs.forEachIndexed { i, leg ->
            val first = leg.path.firstOrNull() ?: return@forEachIndexed
            if (i == 0 && lead == null) homeMarker(project(first), c.ink, c.land)
            else stop(project(first), c.ink, c.land)
        }
        ships.forEach { it() }
        legs.lastOrNull()?.path?.lastOrNull()?.let { cross(project(it), 7f * density, c.ink, c.land, (progress.value - 1f) / (DONE - 1f)) }
        labels.forEach { label ->
            val at = project(label.point)
            // Measured without wrapping, then placed right of the point, or left of it when it would run off the map.
            val m = text.measure(label.text, labelStyle, softWrap = false, maxLines = 1)
            val gap = 12f * density
            val x = if (at.x + gap + m.size.width <= size.width - 6f * density) at.x + gap else at.x - gap - m.size.width
            val y = (at.y - 18f * density).coerceIn(8f * density, size.height - m.size.height - 8f * density)
            val from = Offset(x.coerceAtLeast(8f * density), y)
            drawRect(c.land.copy(alpha = 0.75f), from - Offset(3f * density, 0f), Size(m.size.width + 6f * density, m.size.height.toFloat()))
            drawText(m, topLeft = from)
        }
        tip?.let { nib(it, c.ink, c.card) }
    }
}

private const val DONE = 1.2f

private val TravelMode.sails get() = this == TravelMode.Ferry || this == TravelMode.SeaBus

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
private class Inked(val path: Path, val mode: TravelMode?)

private fun DrawScope.drawLeg(path: Path, mode: TravelMode?, paper: Color, ink: Color) {
    val w = density
    fun dashes(on: Float, off: Float) = PathEffect.dashPathEffect(floatArrayOf(on * w, off * w))
    // Paper shows round every line, as if the pen had been careful with the coast.
    drawPath(path, paper.copy(alpha = 0.8f), style = Stroke(7f * w, cap = StrokeCap.Round, join = StrokeJoin.Round))
    when (mode) {
        TravelMode.Ferry, TravelMode.SeaBus -> drawPath(path, ink, style = Stroke(3.2f * w, cap = StrokeCap.Round, pathEffect = dashes(0.1f, 7f)))
        null, TravelMode.Walk -> drawPath(path, ink, style = Stroke(2f * w, cap = StrokeCap.Round, pathEffect = dashes(3f, 5f)))
        TravelMode.Car, TravelMode.Shuttle -> drawPath(path, ink, style = Stroke(2.8f * w, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = dashes(11f, 6f)))
        else -> drawPath(path, ink, style = Stroke(2.8f * w, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** The pen that draws the way: a quill held to the right. */
private fun DrawScope.nib(at: Offset, ink: Color, feather: Color) {
    val r = 26f * density
    fun p(x: Float, y: Float) = Offset(at.x + x * r, at.y - y * r)
    val vane = Path().apply {
        p(0.22f, 0.30f).let { moveTo(it.x, it.y) }
        val a = p(0.20f, 0.85f); val b = p(0.95f, 1.25f); quadraticTo(a.x, a.y, b.x, b.y)
        val d = p(0.95f, 0.62f); val e = p(0.22f, 0.30f); quadraticTo(d.x, d.y, e.x, e.y); close()
    }
    drawPath(vane, feather)
    drawPath(vane, ink, style = pen(1.2f))
    drawLine(ink, at, p(0.80f, 1.06f), 1.4f * density, StrokeCap.Round)
}

private fun DrawScope.homeMarker(at: Offset, ink: Color, paper: Color) {
    drawCircle(paper, 9.5f * density, at)
    drawCircle(ink, 7.5f * density, at)
    drawCircle(paper, 2.8f * density, at)
}

private fun DrawScope.stop(at: Offset, edge: Color, fill: Color) {
    drawCircle(fill, 5f * density, at)
    drawCircle(edge, 4.5f * density, at, style = Stroke(1.8f * density))
}
