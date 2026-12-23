package tech.hookin.vancsplora.server

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.decodeFromStream
import tech.hookin.vancsplora.model.Api
import tech.hookin.vancsplora.model.Catalogue
import tech.hookin.vancsplora.model.Idea
import tech.hookin.vancsplora.model.Trip

/** The same files the app ships with, copied into the server when it is built. */
@OptIn(ExperimentalSerializationApi::class)
internal fun shippedCatalogue(): Catalogue {
    fun <T> read(file: String, type: KSerializer<T>): T =
        checkNotNull(Catalogue::class.java.getResourceAsStream("/content/$file.json")) { "$file.json is missing" }.buffered().use { Api.json.decodeFromStream(type, it) }
    return read("catalogue", Catalogue.serializer()).copy(ideas = read("ideas", ListSerializer(Idea.serializer())), trips = read("trips", ListSerializer(Trip.serializer())))
}
