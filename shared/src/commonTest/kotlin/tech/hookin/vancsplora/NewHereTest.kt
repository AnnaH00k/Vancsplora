package tech.hookin.vancsplora

import kotlin.test.*
import kotlinx.datetime.LocalDate
import tech.hookin.vancsplora.data.searchStreaming
import tech.hookin.vancsplora.data.stepsByPhase
import tech.hookin.vancsplora.data.progressOf
import tech.hookin.vancsplora.data.stepNumbers
import tech.hookin.vancsplora.model.*

class NewHereTest {
    private val day = LocalDate(2026, 12, 20)

    private fun step(id: String, track: Track, phase: Phase) =
        Step(id, id, "", track, phase, listOf("Do it"), links = listOf(Link("Page", "https://example.org")), checked = day)

    private fun service(name: String, bestFor: String, vararg carries: String) =
        StreamingService(name, name, bestFor, carries.toList(), "", "", "https://example.org", day)

    private val services = listOf(
        service("Disney+", "Family films. Can be bundled with HBO shows", "Marvel", "Star Wars"),
        service("Crave", "Canadian series", "HBO", "House of the Dragon"),
        service("CBC Gem", "News", "Schitt’s Creek"),
        service("TSN", "Smart analysis", "Formula 1", "F1"),
    )

    private fun found(query: String) = searchStreaming(services, query).map { it.name }

    @Test
    fun stepsComeInPhaseOrderForOneTrackOnly() {
        val steps = listOf(
            step("late", Track.Everyone, Phase.Later),
            step("lab", Track.Grad, Phase.FirstWeek),
            step("first", Track.Everyone, Phase.BeforeYouFly),
            step("second", Track.Everyone, Phase.BeforeYouFly),
        )
        val groups = stepsByPhase(steps, Track.Everyone).map { (phase, group) -> phase to group.map { it.id } }
        assertEquals(listOf(Phase.BeforeYouFly to listOf("first", "second"), Phase.Later to listOf("late")), groups)
        assertTrue(stepsByPhase(steps, Track.Partner).isEmpty())
    }

    @Test
    fun anEmptySearchShowsEveryService() {
        assertEquals(services, searchStreaming(services, ""))
        assertEquals(services, searchStreaming(services, "   "))
    }

    @Test
    fun searchFindsShowsBrandsAndNames() {
        assertEquals(listOf("Crave"), found("house of the dragon"))
        assertEquals(listOf("Crave"), found("dragon HOUS"))
        assertEquals(listOf("TSN"), found("f1"))
        assertEquals(listOf("Disney+"), found("disney+"))
    }

    @Test
    fun aServiceThatCarriesTheBrandComesFirst() = assertEquals(listOf("Crave", "Disney+"), found("hbo"))

    @Test
    fun anyKindOfApostropheWorks() {
        listOf("Schitt's Creek", "Schitt’s Creek", "schitts").forEach { assertEquals(listOf("CBC Gem"), found(it)) }
    }

    @Test
    fun searchMatchesWordStartsOnly() = assertTrue(found("art").isEmpty())

    @Test
    fun numbersRunOnAcrossPhasesAndProgressCountsThisTrack() {
        val steps = listOf(
            step("a", Track.Everyone, Phase.FirstWeek),
            step("b", Track.Everyone, Phase.BeforeYouFly),
            step("c", Track.Everyone, Phase.Later),
            step("grad", Track.Grad, Phase.FirstWeek),
        )
        val phases = stepsByPhase(steps, Track.Everyone)
        assertEquals(mapOf("b" to 1, "a" to 2, "c" to 3), stepNumbers(phases))
        assertEquals(1 to 3, progressOf(phases.flatMap { it.second }, setOf("a", "grad")))
        assertEquals(0 to 0, progressOf(emptyList(), setOf("a")))
    }
}
