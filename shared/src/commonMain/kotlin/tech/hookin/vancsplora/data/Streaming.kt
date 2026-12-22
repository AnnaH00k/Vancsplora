package tech.hookin.vancsplora.data

import tech.hookin.vancsplora.model.StreamingService

/**
 * Services that answer "What do you want to watch?". Every word typed must start a word in the
 * service's name, purpose or catalogue, so "dragon hous" finds a show and "art" does not find "Smart".
 * Services with the words in their name or catalogue come before those that only mention them.
 */
fun searchStreaming(services: List<StreamingService>, query: String): List<StreamingService> {
    val typed = words(query)
    if (typed.isEmpty()) return services
    fun matches(text: String): Boolean = words(text).let { found -> typed.all { t -> found.any { it.startsWith(t) } } }
    return services
        .filter { s -> matches("${s.name} ${s.bestFor} ${s.carries.joinToString(" ")}") }
        .sortedByDescending { s -> matches(s.name) || s.carries.any(::matches) }
}

/** Apostrophes are dropped, so "Schitts", "Schitt's" and "Schitt’s" are the same word. */
private fun words(text: String): List<String> =
    text.lowercase().replace(apostrophes, "").split(separators).filter { it.isNotEmpty() }

private val apostrophes = Regex("['’‘`]")
private val separators = Regex("[\\s.,:;()/&+\\-?]+")
