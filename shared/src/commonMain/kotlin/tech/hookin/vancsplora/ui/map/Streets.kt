package tech.hookin.vancsplora.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import tech.hookin.vancsplora.resources.Res
import kotlin.math.PI
import kotlin.math.cos

/**
 * Main roads, parks and river water of Metro Vancouver from OpenStreetMap (files/maps/streets.json), for maps that
 * look at one part of town. Paths are built once on a fixed plane and only transformed while the map moves, so
 * panning never rebuilds thousands of points.
 */
object Streets {
    private var cached: StreetLayer? = null

    suspend fun load(): StreetLayer = cached ?: parse(Res.readBytes("files/maps/streets.json").decodeToString()).also { cached = it }

    /** Null for the moment it takes to read the file the first time. */
    @Composable
    fun current(): StreetLayer? {
        val value by produceState(cached) { value = load() }
        return value
    }

    // The plane: degrees east of and north of a point in the middle of the region, east squeezed by cos(latitude).
    internal const val REF_LAT = 49.2
    internal const val REF_LON = -122.9
    internal val SQUEEZE = cos(REF_LAT * PI / 180)

    internal fun x(lon: Double) = ((lon - REF_LON) * SQUEEZE).toFloat()
    internal fun y(lat: Double) = (REF_LAT - lat).toFloat()

    internal fun parse(text: String): StreetLayer {
        val doc = Json.parseToJsonElement(text).jsonObject
        val roads = Array(4) { Path() }
        val named = mutableListOf<NamedLine>()
        doc.getValue("roads").jsonArray.forEach { item ->
            val road = item.jsonObject
            val rank = road.getValue("rank").jsonPrimitive.int.coerceIn(1, 4)
            val line = road.getValue("line").jsonArray.flat()
            roads[rank - 1].addLine(line, close = false)
            val name = road["name"]?.jsonPrimitive?.content
            if (name != null && rank <= 2 && line.size >= 4) named += NamedLine(rank, name, line)
        }
        fun areas(key: String) = Path().apply { doc[key]?.jsonArray?.forEach { addLine(it.jsonArray.flat(), close = true) } }
        return StreetLayer(roads, areas("parks"), areas("water"), named)
    }

    /** [[lon, lat], ...] as x, y pairs on the plane. */
    private fun JsonArray.flat(): FloatArray {
        val out = FloatArray(size * 2)
        forEachIndexed { i, p ->
            val (lon, lat) = p.jsonArray
            out[i * 2] = x(lon.jsonPrimitive.double)
            out[i * 2 + 1] = y(lat.jsonPrimitive.double)
        }
        return out
    }

    private fun Path.addLine(xy: FloatArray, close: Boolean) {
        if (xy.size < 4) return
        moveTo(xy[0], xy[1])
        for (i in 2 until xy.size step 2) lineTo(xy[i], xy[i + 1])
        if (close) close()
    }
}

/** A main road that may get a label: its points on the plane as x, y pairs. */
class NamedLine(val rank: Int, val name: String, val xy: FloatArray)

/** [roads] by rank, motorways first. */
class StreetLayer(val roads: Array<Path>, val parks: Path, val water: Path, val named: List<NamedLine>)

/** How the fixed plane lands on the screen for one [Projection]. */
class PlaneTransform(project: Projection) {
    private val origin = project.offset(Streets.REF_LAT, Streets.REF_LON)
    /** Pixels per plane unit across and down. They differ by well under one percent anywhere in the region. */
    val sx = (project.offset(Streets.REF_LAT, Streets.REF_LON + 1).x - origin.x) / Streets.SQUEEZE.toFloat()
    val sy = project.offset(Streets.REF_LAT - 1, Streets.REF_LON).y - origin.y

    fun toScreen(x: Float, y: Float) = Offset(origin.x + x * sx, origin.y + y * sy)

    fun apply(scope: DrawScope, block: DrawScope.() -> Unit) = scope.withTransform({
        translate(origin.x, origin.y)
        scale(sx, sy, Offset.Zero)
    }, block)
}

/** Road widths in pixels for ranks 1 to 4 at the current zoom; zero hides a rank. */
class RoadStyle(val widths: FloatArray, val road: Color, val casing: Color, val park: Color, val water: Color)

/** Parks, then rivers, then roads from small to large so motorways sit on top. */
fun DrawScope.drawStreets(layer: StreetLayer, plane: PlaneTransform, style: RoadStyle) = plane.apply(this) {
    drawPath(layer.parks, style.park)
    drawPath(layer.water, style.water)
    val unit = plane.sy
    for (rank in 4 downTo 1) {
        val w = style.widths[rank - 1]
        if (w <= 0f) continue
        if (rank == 1) drawPath(layer.roads[0], style.casing, style = Stroke(width = (w + 2f) / unit, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(layer.roads[rank - 1], style.road, style = Stroke(width = w / unit, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
