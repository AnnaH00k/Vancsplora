package tech.hookin.vancsplora.data

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.resources.Res

/**
 * Content shipped inside the app, so it works offline.
 * It lives in composeResources/files/content/<language>; a translation is a second folder.
 */
class Bundled<T> private constructor(private val file: String, item: KSerializer<T>) {
    private val serializer = ListSerializer(item)
    private var cached: List<T>? = null

    suspend fun load(): List<T> = cached
        ?: Api.json.decodeFromString(serializer, Res.readBytes("files/content/$LANGUAGE/$file.json").decodeToString()).also { cached = it }

    /** Null for the moment it takes to read the file the first time. */
    @Composable
    fun current(): List<T>? {
        val value by produceState(cached, this) { value = load() }
        return value
    }

    companion object {
        private const val LANGUAGE = "en"
        val trips = Bundled("trips", Trip.serializer())
        val events = Bundled("events", CityEvent.serializer())
        val places = Bundled("places", Place.serializer())
        val steps = Bundled("steps", Step.serializer())
        val streaming = Bundled("streaming", StreamingService.serializer())
        val neighbourhoods = Bundled("neighbourhoods", Neighbourhood.serializer())
    }
}
