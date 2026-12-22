package tech.hookin.vancsplora

import kotlin.test.*
import kotlinx.datetime.LocalDate
import tech.hookin.vancsplora.data.searchStreaming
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
}
