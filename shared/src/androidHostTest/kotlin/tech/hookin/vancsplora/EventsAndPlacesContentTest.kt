package tech.hookin.vancsplora

import java.io.File
import kotlin.test.*
import kotlinx.serialization.builtins.ListSerializer
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.screens.*

/** Reads the shipped files themselves, so a typo in the content fails here and not in the app. */
class EventsAndPlacesContentTest {
    private fun read(name: String) = File("src/commonMain/composeResources/files/content/en/$name.json").readText()
    private val events = Api.json.decodeFromString(ListSerializer(CityEvent.serializer()), read("events"))
    private val places = Api.json.decodeFromString(ListSerializer(Place.serializer()), read("places"))

    @Test
    fun eventsAreComplete() {
        assertEquals(events.size, events.map { it.id }.toSet().size)
        assertEquals(Topic.entries.toSet(), events.flatMap { it.topics }.toSet())
        for (event in events) {
            assertNotNull(webAddress(event.url), event.id)
            assertNotNull(event.checked, event.id)
            assertTrue(event.isDated || event.whenText != null, event.id)
            assertTrue((event.start ?: event.end) == null || (event.start ?: event.end!!) <= (event.end ?: event.start!!), event.id)
        }
        // Merging with nothing must not drop any of our own.
        assertEquals(events, mergeEvents(events, emptyList()))
    }

    @Test
    fun placesAreComplete() {
        assertEquals(places.size, places.map { it.id }.toSet().size)
        assertEquals(places, mergePlaces(places, emptyList()))
        for (place in places) {
            assertNotNull(webAddress(place.url ?: place.scheduleUrl), place.id)
            assertTrue(place.city in metroCities, place.id)
            place.openingHours?.let { assertNotNull(OpeningHours.parse(it), "${place.id}: $it") }
            place.phone?.let { assertNotNull(phoneNumber(it), place.id) }
        }
    }

    @Test
    fun placesSitInsideTheirCity() {
        for (place in places) {
            val lat = assertNotNull(place.lat, place.id)
            val lon = assertNotNull(place.lon, place.id)
            val point = GeoPoint(lat, lon)
            assertTrue(MetroBounds.inMetro(point), place.id)
            assertEquals(true, MetroBounds.inCity(point, place.city), "${place.id} $point")
        }
    }
}
