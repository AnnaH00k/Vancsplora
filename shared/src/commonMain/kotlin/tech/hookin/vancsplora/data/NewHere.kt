package tech.hookin.vancsplora.data

import tech.hookin.vancsplora.model.Phase
import tech.hookin.vancsplora.model.Step
import tech.hookin.vancsplora.model.StreamingService
import tech.hookin.vancsplora.model.Track

/** One track's steps under their phase, in the order people meet them. Empty phases are left out. */
fun stepsByPhase(steps: List<Step>, track: Track): List<Pair<Phase, List<Step>>> {
    val groups = steps.filter { it.track == track }.groupBy { it.phase }
    return Phase.entries.mapNotNull { phase -> groups[phase]?.let { phase to it } }
}

/** How far along a list is: steps done, and steps in all. Ticks from other tracks do not count. */
fun progressOf(steps: List<Step>, done: Set<String>): Pair<Int, Int> = steps.count { it.id in done } to steps.size

/** Each step's place in its track's checklist, counting on from one phase to the next: 1, 2, 3. */
fun stepNumbers(phases: List<Pair<*, List<Step>>>): Map<String, Int> =
    phases.flatMap { it.second }.mapIndexed { i, step -> step.id to i + 1 }.toMap()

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
