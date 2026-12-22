package tech.hookin.vancsplora.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import tech.hookin.vancsplora.model.Api
import tech.hookin.vancsplora.model.GeoPoint
import tech.hookin.vancsplora.model.RegionOutline
import tech.hookin.vancsplora.resources.Res
import kotlin.math.max
import kotlin.math.min

/** Land and lakes from Tofino to Manning Park, from OpenStreetMap. Shipped with the app, so maps work offline. */
object Region {
    private var cached: RegionOutline? = null

    suspend fun load(): RegionOutline = cached
        ?: Api.json.decodeFromString(RegionOutline.serializer(), Res.readBytes("files/maps/region.json").decodeToString()).also { cached = it }

    /** Null for the moment it takes to read the file the first time. */
    @Composable
    fun current(): RegionOutline? {
        val value by produceState(cached) { value = load() }
        return value
    }
}

/** A box on the map, in degrees. */
data class GeoBounds(val west: Double, val south: Double, val east: Double, val north: Double) {
    val centre get() = GeoPoint((south + north) / 2, (west + east) / 2)

    /** Grown on every side by [km], so routes and pins are not drawn against the edge. */
    fun padded(km: Double): GeoBounds {
        val dLat = km / 111.0
        val dLon = km / (111.0 * kotlin.math.cos(centre.lat * kotlin.math.PI / 180))
        return GeoBounds(west - dLon, south - dLat, east + dLon, north + dLat)
    }

    companion object {
        /** The smallest box around [points]. */
        fun around(points: Iterable<GeoPoint>): GeoBounds? {
            var w = Double.MAX_VALUE; var s = Double.MAX_VALUE; var e = -Double.MAX_VALUE; var n = -Double.MAX_VALUE
            var any = false
            for (p in points) { any = true; w = min(w, p.lon); e = max(e, p.lon); s = min(s, p.lat); n = max(n, p.lat) }
            return if (any) GeoBounds(w, s, e, n) else null
        }

        /** Metro Vancouver, for a first look before anything is chosen. */
        val METRO = GeoBounds(-123.30, 49.00, -122.50, 49.40)
    }
}
