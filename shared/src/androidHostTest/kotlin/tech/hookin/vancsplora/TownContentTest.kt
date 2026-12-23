package tech.hookin.vancsplora

import java.io.File
import kotlin.test.*
import tech.hookin.vancsplora.data.readPlaces
import tech.hookin.vancsplora.model.Geo
import tech.hookin.vancsplora.model.OpeningHours
import tech.hookin.vancsplora.screens.Listing
import tech.hookin.vancsplora.screens.MapKind
import tech.hookin.vancsplora.screens.point

/** Checks the shipped places of Metro Vancouver: small enough, all readable, and enough of what the map shows first. */
class TownContentTest {
    private val path = "src/commonMain/composeResources/files/maps/places.txt"
    private val file: File = generateSequence(File("").absoluteFile) { it.parentFile }.flatMap { sequenceOf(File(it, path), File(it, "shared/$path")) }.first { it.isFile }
    private val places = readPlaces(file.readText())

    @Test
    fun staysSmallEnoughToBundle() = assertTrue(file.length() < 3_000_000, "${file.length()} bytes")

    @Test
    fun everyLineIsAPlaceInTown() {
        assertEquals(file.readLines().size, places.size)
        assertEquals(places.size, places.map { it.id }.toSet().size)
        places.forEach { assertTrue(it.name.isNotBlank() && it.city.isNotBlank() && MetroBounds.inMetro(it.point!!), "$it") }
    }

    @Test
    fun theMapHasFoodAroundEveryCorner() {
        val near = places.filter { Geo.km(Geo.DOWNTOWN, it.point!!) < 3 }.groupBy(MapKind::of).mapValues { it.value.size }
        assertTrue(near.getValue(MapKind.Groceries) > 15 && near.getValue(MapKind.Restaurants) > 200, "$near")
        assertTrue(places.map(MapKind::of).toSet().containsAll(MapKind.entries.toSet()))
    }

    @Test
    fun mostHoursAreUnderstood() {
        val hours = places.mapNotNull { it.openingHours }
        assertTrue(hours.count { OpeningHours.parse(it) != null } > hours.size * 0.9)
        assertTrue(places.map(::Listing).count { it.matches(listOf("safeway")) } > 5)
    }
}
