package tech.hookin.vancsplora.ui.map

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import tech.hookin.vancsplora.data.Once
import tech.hookin.vancsplora.model.Geo
import tech.hookin.vancsplora.model.GeoPoint
import tech.hookin.vancsplora.resources.Res
import tech.hookin.vancsplora.theme.Cozy

/** The coasts of the world, from Natural Earth 1:110m, which is in the public domain. Made by tools/world.py. */
internal val World = Once { readWorld(Res.readBytes("files/maps/world.txt").decodeToString()) }

/** One ring for each line, as steps east and north from the point before, in tenths of a degree. */
internal fun readWorld(text: String): List<List<GeoPoint>> = text.lineSequence().filter { it.isNotBlank() }.map { line ->
    var lon = 0
    var lat = 0
    line.split(' ').map { step ->
        lon += step.substringBefore(',').toInt()
        lat += step.substringAfter(',').toInt()
        GeoPoint(lat / 10.0, lon / 10.0)
    }
}.toList()

/** From the Rockies to the Alps: that is where the family is. */
private val ATLANTIC = GeoBounds(-137.0, 12.0, 30.0, 72.0)
private val EVERYWHERE = GeoBounds(-180.0, -56.0, 180.0, 78.0)
private val RANGES = listOf(52.0 to -118.0, 46.0 to -114.0, 40.0 to -107.0, 61.0 to -128.0, 62.0 to 9.0, 46.5 to 10.0, 67.0 to 17.0, -15.0 to -72.0, -33.0 to -70.0, 30.0 to 83.0, 34.0 to 78.0, 48.0 to 90.0)
private val WOODS = listOf(54.0 to -103.0, 51.0 to -90.0, 50.0 to -73.0, 57.0 to -112.0, 36.0 to -84.0, 61.0 to 26.0, 58.0 to 40.0, 61.0 to 95.0, 63.0 to 120.0, -5.0 to -62.0, 0.0 to 22.0)

/** The small part of the world that shows all of [points] and Vancouver. */
internal fun worldAround(points: List<GeoPoint>): GeoBounds =
    if (points.all { it.lon in ATLANTIC.west + 4..ATLANTIC.east - 4 && it.lat in ATLANTIC.south + 4..ATLANTIC.north - 4 }) ATLANTIC else EVERYWHERE

/** People far away, on a small map drawn like the others, each with the way to Vancouver. */
@Composable
internal fun WorldMap(people: List<Figure>, vancouver: String, description: String, label: TextStyle, modifier: Modifier = Modifier) {
    val c = Cozy.colors
    val coasts = World.current()
    val text = rememberTextMeasurer()
    val bounds = remember(people) { worldAround(people.map { it.point }) }
    val aspect = ((bounds.east - bounds.west) * cos(bounds.centre.lat * PI / 180) / (bounds.north - bounds.south)).toFloat()
    Spacer(
        modifier.fillMaxWidth().aspectRatio(aspect).clipToBounds().background(c.water).semantics { contentDescription = description }.drawWithCache {
            val project = Projection(bounds, size)
            val view = Rect(Offset.Zero, size).inflate(20f * density)
            val shores = coasts.orEmpty().map { ring -> ring.map { project(it) }.clipped(view).thinned(1.2f * density) }.filter { it.size > 2 }
            fun coast(seed: Int, shake: Float) = Path().apply { fillType = PathFillType.EvenOdd; shores.forEach { addPath(handPath(it, shake * density, 7f * density, seed = seed, close = true)) } }
            val land = coast(1, 0.7f)
            val again = coast(11, 0.9f)
            val names = people.map { text.measure(it.label, label) }
            val home = text.measure(vancouver, label)
            val port = project(Geo.DOWNTOWN)
            onDrawBehind {
                val gap = 46f * density
                for (y in 0..(size.height / gap).toInt()) for (x in 0..(size.width / gap).toInt()) {
                    if (chance(x, y, 21) < 0.4f) wave(Offset((x + chance(x, y, 5)) * gap, (y + chance(x, y, 6)) * gap), 4.5f * density, c.ink.copy(alpha = 0.38f))
                }
                for (i in 1 downTo 0) {
                    val far = (2.5f + 3.5f * i) * density * 2
                    drawPath(land, lerp(c.water, c.ink, 0.36f - 0.12f * i), style = Stroke(far + 1.4f * density, join = StrokeJoin.Round))
                    drawPath(land, c.water, style = Stroke(far, join = StrokeJoin.Round))
                }
                drawPath(land, c.land)
                drawPath(land, c.ink, style = pen(1.2f))
                drawPath(again, c.ink.copy(alpha = 0.3f), style = pen(0.7f))
                val soft = c.ink.copy(alpha = 0.6f)
                WOODS.forEachIndexed { i, (lat, lon) -> tree(project.offset(lat, lon), (6f + 2f * chance(i, 3)) * density, soft) }
                RANGES.forEachIndexed { i, (lat, lon) -> mountain(project.offset(lat, lon), (8f + 3f * chance(i, 41)) * density, soft, c.land, i) }
                clipRect { paperGrain(Paper.grain, c) }

                // The way over, bent north as on a globe, and a ship half way.
                people.forEach { one ->
                    val from = project(one.point)
                    val lift = (from - port).getDistance() * 0.22f
                    val way = Path().apply { moveTo(from.x, from.y); quadraticTo((from.x + port.x) / 2, maxOf((from.y + port.y) / 2 - lift, 14f * density), port.x, port.y) }
                    drawPath(way, c.ink, style = Stroke(1.6f * density, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f * density, 5f * density))))
                    val middle = PathMeasure().apply { setPath(way, false) }
                    if (middle.length > 90f * density) ship(middle.getPosition(middle.length / 2) + Offset(0f, 4f * density), 13f * density, c.ink, c.card, if (port.x < from.x) -1f else 1f)
                }
                cross(port, 4.5f * density, c.ink, c.land)
                val slip = Rect(port + Offset(-home.size.width / 2f, 8f * density), Size(home.size.width.toFloat(), home.size.height.toFloat()))
                    .let { it.translate((8f * density - it.left).coerceAtLeast(0f), 0f) }
                drawRect(c.land.copy(alpha = 0.85f), slip.topLeft, slip.size)
                drawText(home, topLeft = slip.topLeft)
                crowd(people, names, c, 0f, listOf(slip)) { project(it) }
                neatline(c.ink, c.land)
            }
        },
    )
}
