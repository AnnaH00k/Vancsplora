package tech.hookin.vancsplora.model

import kotlinx.serialization.Serializable

/** Places someone keeps together. The places are kept whole, so a list works without the internet. */
@Serializable
data class PlaceList(val id: String, val name: String, val places: List<Place> = emptyList()) {
    operator fun contains(place: Place): Boolean = places.any { it.id == place.id }

    companion object {
        /** Always there, and named by the app in its own words. */
        const val FAVOURITES = "favourites"
        const val MAX_NAME = 40
    }
}

/** All lists, with the favourites first even when nothing is in them yet. */
fun List<PlaceList>.complete(): List<PlaceList> =
    (find { it.id == PlaceList.FAVOURITES } ?: PlaceList(PlaceList.FAVOURITES, "")).let { first -> listOf(first) + filter { it.id != first.id } }

/** Puts [place] on the list, or takes it off. */
fun List<PlaceList>.toggled(list: String, place: Place): List<PlaceList> =
    complete().map { if (it.id != list) it else if (place in it) it.copy(places = it.places.filter { p -> p.id != place.id }) else it.copy(places = it.places + place) }

/** With a new, empty list at the end. The same when [name] is blank or taken. */
fun List<PlaceList>.added(id: String, name: String): List<PlaceList> {
    val clean = name.trim().take(PlaceList.MAX_NAME)
    return if (clean.isEmpty() || any { it.id == id || it.name.equals(clean, ignoreCase = true) }) this else complete() + PlaceList(id, clean)
}

/** Every list but the favourites can go. */
fun List<PlaceList>.removed(id: String): List<PlaceList> = if (id == PlaceList.FAVOURITES) this else filter { it.id != id }

/** Kept places take on what the map knows now, such as new opening hours. */
fun List<PlaceList>.updated(known: List<Place>): List<PlaceList> {
    val byId = known.associateBy { it.id }
    return map { list -> list.copy(places = list.places.map { byId[it.id] ?: it }) }
}
