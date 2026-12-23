package tech.hookin.vancsplora.data

import tech.hookin.vancsplora.model.Place
import tech.hookin.vancsplora.model.PlaceKind
import tech.hookin.vancsplora.resources.Res
import tech.hookin.vancsplora.screens.Listing
import tech.hookin.vancsplora.screens.mergePlaces

/**
 * Everything the map knows without a connection: our own notes on pools, rinks and libraries, and every shop and
 * restaurant of Metro Vancouver from OpenStreetMap. The second part is made by tools/places.py. Read when the map first
 * opens.
 */
internal val Town = Once { mergePlaces(Bundled.places.load(), readPlaces(Res.readBytes("files/maps/places.txt").decodeToString())).map(::Listing) }

/** One place per line, its fields between tabs. */
internal fun readPlaces(text: String): List<Place> {
    val kinds = PlaceKind.entries.associateBy { it.name }
    // The same few hundred words and hours come again and again.
    val seen = HashMap<String, String>()
    fun String.once() = if (isEmpty()) null else seen.getOrPut(this) { this }
    return text.lineSequence().filter { it.isNotEmpty() }.mapNotNull { line ->
        val f = line.split('\t')
        // A kind that only a newer version knows is no reason to lose the rest.
        val kind = kinds[f.getOrNull(2)] ?: return@mapNotNull null
        Place(
            id = "osm-${f[0]}", name = f[1], kind = kind, category = f[3].once(), address = f[4].ifEmpty { null }, city = f[5].once().orEmpty(),
            openingHours = f[6].once(), phone = f[7].ifEmpty { null }, url = f[8].once(), lat = f[9].toDouble(), lon = f[10].toDouble(), source = "OpenStreetMap",
        )
    }.toList()
}
