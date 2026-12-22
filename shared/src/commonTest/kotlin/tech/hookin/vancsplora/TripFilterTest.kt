package tech.hookin.vancsplora

import kotlin.test.*
import kotlinx.datetime.LocalDate
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.screens.*

class TripFilterTest {
    private fun trip(
        id: String,
        minutes: Int = 60,
        nights: Int = 0,
        tags: Set<TripTag> = emptySet(),
        seasons: Set<Season> = Season.entries.toSet(),
        high: Int? = 40,
        forTwo: Boolean = false,
    ) = Trip(
        id, id, "", "", minutes, "", emptyList(), nights, tags, seasons, Budget.Low, emptyList(),
        links = emptyList(), checked = LocalDate(2026, 12, 20),
        price = high?.let { PriceEstimate(listOf(PriceLine("All of it", it / 2, it)), forTwo, checked = LocalDate(2026, 12, 21)) },
    )

    private val trips = listOf(
        trip("lakes", 190, 1, setOf(TripTag.Hiking), setOf(Season.Summer), high = 140),
        trip("bridge", 65, 0, setOf(TripTag.CarFree, TripTag.Hiking), high = 50),
        trip("surf", 390, 2, setOf(TripTag.CarFree, TripTag.Surf), high = 600),
        trip("slopes", 120, 1, setOf(TripTag.Snow), setOf(Season.Winter), high = 280, forTwo = true),
    )

    private fun ids(filter: TripFilter, saved: Set<String> = emptySet(), now: Season = Season.Winter) = trips.pick(filter, saved, now).map { it.id }

    @Test
    fun seasonalTripsComeFirstThenTheNearest() {
        assertEquals(listOf("bridge", "slopes", "surf", "lakes"), ids(TripFilter()))
        assertEquals(listOf("bridge", "lakes", "surf", "slopes"), ids(TripFilter(), now = Season.Summer))
    }

    @Test
    fun allChosenTagsMustMatch() {
        assertEquals(listOf("bridge", "surf"), ids(TripFilter(tags = setOf(TripTag.CarFree))))
        assertEquals(listOf("bridge"), ids(TripFilter(tags = setOf(TripTag.CarFree, TripTag.Hiking))))
    }

    @Test
    fun eachLimitIncludesItsEdge() {
        assertEquals(listOf("bridge", "slopes"), ids(TripFilter(maxMinutes = 120)))
        assertEquals(listOf("surf"), ids(TripFilter(nights = Nights.TwoOrMore)))
        assertEquals(listOf("slopes", "lakes"), ids(TripFilter(nights = Nights.One)))
        assertEquals(listOf("bridge", "surf", "lakes"), ids(TripFilter(season = Season.Summer)))
    }

    @Test
    fun savedOnlyShowsSavedTrips() {
        assertEquals(listOf("surf"), ids(TripFilter(savedOnly = true), setOf("surf", "gone")))
        assertEquals(emptyList(), ids(TripFilter(savedOnly = true)))
    }

    @Test
    fun hiddenCountIgnoresFiltersAlreadyOnScreen() {
        assertEquals(0, TripFilter(tags = setOf(TripTag.Surf), nights = Nights.None, savedOnly = true).hiddenCount)
        assertEquals(4, TripFilter(setOf(TripTag.Beach), Season.Winter, Nights.One, maxMinutes = 120, maxPrice = 50).hiddenCount)
        assertFalse(TripFilter().toggle(TripTag.Surf).toggle(TripTag.Surf).isActive)
    }

    @Test
    fun everyTagCanBeFilteredSomewhere() {
        assertEquals(TripTag.entries.toSet() - TripTag.DayTrip, (TripFilter.QUICK_TAGS + TripFilter.MORE_TAGS).toSet())
    }

    @Test
    fun filtersSurviveBeingStored() {
        val full = TripFilter(setOf(TripTag.Surf, TripTag.Beach), Season.Autumn, Nights.TwoOrMore, 300, 150, true)
        assertEquals(full, TripFilter.fromStrings(full.toStrings()))
        assertEquals(TripFilter(), TripFilter.fromStrings(TripFilter().toStrings()))
    }

    @Test
    fun seasonsFollowTheMonth() {
        assertEquals(Season.Winter, seasonOf(LocalDate(2026, 12, 20)))
        assertEquals(Season.Winter, seasonOf(LocalDate(2027, 2, 28)))
        assertEquals(Season.Spring, seasonOf(LocalDate(2027, 3, 1)))
        assertEquals(Season.Summer, seasonOf(LocalDate(2027, 8, 31)))
        assertEquals(Season.Autumn, seasonOf(LocalDate(2027, 9, 1)))
    }

    @Test
    fun numbersReadNaturally() {
        assertEquals("1.5", hoursText(halfHours(100)))
        assertEquals("3", hoursText(halfHours(190)))
        assertEquals("6.5", hoursText(halfHours(390)))
        assertEquals("1.3", oneDecimal(1.26))
        assertEquals("2", oneDecimal(1.98))
        assertEquals("-0.5", oneDecimal(-0.5))
    }

    @Test
    fun priceCapsCompareTheHighEndPerPerson() {
        assertEquals(listOf("bridge"), ids(TripFilter(maxPrice = 50)))
        // 280 for two is 140 each, under 150.
        assertEquals(listOf("bridge", "slopes", "lakes"), ids(TripFilter(maxPrice = 150)))
        assertFalse(trip("unknown", high = null).fitsPrice(150))
        assertTrue(trip("unknown", high = null).fitsPrice(null))
    }

    @Test
    fun pricesReadAsRanges() {
        assertEquals("60–80", priceFigures(60, 80))
        assertEquals("13", priceFigures(13, 13))
        assertEquals(140.0, PriceEstimate(listOf(PriceLine("Cabin", 200, 280)), forTwo = true, checked = LocalDate(2026, 12, 21)).perPersonHigh())
    }

    @Test
    fun travelTimeAddsTheRideDowntown() {
        assertNull(minutesToDowntown(Geo.DOWNTOWN))
        assertNull(minutesToDowntown(GeoPoint(49.2830, -123.1150)))
        // UBC is about 10 km from Waterfront: 24 minutes at 25 km/h, rounded to 25.
        val ubc = GeoPoint(49.2606, -123.2460)
        assertEquals(25, minutesToDowntown(ubc))
        assertEquals(65 + 25, trips[1].minutesFrom(ubc))
        assertEquals(65, trips[1].minutesFrom(Geo.DOWNTOWN))
        assertEquals(listOf("bridge"), trips.pick(TripFilter(maxMinutes = 90), emptySet(), Season.Winter, ubc).map { it.id })
        assertEquals(emptyList(), trips.pick(TripFilter(maxMinutes = 60), emptySet(), Season.Winter, ubc).map { it.id })
    }

    @Test
    fun legsDecideTheTimeWhenThereAreAny() {
        val legs = listOf(
            Leg(TravelMode.Bus, "Bus", 50, listOf(Geo.DOWNTOWN, Geo.DOWNTOWN)),
            Leg(TravelMode.Ferry, "Ferry", 40, listOf(Geo.DOWNTOWN, Geo.DOWNTOWN)),
        )
        assertEquals(90, trip("x", 100).copy(legs = legs).legMinutes())
        assertEquals(100, trip("x", 100).legMinutes())
        assertEquals(1 to 40, hoursAndMinutes(100))
        assertEquals(0 to 55, hoursAndMinutes(55))
    }

    @Test
    fun overviewStaysInsideTheDrawnRegionAndKeepsTheShape() {
        val far = listOf(GeoPoint(49.15, -125.90), GeoPoint(49.06, -120.79), Geo.DOWNTOWN)
        for (aspect in listOf(1.5f, 2.1f, 0.8f)) {
            val b = overviewBounds(far, aspect)
            assertTrue(b.west >= DRAWN.west - 1e-9 && b.east <= DRAWN.east + 1e-9, "$aspect")
            assertTrue(b.south >= DRAWN.south - 1e-9 && b.north <= DRAWN.north + 1e-9, "$aspect")
            val squeeze = kotlin.math.cos(DRAWN.centre.lat * kotlin.math.PI / 180)
            assertEquals(aspect.toDouble(), (b.east - b.west) * squeeze / (b.north - b.south), 0.01)
        }
        // Close trips get a close map.
        val near = overviewBounds(listOf(Geo.DOWNTOWN, GeoPoint(49.38, -123.33)), 1.5f)
        assertTrue(near.east - near.west < 1.0)
    }
}
