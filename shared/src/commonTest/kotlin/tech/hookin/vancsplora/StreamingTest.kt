package tech.hookin.vancsplora

import kotlin.test.*
import kotlinx.datetime.LocalDate
import tech.hookin.vancsplora.data.isKnownFor
import tech.hookin.vancsplora.data.searchStreaming
import tech.hookin.vancsplora.data.servicesFor
import tech.hookin.vancsplora.data.wantsTitles
import tech.hookin.vancsplora.model.*

class StreamingTest {
    private val day = LocalDate(2026, 12, 20)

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

    private fun title(offers: Offers?) = Title("movie-1", TitleKind.Movie, "Cinderella", 2015, "https://example.org", offers)

    @Test
    fun theGuideShowsServicesThatHaveAFoundTitle() {
        val found = listOf(
            title(null),
            title(Offers(stream = listOf(Offer("Disney+"), Offer("Netflix")), rent = listOf(Offer("CBC Gem")))),
            title(Offers(stream = listOf(Offer("TSN", listOf("Amazon"))), free = listOf(Offer("Disney+")))),
        )
        assertEquals(listOf("Disney+"), servicesFor(services, "cinderella", found).map { it.name })
        // What fits the words comes first, and nothing twice.
        assertEquals(listOf("Crave", "Disney+"), servicesFor(services, "hbo", found).map { it.name })
        assertEquals(services, servicesFor(services, "", emptyList()))
    }

    @Test
    fun onlyWhatAServiceCarriesMakesItKnownForThat() {
        assertEquals(listOf("Crave"), services.filter { it.isKnownFor("hbo") }.map { it.name })
        assertEquals(listOf("Disney+"), services.filter { it.isKnownFor("disney") }.map { it.name })
        assertTrue(services.none { it.isKnownFor("cinderella") })
    }

    @Test
    fun oneLetterIsNotASearchYet() {
        assertFalse(wantsTitles(""))
        assertFalse(wantsTitles("a ."))
        assertTrue(wantsTitles("It"))
        assertTrue(wantsTitles("千と"))
    }

    @Test
    fun noOffersIsNotTheSameAsNotChecked() {
        assertTrue(Offers().none)
        assertFalse(Offers(ads = listOf(Offer("Tubi TV"))).none)
    }
}
