package tech.hookin.vancsplora.server

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.time.Instant
import tech.hookin.vancsplora.model.GeoPoint
import tech.hookin.vancsplora.model.Place
import tech.hookin.vancsplora.model.PlaceKind
import tech.hookin.vancsplora.model.PlacePage

/**
 * All places, ready to search. Every search looks at every place, which takes a few milliseconds for 40,000
 * and needs no extra memory for an index.
 */
class PlaceIndex(places: List<Place>) {
    /** [name] and [rest] start with a space, so " tea" finds the start of a word. */
    private class Entry(val place: Place, val name: String, val rest: String, val city: String)

    private val entries: List<Entry> = places
        .map { Entry(it, " " + plain(it.name), " " + plain(words(it)), plain(it.city)) }
        .sortedWith(compareBy({ it.name }, { it.place.id }))

    /**
     * Every word of [q] has to match. Best matches first, then by name, then by id, so pages never overlap.
     * With [near], nearest first instead, and places without a point last.
     */
    fun search(
        q: String, kind: PlaceKind?, city: String?, offset: Int, limit: Int, updated: Instant? = null, near: GeoPoint? = null,
    ): PlacePage {
        val wanted = plain(q)
        // Only punctuation is a search for nothing we have, not a search for everything.
        if (wanted.isEmpty() && q.isNotBlank()) return PlacePage(0, emptyList(), updated)
        val words = wanted.split(' ').filter { it.isNotEmpty() }
        val place = city?.let(::plain)
        val found = Array(RANKS) { mutableListOf<Place>() }
        for (entry in entries) {
            if (kind != null && entry.place.kind != kind) continue
            if (place != null && entry.city != place) continue
            val rank = if (words.isEmpty()) 0 else rank(entry, wanted, words)
            if (rank >= 0) found[rank] += entry.place
        }
        val all = found.asSequence().flatten()
        // A stable sort, so equal distances keep the order above and pages still never overlap.
        val ordered = if (near == null) all else all.sortedBy { place -> distance(near, place) }
        return PlacePage(found.sumOf { it.size }, ordered.drop(offset).take(limit).toList(), updated)
    }

    private fun rank(entry: Entry, wanted: String, words: List<String>): Int = when {
        entry.name.length == wanted.length + 1 && entry.name.endsWith(wanted) -> 0
        entry.name.startsWith(" $wanted") -> 1
        words.all { " $it" in entry.name } -> 2
        words.all { it in entry.name } -> 3
        words.all { " $it" in entry.rest || " $it" in entry.name } -> 4
        else -> -1
    }

    private companion object {
        const val RANKS = 5
        const val EARTH_KM = 6371.0

        /** Haversine, in kilometres. */
        fun distance(from: GeoPoint, place: Place): Double {
            val lat = place.lat ?: return Double.MAX_VALUE
            val lon = place.lon ?: return Double.MAX_VALUE
            val a = sin(Math.toRadians(lat - from.lat) / 2).pow(2) +
                cos(Math.toRadians(from.lat)) * cos(Math.toRadians(lat)) * sin(Math.toRadians(lon - from.lon) / 2).pow(2)
            return 2 * EARTH_KM * asin(sqrt(a))
        }

        fun words(place: Place): String =
            listOfNotNull(place.category, SYNONYMS[place.category], place.area, place.city, place.address).joinToString(" ")

        /** Other words people type for a category. */
        val SYNONYMS = mapOf(
            "Supermarket" to "grocery groceries food store", "Corner store" to "convenience grocery", "Grocery store" to "groceries supermarket",
            "Fruit and vegetable shop" to "produce grocery greengrocer", "Pharmacy" to "drugstore chemist medicine",
            "Drugstore" to "pharmacy chemist", "Bicycle shop" to "bike cycling", "Mobile phone shop" to "cell phone sim",
            "Liquor store" to "alcohol beer wine", "Thrift store" to "second hand charity used clothes", "Second-hand shop" to "thrift used",
            "Hairdresser" to "barber haircut salon", "Hardware and building store" to "diy tools", "Hardware store" to "diy tools",
            "Laundry" to "laundromat", "Takeaway" to "fast food takeout", "Café" to "coffee", "Coffee shop" to "cafe",
            "Swimming pool" to "swim aquatic", "Ice rink" to "skating arena hockey", "Outdoor equipment shop" to "camping hiking gear",
            "Sports shop" to "sporting goods gear", "Optician" to "glasses eyewear", "Dollar store" to "discount variety",
            "Bookshop" to "bookstore books", "Clothing shop" to "clothes fashion", "Mattress shop" to "bed", "Shopping centre" to "mall",
        )
    }
}
