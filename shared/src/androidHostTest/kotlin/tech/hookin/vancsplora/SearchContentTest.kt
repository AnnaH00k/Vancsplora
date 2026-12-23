package tech.hookin.vancsplora

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.serialization.builtins.ListSerializer
import tech.hookin.vancsplora.model.*

/** The search over the content we ship. */
class SearchContentTest {
    private val folder: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .flatMap { sequenceOf(File(it, PATH), File(it, "shared/$PATH")) }.first { it.isDirectory }
    private val ideas = Api.json.decodeFromString(ListSerializer(Idea.serializer()), File(folder, "ideas.json").readText())
    private val trips = Api.json.decodeFromString(ListSerializer(Trip.serializer()), File(folder, "trips.json").readText())
    private val today = LocalDate(2026, 12, 23)

    /** The question that started it. */
    @Test
    fun surfingForAHundredDollars() {
        val found = Search(ideas, trips, emptyList()).find(SearchQuery(maxPrice = 100, activities = setOf(Activity.Surf)), today)
        assertEquals(emptyList(), found.fits)
        val first = found.closest.first()
        assertEquals("sombrio-beach", first.id)
        assertEquals(138, first.over(100))
        assertTrue(found.closest.zipWithNext().all { (a, b) -> a.over(100) <= b.over(100) })
    }

    @Test
    fun everyAreaAndMostActivitiesFindSomething() {
        val search = Search(ideas, trips, emptyList())
        for (area in SearchArea.entries) assertTrue(search.find(SearchQuery(areas = setOf(area)), today).fits.isNotEmpty(), "$area")
        for (activity in Activity.entries) assertTrue(search.find(SearchQuery(activities = setOf(activity)), today).fits.isNotEmpty(), "$activity")
    }

    private companion object { const val PATH = "src/commonMain/composeResources/files/content/en" }
}
