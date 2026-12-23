package tech.hookin.vancsplora.ui.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import tech.hookin.vancsplora.data.Once
import tech.hookin.vancsplora.model.GeoPoint
import tech.hookin.vancsplora.resources.Res
import kotlin.math.PI
import kotlin.math.cos

/**
 * Main roads, parks and river water of Metro Vancouver from OpenStreetMap (files/maps/streets.json), for maps that
 * look at one part of town. Points are read once onto a fixed plane; each drawing takes only the lines it shows.
 */
object Streets {
    val layer = Once { parse(Res.readBytes("files/maps/streets.json").decodeToString()) }

    /** Residential and other small streets, made by shared/tools/streets.py. Read when a map first comes close enough. */
    val small = Once { Lines(parseSmall(Res.readBytes("files/maps/small-streets.bin")), closed = false) }

    // The plane: degrees east of and north of a point in the middle of the region, east squeezed by cos(latitude).
    internal const val REF_LAT = 49.2
    internal const val REF_LON = -122.9
    internal val SQUEEZE = cos(REF_LAT * PI / 180)

    internal fun x(lon: Double) = ((lon - REF_LON) * SQUEEZE).toFloat()
    internal fun y(lat: Double) = (REF_LAT - lat).toFloat()

    internal fun parse(text: String): StreetLayer {
        val doc = Json.parseToJsonElement(text).jsonObject
        val roads = List(4) { mutableListOf<FloatArray>() }
        val named = mutableListOf<NamedLine>()
        doc.getValue("roads").jsonArray.forEach { item ->
            val road = item.jsonObject
            val rank = road.getValue("rank").jsonPrimitive.int.coerceIn(1, 4)
            val line = road.getValue("line").jsonArray.flat()
            roads[rank - 1] += line
            val name = road["name"]?.jsonPrimitive?.content
            if (name != null && rank <= 2 && line.size >= 4) named += NamedLine(rank, name, line)
        }
        fun areas(key: String) = Lines(doc[key]?.jsonArray.orEmpty().map { it.jsonArray.flat() }, closed = true)
        return StreetLayer(roads.map { Lines(it, closed = false) }, areas("parks"), areas("water"), named)
    }

    /**
     * How many streets, then for each how many points, then for each point its step east and north from the one before,
     * in 1/100000 degree. Numbers take seven bits a byte, and the high bit says that more follow.
     */
    internal fun parseSmall(bytes: ByteArray): List<FloatArray> {
        var at = 0
        fun count(): Int {
            var value = 0
            var shift = 0
            while (true) {
                val byte = bytes[at++].toInt()
                value = value or ((byte and 127) shl shift)
                if (byte >= 0) return value
                shift += 7
            }
        }
        // The sign is in the lowest bit.
        fun step() = count().let { (it ushr 1) xor -(it and 1) }
        var east = 0
        var north = 0
        return List(count()) {
            FloatArray(count() * 2).also { line ->
                for (i in line.indices step 2) {
                    east += step()
                    north += step()
                    line[i] = x(SMALL_WEST + east / 1e5)
                    line[i + 1] = y(SMALL_SOUTH + north / 1e5)
                }
            }
        }
    }

    private const val SMALL_WEST = -123.35
    private const val SMALL_SOUTH = 48.99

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
}

/** A main road that may get a label: its points on the plane as x, y pairs. */
class NamedLine(val rank: Int, val name: String, val xy: FloatArray)

/** Lines or, when [closed], areas on the plane, each as x, y pairs. */
class Lines(all: List<FloatArray>, private val closed: Boolean) {
    private class Line(val xy: FloatArray) {
        var left = Float.MAX_VALUE; var top = Float.MAX_VALUE; var right = -Float.MAX_VALUE; var bottom = -Float.MAX_VALUE
        init {
            for (i in xy.indices step 2) {
                left = minOf(left, xy[i]); right = maxOf(right, xy[i])
                top = minOf(top, xy[i + 1]); bottom = maxOf(bottom, xy[i + 1])
            }
        }
    }

    private val lines = all.filter { it.size >= 4 }.map(::Line)

    /** The lines that touch [bounds] in one path, still on the plane. */
    fun within(bounds: GeoBounds): Path = Path().apply {
        val left = Streets.x(bounds.west); val right = Streets.x(bounds.east)
        val top = Streets.y(bounds.north); val bottom = Streets.y(bounds.south)
        lines.forEach { line ->
            if (line.right < left || line.left > right || line.bottom < top || line.top > bottom) return@forEach
            val xy = line.xy
            moveTo(xy[0], xy[1])
            for (i in 2 until xy.size step 2) lineTo(xy[i], xy[i + 1])
            if (closed) close()
        }
    }

    /** True when [p] lies inside one of the areas. */
    operator fun contains(p: GeoPoint): Boolean {
        val x = Streets.x(p.lon)
        val y = Streets.y(p.lat)
        return lines.any { line ->
            if (x < line.left || x > line.right || y < line.top || y > line.bottom) return@any false
            val ring = line.xy
            var odd = false
            var j = ring.size - 2
            for (i in ring.indices step 2) {
                val y1 = ring[i + 1]
                val y2 = ring[j + 1]
                if ((y1 > y) != (y2 > y) && x < (ring[j] - ring[i]) * (y - y1) / (y2 - y1) + ring[i]) odd = !odd
                j = i
            }
            odd
        }
    }
}

/** [roads] by rank, motorways first. */
class StreetLayer(val roads: List<Lines>, val parks: Lines, val water: Lines, val named: List<NamedLine>)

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
