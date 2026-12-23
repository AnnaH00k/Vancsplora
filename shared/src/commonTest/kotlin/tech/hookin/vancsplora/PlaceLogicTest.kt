package tech.hookin.vancsplora

import kotlin.test.*
import kotlinx.datetime.LocalDateTime
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.screens.*
import tech.hookin.vancsplora.ui.map.GeoBounds

class PlaceLogicTest {
    private fun place(name: String, city: String = "Vancouver", id: String = name, kind: PlaceKind = PlaceKind.Pool, area: String? = null) =
        Place(id, name, kind, city = city, area = area, source = "test")

    private fun status(hours: String, at: String) = statusAt(OpeningHours.parse(hours), LocalDateTime.parse(at))

    @Test
    fun wordsMatchInAnyOrder() {
        val pool = place("Kitsilano Pool", area = "Kitsilano")
        assertTrue(pool.matches(""))
        assertTrue(pool.matches("kits"))
        assertTrue(pool.matches(" POOL  kits "))
        assertFalse(pool.matches("kits rink"))
        assertFalse(pool.matches("ool"))
        assertTrue(place("Hillcrest Aquatic Centre").matches("pool"))
    }

    @Test
    fun ourOwnNotesWinOverTheSamePlaceFromTheServer() {
        val merged = mergePlaces(
            listOf(place("Watermania", "Richmond")),
            listOf(place("WaterMania", "Richmond", "osm1"), place("Bike shop", id = "osm2"), place("Bike shop", id = "osm2"), place("Watermania", "Surrey", "osm3")),
        )
        assertEquals(listOf("Watermania", "osm2", "osm3"), merged.map { it.id })
    }

    @Test
    fun statusSaysWhenItChanges() {
        val hours = "Mo-Fr 09:00-18:00"
        assertEquals(PlaceStatus(true, LocalDateTime.parse("2027-01-11T18:00"), false), status(hours, "2027-01-11T10:00"))
        assertEquals(PlaceStatus(false, LocalDateTime.parse("2027-01-18T09:00"), false), status(hours, "2027-01-15T19:00"))
        assertNull(status("by appointment", "2027-01-11T10:00"))
        assertNull(statusAt(null, LocalDateTime.parse("2027-01-11T10:00")))
    }

    @Test
    fun holidaysAreFlagged() {
        assertTrue(status("Mo-Fr 09:00-18:00", "2027-02-15T10:00")!!.mayDiffer)
        assertFalse(status("Mo-Fr 09:00-18:00; PH off", "2027-02-15T10:00")!!.mayDiffer)
        // Closed now, and the next opening falls on Family Day.
        assertTrue(status("Mo-Fr 09:00-18:00", "2027-02-14T10:00")!!.mayDiffer)
        assertTrue(status("Mo-Fr 09:00-18:00; PH off", "2026-12-24T10:00")!!.mayDiffer)
        assertFalse(status("24/7", "2026-12-25T10:00")!!.mayDiffer)
    }

    @Test
    fun theServerIsOnlyAskedWhenItHelps() {
        assertFalse(wantsLive("", null))
        assertFalse(wantsLive("b", null))
        assertTrue(wantsLive("bi", null))
        assertTrue(wantsLive("", PlaceKind.Shop))
        assertFalse(wantsLive("", PlaceKind.Rink))
    }

    @Test
    fun onlyWebAddressesBecomeLinks() {
        assertEquals("https://shop.ca", webAddress("https://shop.ca"))
        assertEquals("https://www.shop.ca/a", webAddress(" www.shop.ca/a "))
        for (bad in listOf(null, "", "javascript:alert(1)", "shop", "http shop.ca", "mailto:a@shop.ca", "intent://shop.ca")) assertNull(webAddress(bad), bad)
    }

    @Test
    fun directionsOpenTheRightMaps() {
        val at = GeoPoint(49.28, -123.12)
        assertEquals("https://maps.apple.com/?daddr=49.28,-123.12", directionsTo(at, apple = true))
        assertEquals("https://www.google.com/maps/dir/?api=1&destination=49.28,-123.12", directionsTo(at, apple = false))
    }

    @Test
    fun phoneNumbersCanBeDialled() {
        assertEquals("604-718-5831" to "tel:+16047185831", phoneNumber("604-718-5831"))
        assertEquals("+1 604 555 0100" to "tel:+16045550100", phoneNumber("+1 604 555 0100; +1 604 555 0199"))
        assertEquals("tel:+16045550100", phoneNumber("604-555-0100 ext 22")?.second)
        for (bad in listOf(null, "", "call us", "12")) assertNull(phoneNumber(bad), bad)
    }

    private fun at(name: String, lat: Double?, lon: Double?) = Place(name, name, PlaceKind.Shop, city = "Vancouver", lat = lat, lon = lon, source = "test")

    @Test
    fun nearestComesFirstAndUnknownPlacesLast() {
        val kits = GeoPoint(49.2684, -123.1683)
        val sorted = nearestFirst(
            listOf(
                at("no point", null, null),
                at("downtown", 49.2856, -123.1115),
                at("kits pool", 49.2730, -123.1530),
                at("half a point", 49.27, null),
                at("ubc", 49.2606, -123.2460),
            ),
            kits,
        )
        assertEquals(listOf("kits pool", "downtown", "ubc", "no point", "half a point"), sorted.map { it.first.id })
        assertEquals(1.1, sorted[0].second!!, 0.15)
        assertNull(sorted[3].second)
    }

    @Test
    fun distancesReadLikeATimetable() {
        assertEquals("0.1", kmFigure(0.0))
        assertEquals("0.1", kmFigure(0.04))
        assertEquals("0.8", kmFigure(0.84))
        assertEquals("2.0", kmFigure(1.96))
        assertEquals("9.9", kmFigure(9.94))
        assertEquals("10", kmFigure(9.96))
        assertEquals("23", kmFigure(23.4))
    }

    @Test
    fun walkingTimesStopWhereTheyStopHelping() {
        assertEquals(1, walkMinutesUpTo(0.01))
        assertEquals(10, walkMinutesUpTo(0.62))
        assertNull(walkMinutesUpTo(5.0))
    }

    @Test
    fun theRowSaysOpenUntilOrWhenItOpens() {
        val now = LocalDateTime.parse("2026-12-21T20:15")
        fun trail(hours: String) = trailOf(statusAt(OpeningHours.parse(hours), now), now)
        assertEquals(Trail.Open, trail("24/7"))
        assertEquals(Trail.Until(kotlinx.datetime.LocalTime(21, 0), soon = true), trail("Mo-Su 09:00-21:00"))
        assertEquals(Trail.Until(kotlinx.datetime.LocalTime(23, 0), soon = false), trail("Mo-Su 09:00-23:00"))
        assertEquals(Trail.Opens(kotlinx.datetime.LocalTime(21, 30)), trail("Mo-Su 21:30-23:00"))
        assertEquals(Trail.Closed, trail("Mo-Su 09:00-18:00"))
        assertNull(trailOf(null, now))
    }

    @Test
    fun theMapStaysInMetroVancouver() {
        val far = MapView(GeoPoint(50.5, -125.0), 300.0).clamped()
        val m = GeoBounds.METRO
        assertTrue(far.centre.lat in m.south..m.north && far.centre.lon in m.west..m.east)
        assertEquals(MapView.MAX_KM, far.radiusKm)
        assertEquals(MapView.MIN_KM, MapView(Geo.DOWNTOWN, 2.0).zoomedAround(Geo.DOWNTOWN, 100.0).radiusKm)
    }

    @Test
    fun zoomingKeepsThePointUnderTheFinger() {
        val view = MapView(GeoPoint(49.26, -123.14), 4.0)
        val finger = GeoPoint(49.27, -123.10)
        val closer = view.zoomedAround(finger, 2.0)
        assertEquals(2.0, closer.radiusKm, 1e-9)
        // The finger sat at a fixed fraction of the way from the centre to the edge; it still does.
        assertEquals((finger.lat - view.centre.lat) / 2, finger.lat - closer.centre.lat, 1e-9)
        assertEquals((finger.lon - view.centre.lon) / 2, finger.lon - closer.centre.lon, 1e-9)
    }
}
