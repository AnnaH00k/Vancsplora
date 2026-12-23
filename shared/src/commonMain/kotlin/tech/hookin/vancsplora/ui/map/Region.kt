package tech.hookin.vancsplora.ui.map

import tech.hookin.vancsplora.data.Once
import tech.hookin.vancsplora.model.Api
import tech.hookin.vancsplora.model.GeoPoint
import tech.hookin.vancsplora.model.RegionOutline
import tech.hookin.vancsplora.resources.Res
import kotlin.math.max
import kotlin.math.min

/** Land and lakes from Tofino to Manning Park, from OpenStreetMap. Shipped with the app, so maps work offline. */
val Region = Once { Api.json.decodeFromString(RegionOutline.serializer(), Res.readBytes("files/maps/region.json").decodeToString()) }

/** A box on the map, in degrees. */
data class GeoBounds(val west: Double, val south: Double, val east: Double, val north: Double) {
    val centre get() = GeoPoint((south + north) / 2, (west + east) / 2)

    /** Grown on every side by [km], so routes and pins are not drawn against the edge. */
    fun padded(km: Double): GeoBounds {
        val dLat = km / 111.0
        val dLon = km / (111.0 * kotlin.math.cos(centre.lat * kotlin.math.PI / 180))
        return GeoBounds(west - dLon, south - dLat, east + dLon, north + dLat)
    }

    /** With the top [share] of the map left free, for a title. */
    fun belowTitle(share: Float) = copy(north = north + (north - south) * share / (1 - share))

    /** Wholly inside the city we ship streets for. A map that reaches past it would show roads that stop halfway. */
    val isTown get() = west >= -123.35 && east <= -122.4 && south >= 48.95 && north <= 49.45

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
