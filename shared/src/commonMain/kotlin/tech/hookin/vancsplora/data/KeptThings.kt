package tech.hookin.vancsplora.data

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import tech.hookin.vancsplora.model.*

// How saved things are written for the server. The same thing has to look the same whoever writes it, or two phones
// would send each other the same change forever: sets are sorted, and what has its usual value is left out.

/** For what is only an id. */
internal val YES: JsonElement = JsonPrimitive(true)

private fun <T> json(type: KSerializer<T>, value: T) = Api.json.encodeToJsonElement(type, value)
private fun <T : Comparable<T>> Set<T>.inOrder(): Set<T> = sorted().toSet()
private fun SearchQuery.inOrder() = copy(areas = areas.inOrder(), activities = activities.inOrder())

internal fun DayPlan.asKept() = json(DayPlan.serializer(), copy(stops = stops.map { it.copy(activities = it.activities.inOrder()) }))
internal fun Done.asKept() = json(Done.serializer(), copy(stops = stops.map { it.copy(activities = it.activities.inOrder()) }))
internal fun Film.asKept() = json(Film.serializer(), this)
internal fun CityEvent.asKept() = json(CityEvent.serializer(), copy(topics = topics.inOrder(), months = months.inOrder()))
internal fun PlaceList.asKept() = json(PlaceList.serializer(), this)
/** Without what this phone has shown already. It differs from phone to phone, and nobody else needs to know. */
internal fun Wish.asKept() = json(Wish.serializer(), Wish(id, query.inOrder()))

/** The same search has the same id on every phone, so two phones never mean different things by one id. */
fun wishId(query: SearchQuery): String {
    // FNV-1a, 64 bits. Short, and the same on every platform.
    val text = json(SearchQuery.serializer(), query.inOrder()).toString().encodeToByteArray()
    return "wish-" + text.fold(0xcbf29ce484222325uL) { hash, byte -> (hash xor (byte.toULong() and 0xffuL)) * 0x100000001b3uL }.toString(16).padStart(16, '0')
}

/** What the server sent, written our way. Null when this version of the app cannot make sense of it. */
internal fun readKept(kind: KeptKind, id: String, value: JsonElement): JsonElement? = try {
    fun <T> read(type: KSerializer<T>) = Api.json.decodeFromJsonElement(type, value)
    when (kind) {
        // A comma separates them where they are stored.
        KeptKind.Trip, KeptKind.Idea -> YES.takeIf { id.isNotEmpty() && ',' !in id }
        KeptKind.Like -> YES.takeIf { Activity.entries.any { it.name == id } }
        KeptKind.Plan -> read(DayPlan.serializer()).takeIf { it.stops.isNotEmpty() && it.key == id }?.asKept()
        KeptKind.Done -> read(Done.serializer()).takeIf { it.stops.isNotEmpty() && it.id == id }?.asKept()
        KeptKind.List -> read(PlaceList.serializer()).takeIf { it.id == id }?.asKept()
        KeptKind.Wish -> read(Wish.serializer()).takeIf { it.id == id }?.asKept()
        KeptKind.Film -> read(Film.serializer()).takeIf { it.id == id && it.isSound }?.asKept()
        KeptKind.Event -> read(CityEvent.serializer()).takeIf { it.id == id }?.asKept()
    }
} catch (_: Exception) {
    null
}

/**
 * Whether nobody changed anything between [a] and [b]. Places on a list take on what the map knows on each phone, such
 * as new opening hours. That is not a change by anyone, and phones that know different things would never agree.
 */
internal fun sameKept(kind: KeptKind, a: JsonElement, b: JsonElement): Boolean = a == b || kind == KeptKind.List && try { gist(a) == gist(b) } catch (_: Exception) { false }

private fun gist(list: JsonElement) = list.jsonObject["name"] to list.jsonObject["places"]?.jsonArray?.map { it.jsonObject["id"] }

/** One thing that two sides had before they ever met. Nothing that only one of them knows gets lost. */
internal fun joinKept(kind: KeptKind, mine: JsonElement, theirs: JsonElement): JsonElement = when (kind) {
    KeptKind.List -> {
        val (a, b) = listOf(mine, theirs).map { Api.json.decodeFromJsonElement(PlaceList.serializer(), it) }
        b.copy(places = b.places + a.places.filter { it !in b }).asKept()
    }
    KeptKind.Done -> {
        val (a, b) = listOf(mine, theirs).map { Api.json.decodeFromJsonElement(Done.serializer(), it) }
        b.copy(stops = b.stops + a.stops.filter { stop -> b.stops.none { it.id == stop.id } }, cost = b.cost ?: a.cost, with = b.with.ifEmpty { a.with }).asKept()
    }
    else -> theirs
}
