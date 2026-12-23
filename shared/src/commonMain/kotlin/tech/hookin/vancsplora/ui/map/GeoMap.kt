package tech.hookin.vancsplora.ui.map

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import tech.hookin.vancsplora.model.GeoPoint
import tech.hookin.vancsplora.model.RegionOutline
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.theme.Palette
import tech.hookin.vancsplora.ui.LocalReduceMotion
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

    /** Everything that shows, which is more than the bounds when the shapes differ. */
    fun visible(): GeoBounds {
        val a = point(Offset.Zero)
        val b = point(Offset(size.width, size.height))
        return GeoBounds(a.lon, b.lat, b.lon, a.lat)
    }

    /** Pixels per kilometre, for drawing distance rings. */
    val pxPerKm: Float get() = (scale / 111.0).toFloat()

    /** One path through [points], in order. */
    fun path(points: List<GeoPoint>) = Path().apply {
        points.forEachIndexed { i, p -> val o = this@Projection(p); if (i == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) }
    }
}

/**
 * The base map, drawn like an explorer's: an ink coast with lines along the shore, mountains, woods and a compass rose
 * on old paper, plus whatever [layers] draw on top. The land is drawn once, off the screen's thread, and then only
 * moved, so dragging and animations stay smooth. [streets] adds roads, rivers and parks; [roams] draws a little more
 * than fits, for maps that can be dragged.
 *
 * [description] is what a screen reader says about the map, since nothing in a canvas can be read out. [overlay]
 * holds things that must be real elements, such as buttons.
 */
@Composable
fun GeoMap(
    bounds: GeoBounds,
    description: String,
    modifier: Modifier = Modifier,
    overlay: @Composable BoxScope.() -> Unit = {},
    streets: Boolean = false,
    roams: Boolean = false,
    layers: DrawScope.(Projection) -> Unit = {},
) {
    val c = Cozy.colors
    val sheet = rememberSheet(bounds, streets, roams)
    val reduce = LocalReduceMotion.current
    val ready = sheet.current != null
    val ink by animateFloatAsState(if (ready) 1f else 0f, if (reduce) snap() else tween(450), label = "ink")
    Box(modifier.clipToBounds().background(c.water).onSizeChanged { sheet.size = it }) {
        Canvas(Modifier.matchParentSize().semantics { contentDescription = description }) {
            val project = Projection(bounds, size)
            var shift = Offset.Zero
            sheet.current?.let { drawn ->
                val from = project.offset(drawn.bounds.north, drawn.bounds.west)
                val to = project.offset(drawn.bounds.south, drawn.bounds.east)
                withTransform({
                    translate(from.x, from.y)
                    scale((to.x - from.x) / drawn.image.width, (to.y - from.y) / drawn.image.height, Offset.Zero)
                }) { drawImage(drawn.image, alpha = ink) }
                shift = from
            }
            // Clipped, because the grain reaches past the edge to be able to move.
            clipRect { paperGrain(Paper.grain, c, shift) }
            val roomy = size.width > 260 * density && size.height > 220 * density
            if (roomy) compassRose(Offset(size.width - 42f * density, size.height - 70f * density), 25f * density, c.ink.copy(alpha = 0.85f), c.land)
            layers(project)
            neatline(c.ink, c.land)
        }
        overlay()
        Text(
            "© OpenStreetMap",
            Modifier.align(Alignment.BottomEnd).padding(7.dp).background(c.land.copy(alpha = 0.8f)).padding(horizontal = 4.dp),
            style = Cozy.data.copy(fontSize = Cozy.data.fontSize * 0.8f),
            color = c.inkSoft,
        )
    }
}

/** The sheet of land on show, and how large the map is on screen. */
private class SheetState {
    var size by mutableStateOf(IntSize.Zero)
    var current by mutableStateOf<Sheet?>(null)
}

/** Small streets show from this many dp per kilometre. Further away they would only be a grey mass. */
private const val SMALL_FROM = 55

private class Wanted(val visible: GeoBounds, val pxPerKm: Float, val size: Size, val colours: Palette, val region: RegionOutline?, val streets: StreetLayer?, val small: Lines?)

/** Keeps a sheet that covers what is on screen. A new one is drawn only when the map leaves it or zooms well past it. */
@Composable
private fun rememberSheet(bounds: GeoBounds, streets: Boolean, roams: Boolean): SheetState {
    val state = remember { SheetState() }
    val density = LocalDensity.current.density
    val region = Region.current()
    val layer = if (streets) Streets.layer.current() else null
    val colours = Cozy.colors
    val now by rememberUpdatedState(bounds)
    val land by rememberUpdatedState(region)
    val roads by rememberUpdatedState(layer)
    val palette by rememberUpdatedState(colours)
    fun project() = Size(state.size.width.toFloat(), state.size.height.toFloat()).takeIf { it.width >= 1 && it.height >= 1 }?.let { Projection(now, it) }
    val close by remember(density, streets) { derivedStateOf { streets && project().let { it != null && it.pxPerKm >= SMALL_FROM * density } } }
    val side by rememberUpdatedState(if (close) Streets.small.current() else null)
    LaunchedEffect(density, streets, roams) {
        snapshotFlow {
            val size = Size(state.size.width.toFloat(), state.size.height.toFloat())
            if (size.width < 1 || size.height < 1) null
            else Projection(now, size).let { Wanted(it.visible(), it.pxPerKm, size, palette, land, roads, side) }
        }.conflate().collect { want ->
            if (want?.region == null || (streets && want.streets == null)) return@collect
            val have = state.current
            if (have != null && have.palette == want.colours && have.streets == streets && (have.small || want.small == null) &&
                have.bounds.covers(want.visible) && want.pxPerKm / have.pxPerKm in 0.72f..1.4f
            ) return@collect
            val room = if (roams) 1.5f else 1f
            state.current = withContext(Dispatchers.Default) {
                drawSheet(want.visible.stretched(room.toDouble()), want.size * room, density, want.colours, want.region, want.streets, want.small)
            }
        }
    }
    return state
}

/** The paper every map and page is drawn on. Made once. */
internal object Paper {
    val grain by lazy { drawGrain() }
}

private fun GeoBounds.stretched(by: Double): GeoBounds {
    val x = (east - west) * (by - 1) / 2
    val y = (north - south) * (by - 1) / 2
    return GeoBounds(west - x, south - y, east + x, north + y)
}

/** With a hair of tolerance, because the same bounds computed twice differ in the last digits. */
private fun GeoBounds.covers(o: GeoBounds) = west <= o.west + 1e-6 && east >= o.east - 1e-6 && south <= o.south + 1e-6 && north >= o.north - 1e-6

/** A title on a paper scroll, as on the corner of an old map. */
@Composable
fun MapTitle(text: String, modifier: Modifier = Modifier) {
    val c = Cozy.colors
    Text(
        text,
        modifier.drawBehind { scroll(c.card, c.ink, c.shade) }.padding(horizontal = 26.dp, vertical = 7.dp),
        style = MaterialTheme.typography.titleMedium,
        color = c.ink,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** A ribbon with both ends folded back. */
private fun DrawScope.scroll(fill: Color, ink: Color, shade: Color) {
    val end = 13f * density
    val drop = 6f * density
    fun tail(left: Boolean) = Path().apply {
        fun x(v: Float) = if (left) v else size.width - v
        moveTo(x(0f), drop); lineTo(x(end * 1.7f), drop); lineTo(x(end * 1.7f), size.height + drop); lineTo(x(0f), size.height + drop)
        lineTo(x(end * 0.55f), size.height / 2 + drop); close()
    }
    listOf(true, false).forEach { tail(it).let { path -> drawPath(path, shade); drawPath(path, ink, style = pen(1.2f)) } }
    listOf(true, false).forEach { left ->
        val a = if (left) end else size.width - end
        val b = if (left) end * 1.7f else size.width - end * 1.7f
        drawPath(Path().apply { moveTo(a, size.height); lineTo(b, size.height); lineTo(b, size.height + drop); close() }, ink)
    }
    val middle = Size(size.width - 2 * end, size.height)
    drawRect(fill, Offset(end, 0f), middle)
    drawRect(ink, Offset(end, 0f), middle, style = pen(1.2f))
}
