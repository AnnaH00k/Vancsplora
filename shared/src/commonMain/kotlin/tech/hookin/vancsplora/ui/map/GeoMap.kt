package tech.hookin.vancsplora.ui.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import tech.hookin.vancsplora.model.GeoPoint
import tech.hookin.vancsplora.model.RegionOutline
import tech.hookin.vancsplora.theme.Cozy
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min

/**
 * Turns degrees into pixels for one map size: a plain equirectangular projection squeezed by cos(latitude),
 * which is accurate enough across a region this small. The whole of [bounds] fits, centred.
 */
class Projection(bounds: GeoBounds, val size: Size) {
    private val squeeze = cos(bounds.centre.lat * PI / 180)
    private val scale: Double
    private val x0: Double
    private val y0: Double

    init {
        val w = (bounds.east - bounds.west) * squeeze
        val h = bounds.north - bounds.south
        scale = min(size.width / w, size.height / h)
        x0 = bounds.west * squeeze - (size.width / scale - w) / 2
        y0 = bounds.north + (size.height / scale - h) / 2
    }

    fun offset(lat: Double, lon: Double) = Offset(((lon * squeeze - x0) * scale).toFloat(), ((y0 - lat) * scale).toFloat())
    operator fun invoke(p: GeoPoint) = offset(p.lat, p.lon)

    /** The point under a pixel, for taps. */
    fun point(at: Offset) = GeoPoint(y0 - at.y / scale, (at.x / scale + x0) / squeeze)

    /** Pixels per kilometre, for drawing distance rings. */
    val pxPerKm: Float get() = (scale / 111.0).toFloat()

    /** One path through [points], in order. */
    fun path(points: List<GeoPoint>) = Path().apply {
        points.forEachIndexed { i, p -> val o = this@Projection(p); if (i == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) }
    }
}

/**
 * The drawn base map: sea, land and lakes inside [bounds], plus whatever [layers] draw on top. [description] is
 * what a screen reader says about the map, since nothing in a canvas can be read out. [overlay] holds things that
 * must be real elements, such as buttons.
 */
@Composable
fun GeoMap(
    bounds: GeoBounds,
    description: String,
    modifier: Modifier = Modifier,
    overlay: @Composable BoxScope.() -> Unit = {},
    layers: DrawScope.(Projection) -> Unit = {},
) {
    val c = Cozy.colors
    val region = Region.current()
    Box(modifier.clipToBounds().background(c.water)) {
        Canvas(Modifier.matchParentSize().semantics { contentDescription = description }) {
            val project = Projection(bounds, size)
            if (region != null) {
                drawPath(region.landPath(project), c.land)
                region.lakes.forEach { lake -> lake.rings.forEach { drawPath(project.ring(it), c.water) } }
            }
            layers(project)
        }
        overlay()
        Text(
            "© OpenStreetMap",
            Modifier.align(Alignment.BottomEnd).padding(horizontal = 10.dp, vertical = 6.dp),
            style = Cozy.data.copy(fontSize = Cozy.data.fontSize * 0.8f),
            color = c.inkSoft,
        )
    }
}

private fun Projection.ring(ring: List<List<Double>>) = Path().apply {
    ring.forEachIndexed { i, (lon, lat) -> val o = offset(lat, lon); if (i == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) }
    close()
}

/** Every land ring in one path, filled even-odd so holes (lakes inside islands) stay open. */
private fun RegionOutline.landPath(project: Projection) = Path().apply {
    fillType = PathFillType.EvenOdd
    land.forEach { addPath(project.ring(it)) }
}
