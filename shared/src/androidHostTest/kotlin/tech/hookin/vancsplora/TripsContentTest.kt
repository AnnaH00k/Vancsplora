package tech.hookin.vancsplora

import java.io.File
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.*
import kotlinx.serialization.builtins.ListSerializer
import tech.hookin.vancsplora.model.*

/** Reads the shipped trips.json from disk, so a typing mistake fails the build and not the app. */
class TripsContentTest {
    private val path = "src/commonMain/composeResources/files/content/en/trips.json"

    /** Gradle runs from the module folder and the IDE may run from the project folder, so both are searched upwards. */
    private val file: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .flatMap { sequenceOf(File(it, path), File(it, "shared/$path")) }
        .first { it.isFile }

    private val trips: List<Trip> by lazy { Api.json.decodeFromString(ListSerializer(Trip.serializer()), file.readText()) }

    @Test
    fun idsAreUniqueAndSafeInAnAddress() {
        assertEquals(trips.size, trips.map { it.id }.toSet().size)
        trips.forEach { assertTrue(Regex("[a-z0-9]+(-[a-z0-9]+)*").matches(it.id), it.id) }
    }

    @Test
    fun everyTripIsComplete() = trips.forEach { trip ->
        assertTrue(trip.travelMinutes > 0, trip.id)
        assertTrue(trip.travelSteps.isNotEmpty(), trip.id)
        assertTrue(trip.highlights.size in 3..5, trip.id)
        assertTrue(trip.seasons.isNotEmpty(), trip.id)
        assertEquals(trip.nights == 0, TripTag.DayTrip in trip.tags, trip.id)
    }

    @Test
    fun linksUseHttps() = trips.forEach { trip ->
        assertTrue(trip.links.isNotEmpty(), trip.id)
        trip.links.forEach {
            assertTrue(it.url.startsWith("https://"), it.url)
            assertTrue(it.label.isNotBlank(), it.url)
        }
    }

    @Test
    fun surfTripsHaveSurfInfoForTheServerSpots() {
        trips.forEach { assertEquals(TripTag.Surf in it.tags, it.surf != null, it.id) }
        val surf = trips.mapNotNull { it.surf }
        surf.forEach { s -> listOf(s.level, s.bestMonths, s.gear, s.lessons, s.safety).forEach { assertTrue(it.isNotBlank(), s.spotId) } }
        assertEquals(setOf("tofino", "ucluelet", "jordan-river", "sombrio"), surf.map { it.spotId }.toSet())
    }

    @Test
    fun everyTripHasAMapAndAPrice() = trips.forEach { trip ->
        assertNotNull(trip.point, trip.id)
        assertTrue(trip.legs.isNotEmpty(), trip.id)
        val price = assertNotNull(trip.price, trip.id)
        assertTrue(price.lines.isNotEmpty(), trip.id)
        price.lines.forEach { assertTrue(it.low in 0..it.high, "${trip.id}: ${it.label}") }
        assertTrue(price.low <= price.high, trip.id)
    }

    /** Joined-up legs, so the route animation never jumps across the map. */
    @Test
    fun legsRunFromDowntownToThePoint() = trips.forEach { trip ->
        val point = trip.point ?: return@forEach
        val legs = trip.legs
        legs.forEach { leg ->
            assertTrue(leg.path.size in 2..40, "${trip.id}: ${leg.label} has ${leg.path.size} points")
            assertTrue(leg.minutes > 0, "${trip.id}: ${leg.label}")
            assertTrue(leg.label.isNotBlank(), trip.id)
        }
        assertTrue(km(Geo.DOWNTOWN, legs.first().path.first()) < 1.0, "${trip.id} starts away from downtown")
        legs.zipWithNext().forEach { (a, b) ->
            assertTrue(km(a.path.last(), b.path.first()) < 1.0, "${trip.id}: gap between ${a.label} and ${b.label}")
        }
        assertTrue(km(legs.last().path.last(), point) < 5.0, "${trip.id} ends away from its point")
        val total = legs.sumOf { it.minutes }
        assertTrue(total in (trip.travelMinutes * 0.85).toInt()..(trip.travelMinutes * 1.15).toInt(), "${trip.id}: legs add up to $total minutes")
    }

    /** Southwest BC. Manning Park reaches about 120.7 west, so the east edge is a little past 121. */
    @Test
    fun pointsAreInSouthwestBc() = trips.forEach { trip ->
        (listOfNotNull(trip.point) + trip.legs.flatMap { it.path }).forEach {
            assertTrue(it.lon in -128.0..-120.5 && it.lat in 48.0..51.0, "${trip.id}: $it")
        }
    }

    @Test
    fun ferriesHaveARealCrossing() = trips.flatMap { it.legs }.filter { it.mode == TravelMode.Ferry }.forEach {
        assertTrue(it.path.size >= 2, it.label)
    }

    /** Budget follows the middle of the estimate: under about $100 is Low, up to about $300 Medium. */
    @Test
    fun budgetMatchesThePrice() = trips.forEach { trip ->
        val price = trip.price ?: return@forEach
        val mid = (price.low + price.high) / 2
        val expected = when {
            mid < 100 -> Budget.Low
            mid <= 300 -> Budget.Medium
            else -> Budget.High
        }
        // A lift ticket changes price by the day, so it is left out of the estimate; the budget still counts it.
        val liftLeftOut = price.note?.contains("Lift tickets", ignoreCase = true) == true
        if (liftLeftOut) assertTrue(trip.budget >= expected, "${trip.id}: budget below the estimate")
        else assertEquals(expected, trip.budget, "${trip.id}: $${price.low} to $${price.high}")
    }

    private fun km(a: GeoPoint, b: GeoPoint): Double {
        val r = 6371.0
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val h = sin(dLat / 2).pow(2) + cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLon / 2).pow(2)
        return 2 * r * asin(sqrt(h))
    }

    /** The app font has no other letters, and the web version has no fallback font. */
    @Test
    fun textOnlyUsesLettersTheFontHas() {
        val odd = file.readText().filter { it.code > 0xFF }.toSet()
        assertTrue(odd.isEmpty(), "Not in the font: $odd")
    }
}
