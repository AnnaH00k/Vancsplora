package tech.hookin.vancsplora.server

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.decodeFromStream
import tech.hookin.vancsplora.model.Api
import tech.hookin.vancsplora.model.Catalogue
import tech.hookin.vancsplora.model.CityEvent
import tech.hookin.vancsplora.model.Idea
import tech.hookin.vancsplora.model.Neighbourhood
import tech.hookin.vancsplora.model.Trip

private fun <T> read(file: String, type: KSerializer<T>): T =
    checkNotNull(Catalogue::class.java.getResourceAsStream("/content/$file.json")) { "$file.json is missing" }.buffered().use {
        @OptIn(ExperimentalSerializationApi::class)
        Api.json.decodeFromStream(type, it)
    }

/** The same files the app ships with, copied into the server when it is built. */
internal fun shippedCatalogue(): Catalogue =
    read("catalogue", Catalogue.serializer()).copy(ideas = read("ideas", ListSerializer(Idea.serializer())), trips = read("trips", ListSerializer(Trip.serializer())))

/** What the app knows without us. Never handed out, only needed to search the way the app does. */
internal fun shippedEvents(): List<CityEvent> = read("events", ListSerializer(CityEvent.serializer()))
internal fun shippedNeighbourhoods(): List<Neighbourhood> = read("neighbourhoods", ListSerializer(Neighbourhood.serializer()))
