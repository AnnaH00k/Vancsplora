package tech.hookin.vancsplora

import androidx.compose.ui.geometry.Offset
import kotlin.test.*
import tech.hookin.vancsplora.model.Geo
import tech.hookin.vancsplora.model.GeoPoint
import tech.hookin.vancsplora.screens.DRAWN
import tech.hookin.vancsplora.screens.crewBounds
import tech.hookin.vancsplora.screens.roundKm
import tech.hookin.vancsplora.ui.map.together
import tech.hookin.vancsplora.ui.map.worldAround

class CrewMapTest {
    private val berlin = GeoPoint(52.52, 13.40)

    @Test
    fun peopleWhoLiveTogetherStandSideBySide() {
        val spots = listOf(Offset(10f, 10f), Offset(200f, 10f), Offset(10f, 10f), Offset(30f, 10f))
        assertEquals(listOf(listOf(0, 2, 3), listOf(1)), together(spots, 25f))
        assertEquals(emptyList(), together(emptyList(), 25f))
    }

    @Test
    fun theMapHoldsEveryoneAndStaysOnWhatIsDrawn() {
        val whistler = GeoPoint(50.116, -122.957)
        val tofino = GeoPoint(49.153, -125.907)
        for (aspect in listOf(0.7f, 1.4f, 3f)) for (points in listOf(emptyList(), listOf(Geo.DOWNTOWN), listOf(Geo.DOWNTOWN, whistler), listOf(tofino, whistler))) {
            val box = crewBounds(points, aspect)
            assertTrue(box.west >= DRAWN.west - 1e-6 && box.east <= DRAWN.east + 1e-6 && box.south >= DRAWN.south - 1e-6 && box.north <= DRAWN.north + 1e-6, "$box")
            if (aspect == 1.4f) points.forEach { assertTrue(it.lat in box.south..box.north && it.lon in box.west..box.east, "$it in $box") }
        }
        assertTrue(crewBounds(listOf(Geo.DOWNTOWN), 1.4f).isTown)
    }

    @Test
    fun theWorldIsAsSmallAsItCanBe() {
        val atlantic = worldAround(listOf(berlin))
        assertTrue(berlin.lon in atlantic.west..atlantic.east && Geo.DOWNTOWN.lon in atlantic.west..atlantic.east)
        val all = worldAround(listOf(berlin, GeoPoint(-33.9, 151.2)))
        assertEquals(-180.0 to 180.0, all.west to all.east)
    }

    @Test
    fun distancesAreRounded() {
        assertEquals(listOf(10, 100, 8_100), listOf(3.0, 98.0, 8_060.0).map(::roundKm))
    }
}
