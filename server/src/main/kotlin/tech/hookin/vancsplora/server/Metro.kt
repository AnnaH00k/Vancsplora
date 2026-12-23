package tech.hookin.vancsplora.server

import kotlin.math.cos
import kotlin.math.hypot
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.decodeFromStream
import tech.hookin.vancsplora.model.Api

/**
 * Which municipality a point is in. The outlines in `metro.json` are the municipal boundaries of OpenStreetMap
 * (© OpenStreetMap contributors, ODbL), fetched once on 2026-12-20 and made coarser, about 15 m, to keep them small.
 * The city and the district of North Vancouver keep separate outlines under one name, and so do both Langleys,
 * because that is how people search.
 */
class Metro internal constructor(outlines: List<Outline>) {
    /** [lines] are pieces of the border, each "lat, lon, lat, lon" and so on. Together they close. */
    @Serializable
    internal class Outline(val name: String, val lines: List<DoubleArray>) {
        private val south = lines.minOf { line -> line.filterIndexed { i, _ -> i % 2 == 0 }.min() }
        private val north = lines.maxOf { line -> line.filterIndexed { i, _ -> i % 2 == 0 }.max() }

        /** Counts how often a line going east crosses the border. Odd means inside, and islands and holes just work. */
        fun contains(lat: Double, lon: Double): Boolean {
            if (lat !in south..north) return false
            var inside = false
            eachEdge { aLat, aLon, bLat, bLon ->
                if ((aLat > lat) != (bLat > lat) && lon < aLon + (lat - aLat) / (bLat - aLat) * (bLon - aLon)) inside = !inside
            }
            return inside
        }

        fun kilometresTo(lat: Double, lon: Double): Double {
            val east = 111.0 * cos(Math.toRadians(lat))
            var best = Double.MAX_VALUE
            eachEdge { aLat, aLon, bLat, bLon ->
                val ax = (aLon - lon) * east
                val ay = (aLat - lat) * 111.0
                val dx = (bLon - aLon) * east
                val dy = (bLat - aLat) * 111.0
                val length = dx * dx + dy * dy
                val along = if (length == 0.0) 0.0 else (-(ax * dx + ay * dy) / length).coerceIn(0.0, 1.0)
                best = minOf(best, hypot(ax + along * dx, ay + along * dy))
            }
            return best
        }

        private inline fun eachEdge(use: (Double, Double, Double, Double) -> Unit) {
            for (line in lines) for (i in 0..line.size - 4 step 2) use(line[i], line[i + 1], line[i + 2], line[i + 3])
        }
    }

    private val region = outlines.single { it.name == REGION }
    private val cities = outlines.filter { it.name != REGION }
    val names: Set<String> = cities.map { it.name }.toSortedSet()

    /**
     * Null outside Metro Vancouver. First Nations reserves and the land around UBC belong to no municipality:
     * there the address on the map decides, and otherwise the nearest city.
     */
    fun city(lat: Double, lon: Double, written: String? = null): String? {
        cities.firstOrNull { it.contains(lat, lon) }?.let { return it.name }
        if (!region.contains(lat, lon)) return null
        val known = written?.let(::plain)
        return names.firstOrNull { plain(it) == known }
            // Campus addresses say Vancouver. The nearest border would be Richmond's, out in the river.
            ?: "Vancouver".takeIf { onCampus(lat, lon) }
            ?: cities.minByOrNull { it.kilometresTo(lat, lon) }?.name
    }

    /** People look for campus by its own name. */
    fun area(lat: Double, lon: Double): String? = "UBC".takeIf { onCampus(lat, lon) && cities.none { it.contains(lat, lon) } }

    private fun onCampus(lat: Double, lon: Double) = lat in 49.235..49.285 && lon in -123.27..-123.195

    internal companion object {
        const val REGION = "Metro Vancouver"

        /** One for everyone who needs it, because it is not small. */
        val shared: Metro by lazy(::load)

        @OptIn(ExperimentalSerializationApi::class)
        fun load(): Metro = Metro(
            checkNotNull(Metro::class.java.getResourceAsStream("/metro.json")) { "metro.json is missing" }
                .buffered().use { Api.json.decodeFromStream<List<Outline>>(it) },
        )
    }
}
