package tech.hookin.vancsplora

import tech.hookin.vancsplora.model.GeoPoint

/** Rough boxes for checking map data. Generous on purpose: they catch a swapped sign or a wrong city, not metres. */
object MetroBounds {
    private class Box(val south: Double, val north: Double, val west: Double, val east: Double) {
        operator fun contains(p: GeoPoint) = p.lat in south..north && p.lon in west..east
    }

    private val metro = Box(48.9, 49.6, -123.4, -122.2)

    private val cities = mapOf(
        // UBC and the Endowment Lands are listed under Vancouver, as their postal address is.
        "Vancouver" to Box(49.19, 49.32, -123.27, -123.02),
        "Burnaby" to Box(49.18, 49.30, -123.03, -122.88),
        "Richmond" to Box(49.08, 49.21, -123.25, -122.95),
        "North Vancouver" to Box(49.29, 49.40, -123.15, -122.92),
        "West Vancouver" to Box(49.31, 49.42, -123.32, -123.10),
        "New Westminster" to Box(49.17, 49.24, -122.96, -122.87),
        "Surrey" to Box(49.00, 49.22, -122.92, -122.67),
        "Coquitlam" to Box(49.22, 49.36, -122.90, -122.70),
        "Port Coquitlam" to Box(49.23, 49.30, -122.80, -122.72),
        "Port Moody" to Box(49.26, 49.33, -122.89, -122.80),
        "Delta" to Box(49.00, 49.20, -123.12, -122.85),
        "Langley" to Box(49.00, 49.22, -122.70, -122.45),
        "White Rock" to Box(49.01, 49.04, -122.84, -122.75),
        "Maple Ridge" to Box(49.17, 49.32, -122.66, -122.40),
        "Pitt Meadows" to Box(49.18, 49.30, -122.72, -122.62),
    )

    fun inMetro(p: GeoPoint) = p in metro

    /** Null when we have no box for the city, so a new city fails loudly instead of passing. */
    fun inCity(p: GeoPoint, city: String): Boolean? = cities[city]?.contains(p)
}
