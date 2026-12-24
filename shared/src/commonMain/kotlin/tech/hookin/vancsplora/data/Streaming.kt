package tech.hookin.vancsplora.data

import tech.hookin.vancsplora.model.Api
import tech.hookin.vancsplora.model.StreamingService
import tech.hookin.vancsplora.model.Title

/**
 * Services that answer "What do you want to watch?". Every word typed must start a word in the
 * service's name, purpose or catalogue, so "dragon hous" finds a show and "art" does not find "Smart".
 * Services with the words in their name or catalogue come before those that only mention them.
 */
fun searchStreaming(services: List<StreamingService>, query: String): List<StreamingService> {
    if (words(query).isEmpty()) return services
    return services
        .filter { s -> matches("${s.name} ${s.bestFor} ${s.carries.joinToString(" ")}", query) }
        .sortedByDescending { it.isKnownFor(query) }
}

/** Whether the words are its name or something it carries: Crave for "HBO". That answers more than titles with "HBO" in them. */
fun StreamingService.isKnownFor(query: String): Boolean = matches(name, query) || carries.any { matches(it, query) }

private fun matches(text: String, query: String): Boolean {
    val found = words(text)
    return words(query).all { typed -> found.any { it.startsWith(typed) } }
}

/** Whether [query] is long enough to look for movies and series by that name. */
fun wantsTitles(query: String): Boolean = query.count { it.isLetterOrDigit() } >= Api.MIN_TITLE

/**
 * What our guide knows for a search: services that fit the words, then those that have one of the [found] titles, so
 * that the price stands on the same page. Renting and buying need no subscription, so shops do not count.
 */
fun servicesFor(services: List<StreamingService>, query: String, found: List<Title>): List<StreamingService> {
    val named = found.mapNotNull { it.offers }.flatMap { it.stream + it.free + it.ads }.filter { it.through.isEmpty() }.map { it.name }.distinct()
    return (searchStreaming(services, query) + named.mapNotNull { name -> services.find { it.name.equals(name, ignoreCase = true) } }).distinctBy { it.id }
}

/** Apostrophes are dropped, so "Schitts", "Schitt's" and "Schitt’s" are the same word. */
private fun words(text: String): List<String> =
    text.lowercase().replace(apostrophes, "").split(separators).filter { it.isNotEmpty() }

private val apostrophes = Regex("['’‘`]")
private val separators = Regex("[\\s.,:;()/&+\\-?]+")
