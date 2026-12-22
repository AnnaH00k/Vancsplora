package tech.hookin.vancsplora

import kotlin.test.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.screens.*

class HomeLogicTest {
    private val day = LocalDate(2026, 12, 21)

    private fun trip(id: String, seasons: Set<Season>, nights: Int = 0, minutes: Int = 60, legs: List<Leg> = listOf(leg(TravelMode.Bus, "Bus to $id"))) = Trip(
        id, id, "", "", minutes, "", emptyList(), nights, emptySet(), seasons, Budget.Low, emptyList(), links = emptyList(),
        checked = day, legs = legs,
    )

    private fun leg(mode: TravelMode, label: String, from: GeoPoint = Geo.DOWNTOWN, to: GeoPoint = GeoPoint(49.3, -123.2)) =
        Leg(mode, label, 10, listOf(from, to))

    private fun place(id: String, lat: Double?, lon: Double?, hours: String?) =
        Place(id, id, PlaceKind.Pool, city = "Vancouver", lat = lat, lon = lon, openingHours = hours, source = "test")

    @Test
    fun seasonsFollowTheCalendar() {
        assertEquals(Season.Winter, seasonOf(day))
        assertEquals(Season.Winter, seasonOf(LocalDate(2027, 2, 28)))
        assertEquals(Season.Spring, seasonOf(LocalDate(2027, 3, 1)))
        assertEquals(Season.Autumn, seasonOf(LocalDate(2026, 11, 30)))
    }

    @Test
    fun weeklyTripIsInSeasonAndStableForTheWeek() {
        val trips = listOf(trip("surf", setOf(Season.Summer)), trip("snow", setOf(Season.Winter)), trip("cove", setOf(Season.Winter, Season.Summer)))
        val pick = weeklyTrip(trips, day)
        assertNotNull(pick)
        assertTrue(Season.Winter in pick.seasons)
        assertEquals(pick, weeklyTrip(trips.reversed(), day))
        assertNull(weeklyTrip(emptyList(), day))
        // Nothing in season: any trip beats none.
        assertNotNull(weeklyTrip(listOf(trip("surf", setOf(Season.Summer))), day))
    }

    @Test
    fun stopNamesComeFromTheLegLabel() {
        assertEquals("Horseshoe Bay", stopName("Bus 257 to Horseshoe Bay"))
        assertEquals("park", stopName("Walk to the park"))
        assertEquals("Langley Centre, then 562", stopName("Bus to Langley Centre, then 562"))
        assertNull(stopName("Drive Highway 99"))
    }

    @Test
    fun routeStopsNameTheFerryTerminalAndTheTrip() {
        val bay = GeoPoint(49.37, -123.27)
        val island = GeoPoint(49.38, -123.33)
        val t = trip("Bowen Island", setOf(Season.Winter), legs = listOf(
            leg(TravelMode.Bus, "Bus 257 to Horseshoe Bay", to = bay),
            leg(TravelMode.Ferry, "BC Ferries to Snug Cove", from = bay, to = island),
        ))
        assertEquals(listOf(bay to "Horseshoe Bay", island to "Bowen Island"), routeStops(t))
    }

    @Test
    fun pricesAndTimesReadShort() {
        assertEquals("25", priceRange(PriceEstimate(listOf(PriceLine("a", 12, 12), PriceLine("b", 13, 13)), checked = day)))
        assertEquals("19–20", priceRange(PriceEstimate(listOf(PriceLine("a", 6, 7), PriceLine("b", 13, 13)), checked = day)))
        assertEquals(null to "45", travelParts(45))
        assertEquals(1 to "05", travelParts(65))
        assertEquals(2 to "30", travelParts(150))
        assertEquals("0.8", kmFigure(0.84))
        assertEquals("2.0", kmFigure(1.97))
        assertEquals("10", kmFigure(9.96))
        assertEquals("23", kmFigure(23.4))
    }

    @Test
    fun nearestPlacesNeedHoursAndALocation() {
        val now = LocalDateTime(2026, 12, 21, 10, 0)
        val places = listOf(
            place("far", 49.30, -123.00, "Mo-Su 06:00-22:00"),
            place("near", 49.2857, -123.1116, "Mo-Su 06:00-22:00"),
            place("no-hours", 49.2856, -123.1115, null),
            place("no-place", null, null, "Mo-Su 06:00-22:00"),
            place("mid", 49.29, -123.12, "Mo-Su 12:00-14:00"),
        )
        val near = openNear(places, Geo.DOWNTOWN, now)
        assertEquals(listOf("near", "mid", "far"), near.map { it.place.id })
        assertTrue(near[0].status.open)
        assertFalse(near[1].status.open)
    }

    @Test
    fun closingSoonMeansWithinTheHour() {
        val hours = OpeningHours.parse("Mo-Su 06:00-22:00")
        val late = LocalDateTime(2026, 12, 21, 21, 15)
        assertTrue(closingSoon(statusAt(hours, late)!!, late))
        val early = LocalDateTime(2026, 12, 21, 19, 0)
        assertFalse(closingSoon(statusAt(hours, early)!!, early))
    }

    @Test
    fun neighbourhoodsFilterByNameOrCity() {
        val kits = Neighbourhood("k", "Kitsilano", "Vancouver", Geo.DOWNTOWN)
        val lonsdale = Neighbourhood("l", "Lower Lonsdale", "North Vancouver", Geo.DOWNTOWN)
        assertTrue(kits.matches("kits"))
        assertTrue(lonsdale.matches("north lon"))
        assertFalse(kits.matches("north"))
        assertEquals(listOf(kits, lonsdale), sortNeighbourhoods(listOf(lonsdale, kits)))
    }
}
