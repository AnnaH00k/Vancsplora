package tech.hookin.vancsplora.ui.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import tech.hookin.vancsplora.model.GeoPoint
import tech.hookin.vancsplora.model.RegionOutline
import tech.hookin.vancsplora.theme.Palette
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/** A finished drawing of the land inside [bounds]. Drawn once, then only moved and stretched while the map moves. */
internal class Sheet(val bounds: GeoBounds, val pxPerKm: Float, val palette: Palette, val streets: Boolean, val small: Boolean, val image: ImageBitmap)

/** Peaks around Vancouver, for the little mountains. Decoration, so to the nearest few hundred metres. */
private val PEAKS = listOf(
    49.380 to -123.083, 49.393 to -122.945, 49.412 to -123.193, 49.458 to -123.186, 49.487 to -123.197, 49.851 to -123.005,
    49.975 to -123.043, 50.059 to -122.957, 50.104 to -122.895, 49.363 to -122.501, 49.523 to -122.420, 49.190 to -121.680,
    49.024 to -121.599, 49.164 to -121.216, 49.080 to -120.830, 49.819 to -123.314, 50.349 to -122.446, 49.224 to -124.596,
    49.663 to -125.747, 49.750 to -125.300, 49.550 to -125.420, 48.777 to -121.814, 48.830 to -121.600, 49.640 to -123.040,
    49.700 to -122.700, 49.900 to -122.500, 50.150 to -123.300, 50.250 to -123.700, 49.950 to -123.750, 49.600 to -121.900,
    49.450 to -121.500, 49.800 to -121.700, 50.100 to -121.900, 48.830 to -124.300, 48.900 to -124.550, 49.050 to -124.900,
    49.350 to -121.050, 49.700 to -121.100, 50.050 to -121.250, 50.300 to -124.300, 50.050 to -124.250,
).map { (lat, lon) -> GeoPoint(lat, lon) }

/** Where hand-drawn land gets no trees: the towns. */
private val TOWN = GeoBounds(-123.28, 49.00, -122.45, 49.33)

/** Draws the land inside [bounds] at [size] pixels. Slow on purpose: it runs off the screen's own thread. */
internal fun drawSheet(bounds: GeoBounds, size: Size, density: Float, c: Palette, region: RegionOutline, streets: StreetLayer?, small: Lines?): Sheet {
    val image = ImageBitmap(ceil(size.width).toInt(), ceil(size.height).toInt())
    val project = Projection(bounds, size)
    CanvasDrawScope().draw(Density(density), LayoutDirection.Ltr, Canvas(image), size) {
        land(project, bounds, c, region, streets, small)
    }
    return Sheet(bounds, project.pxPerKm, c, streets != null, small != null, image)
}

private fun DrawScope.land(project: Projection, bounds: GeoBounds, c: Palette, region: RegionOutline, streets: StreetLayer?, small: Lines?) {
    drawRect(c.water)
    val ink = c.ink
    // The shake hangs on one fixed point of the region, so the coast is the same on every sheet of this scale.
    val origin = project.offset(Streets.REF_LAT, Streets.REF_LON)
    val step = 9f * density
    // Only what shows is drawn, and nothing finer than the pen: the whole coast has thousands of points.
    val view = Rect(Offset.Zero, size).inflate(40f * density)
    fun shore(ring: List<List<Double>>) = ring.map { (lon, lat) -> project.offset(lat, lon) }.clipped(view).thinned(1.5f * density)
    fun ring(points: List<Offset>, seed: Int) = handPath(points, 1.1f * density, step, origin, seed, close = true)
    val shores = region.land.map(::shore).filter { it.size > 2 }

    // Even-odd in one path, so lakes inside islands stay open.
    val coast = Path().apply { fillType = PathFillType.EvenOdd; shores.forEach { addPath(ring(it, 1)) } }

    sea(project, bounds, c)
    // Lines along the shore, each fainter than the last. From the outside in, every one covers the middle of the one before.
    for (i in SHORE.indices.reversed()) {
        val far = SHORE[i] * density * 2
        drawPath(coast, androidx.compose.ui.graphics.lerp(c.water, ink, 0.42f - 0.10f * i), style = Stroke(far + 1.6f * density, join = StrokeJoin.Round))
        drawPath(coast, c.water, style = Stroke(far, join = StrokeJoin.Round))
    }
    drawPath(coast, c.land)

    val plane = PlaneTransform(project)
    if (streets != null) {
        val water = streets.water.within(bounds)
        plane.apply(this) { drawPath(streets.parks.within(bounds), c.park); drawPath(water, c.water) }
        plane.apply(this) { drawPath(water, ink.copy(alpha = 0.55f), style = Stroke(1f * density / plane.sy)) }
    }
    val lakes = region.lakes.flatMap { it.rings }.map(::shore).filter { it.size > 2 }
    lakes.forEach { r -> ring(r, 3).let { drawPath(it, c.water); drawPath(it, ink.copy(alpha = 0.7f), style = pen(1f)) } }
    if (streets != null) roads(streets, small, bounds.padded(0.2), plane, project.pxPerKm, c)

    // The pen goes round the coast twice and never quite the same way.
    drawPath(coast, ink, style = pen(1.5f))
    val again = Path().apply { shores.forEach { addPath(ring(it, 11)) } }
    drawPath(again, ink.copy(alpha = 0.35f), style = pen(0.8f))

    growth(project, bounds, c, streets) { at -> shores.count { it.surrounds(at) } % 2 == 1 && lakes.none { it.surrounds(at) } }
}

private val SHORE = floatArrayOf(3.5f, 7.5f, 12f)

/** Small waves here and there. The shore covers those too near the coast. */
private fun DrawScope.sea(project: Projection, bounds: GeoBounds, c: Palette) = scatter(bounds, project, 64f) { at, x, y ->
    if (chance(x, y, 21) < 0.42f) wave(at, (4f + 3f * chance(x, y, 22)) * density, c.ink.copy(alpha = 0.38f))
}

/** Mountains on the peaks, woods in the parks and on the land between them. */
private fun DrawScope.growth(project: Projection, bounds: GeoBounds, c: Palette, streets: StreetLayer?, onLand: (Offset) -> Boolean) {
    val soft = c.ink.copy(alpha = 0.62f)
    val km = project.pxPerKm / density
    // Close up, a mountain sign would only stand in the way of the streets.
    val peaks = if (km > 30f) emptyList() else PEAKS.filter { it.lat in bounds.south..bounds.north && it.lon in bounds.west..bounds.east }.map { project(it) }
    val clear = 26f * density
    scatter(bounds, project, 34f) { at, x, y ->
        if (chance(x, y, 31) > 0.40f) return@scatter
        if (peaks.any { (it - at).getDistance() < clear }) return@scatter
        val p = project.point(at)
        val wood = if (p.lat in TOWN.south..TOWN.north && p.lon in TOWN.west..TOWN.east) streets != null && p in streets.parks
        else streets == null || km < 30f || p in streets.parks
        if (wood && onLand(at)) tree(at, (6.5f + 3f * chance(x, y, 32)) * density, soft)
    }
    peaks.sortedBy { it.y }.forEachIndexed { i, at ->
        val h = (13f + 6f * chance(i, 41)) * density
        mountain(at - Offset(h * 0.9f, -h * 0.12f), h * 0.62f, soft, c.land, i + 50)
        mountain(at, h, soft, c.land, i)
    }
}

/** Calls [draw] for points about [every] dp apart that stay on the same spot of the land while the map moves. */
private inline fun DrawScope.scatter(bounds: GeoBounds, project: Projection, every: Float, draw: (Offset, Int, Int) -> Unit) {
    // The spacing in degrees jumps by doubling, so a small zoom keeps every sign in place.
    val raw = every * density / project.pxPerKm / 111.0
    val lat = 2.0.pow((ln(raw) / ln(2.0)).roundToInt())
    val lon = lat / cos(Streets.REF_LAT * kotlin.math.PI / 180)
    for (y in floor(bounds.south / lat).toInt()..ceil(bounds.north / lat).toInt()) for (x in floor(bounds.west / lon).toInt()..ceil(bounds.east / lon).toInt()) {
        draw(project.offset((y + 0.8 * chance(x, y, 5)) * lat, (x + 0.8 * chance(x, y, 6)) * lon), x, y)
    }
}

/** Major roads as two ink lines with paper between, smaller ones as a single thin line. Widths follow the zoom. */
private fun DrawScope.roads(layer: StreetLayer, small: Lines?, bounds: GeoBounds, plane: PlaneTransform, pxPerKm: Float, c: Palette) = plane.apply(this) {
    val f = (pxPerKm / (60f * density)).coerceIn(0.3f, 1.5f)
    fun line(width: Float) = Stroke(width * density / plane.sy, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = StrokeJoin.Round)
    if (small != null) drawPath(small.within(bounds), c.road.copy(alpha = 0.45f), style = line(0.8f * f))
    if (f >= 0.6f) drawPath(layer.roads[3].within(bounds), c.road.copy(alpha = 0.75f), style = line(0.9f * f))
    if (f >= 0.45f) drawPath(layer.roads[2].within(bounds), c.road, style = line(1.2f * f))
    if (f < 0.45f) {
        drawPath(layer.roads[1].within(bounds), c.road.copy(alpha = 0.7f), style = line(0.8f))
        drawPath(layer.roads[0].within(bounds), c.road, style = line(1.6f))
    } else for (rank in 1 downTo 0) {
        val w = (if (rank == 0) 5f else 3.4f) * f
        val path = layer.roads[rank].within(bounds)
        drawPath(path, c.road, style = line(w + 1.8f))
        drawPath(path, c.land, style = line(w))
    }
}

/** True when [p] lies inside this ring: an odd number of its sides to the right. */
private fun List<Offset>.surrounds(p: Offset): Boolean {
    var odd = false
    var b = last()
    for (a in this) {
        if ((a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) odd = !odd
        b = a
    }
    return odd
}

// ---- Paper ----

private const val TILE = 192

/** One tile of old paper: specks and fibres, dark on nothing. Repeats without a visible seam. */
internal fun drawGrain(): ImageBitmap {
    val image = ImageBitmap(TILE, TILE)
    val size = Size(TILE.toFloat(), TILE.toFloat())
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image), size) {
        fun at(i: Int, seed: Int) = Offset(chance(i, 1, seed) * TILE, chance(i, 2, seed) * TILE)
        // Whatever crosses an edge comes back in on the other side.
        fun everywhere(draw: (Offset) -> Unit) { for (x in -1..1) for (y in -1..1) draw(Offset(x * TILE.toFloat(), y * TILE.toFloat())) }
        for (i in 0 until 1500) drawRect(Color.Black.copy(alpha = 0.03f + 0.07f * chance(i, 3, 60)), at(i, 60), Size(1f + chance(i, 4, 60), 1f))
        for (i in 0 until 46) {
            val from = at(i, 61)
            val turn = chance(i, 5, 61) * 6.28f
            val to = Offset(cos(turn), kotlin.math.sin(turn)) * (5f + 11f * chance(i, 6, 61))
            everywhere { drawLine(Color.Black.copy(alpha = 0.055f), from + it, from + to + it, 0.8f) }
        }
    }
    return image
}

/**
 * Lays the paper's grain over everything drawn so far. [shift] moves it along with a map. Left to the screen's own
 * canvas on purpose: painting it into an image takes longer than all the land.
 */
internal fun DrawScope.paperGrain(tile: ImageBitmap, c: Palette, shift: Offset = Offset.Zero) {
    val x = shift.x.mod(TILE.toFloat()) - TILE
    val y = shift.y.mod(TILE.toFloat()) - TILE
    translate(x, y) {
        drawRect(
            ShaderBrush(ImageShader(tile, TileMode.Repeated, TileMode.Repeated)),
            size = Size(size.width + TILE, size.height + TILE),
            alpha = if (c.isDark) 0.9f else 0.75f,
            colorFilter = ColorFilter.tint(if (c.isDark) Color(0xFFEADBBE) else c.leather),
        )
    }
}
