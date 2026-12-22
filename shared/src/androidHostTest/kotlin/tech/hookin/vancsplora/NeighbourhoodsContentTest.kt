package tech.hookin.vancsplora

import java.io.File
import kotlin.test.*
import kotlinx.serialization.builtins.ListSerializer
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.screens.metroCities

/** The list a newcomer picks a home from, instead of typing an address. */
class NeighbourhoodsContentTest {
    private val hoods = Api.json.decodeFromString(
        ListSerializer(Neighbourhood.serializer()),
        File("src/commonMain/composeResources/files/content/en/neighbourhoods.json").readText(),
    )

    @Test
    fun idsAreUniqueAndNamesPlain() {
        assertEquals(hoods.size, hoods.map { it.id }.toSet().size)
        assertEquals(hoods.size, hoods.map { it.city to it.name }.toSet().size)
        assertTrue(hoods.size in 60..90, "${hoods.size} entries")
        for (h in hoods) {
            assertTrue(h.id.matches(Regex("[a-z0-9]+(-[a-z0-9]+)*")), h.id)
            assertTrue(h.name.isNotBlank() && h.name.trim() == h.name, h.id)
            assertTrue(h.city in metroCities, h.id)
        }
    }

    @Test
    fun pointsAreInsideTheirCity() {
        for (h in hoods) {
            assertTrue(MetroBounds.inMetro(h.point), h.id)
            assertEquals(true, MetroBounds.inCity(h.point, h.city), "${h.id} ${h.point}")
        }
    }

    @Test
    fun sortedByCityThenName() {
        assertEquals(hoods.sortedWith(compareBy({ it.city }, { it.name.lowercase() })), hoods)
    }

    @Test
    fun everyVancouverPlanningAreaIsThere() {
        assertEquals(22 + 2, hoods.count { it.city == "Vancouver" }, "22 local areas plus UBC and the Endowment Lands")
    }
}
