package tech.hookin.vancsplora.data

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.resources.Res

/**
 * Content shipped inside the app, so it works offline.
 * It lives in composeResources/files/content/<language>; a translation is a second folder.
 */
object Bundled {
    private const val LANGUAGE = "en"
    val trips = content("trips", Trip.serializer())
    val events = content("events", CityEvent.serializer())
    val places = content("places", Place.serializer())
    val streaming = content("streaming", StreamingService.serializer())
    val neighbourhoods = content("neighbourhoods", Neighbourhood.serializer())

    private fun <T> content(file: String, item: KSerializer<T>) = Once {
        Api.json.decodeFromString(ListSerializer(item), Res.readBytes("files/content/$LANGUAGE/$file.json").decodeToString())
    }
}
