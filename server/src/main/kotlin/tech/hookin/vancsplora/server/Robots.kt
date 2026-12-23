package tech.hookin.vancsplora.server

/** What a site's robots.txt lets us read, by the rules of RFC 9309. */
class Robots private constructor(private val rules: List<Pair<String, Boolean>>) {
    /** The longest matching rule decides, and "allow" wins a tie. [path] includes the query. */
    fun allows(path: String): Boolean =
        rules.filter { (pattern, _) -> matches(pattern, path) }
            .maxWithOrNull(compareBy({ it.first.length }, { it.second }))?.second ?: true

    /** "*" stands for anything and "$" for the end. Written out by hand, so a nasty pattern cannot take forever. */
    private fun matches(pattern: String, path: String): Boolean {
        val anchored = pattern.endsWith('$')
        val parts = pattern.removeSuffix("$").split('*')
        if (!path.startsWith(parts.first())) return false
        var at = parts.first().length
        for (part in parts.drop(1).filter { it.isNotEmpty() }) {
            at = path.indexOf(part, at).takeIf { it >= 0 }?.plus(part.length) ?: return false
        }
        return !anchored || if (parts.size == 1) at == path.length else path.endsWith(parts.last())
    }

    companion object {
        val EVERYTHING = Robots(emptyList())
        const val AGENT = "vancsploraserver"

        fun parse(text: String): Robots {
            val groups = mutableListOf<Pair<MutableSet<String>, MutableList<Pair<String, Boolean>>>>()
            var naming = false
            text.lineSequence().take(5_000).forEach { line ->
                val (key, value) = line.substringBefore('#').split(':', limit = 2).takeIf { it.size == 2 }?.map { it.trim() } ?: return@forEach
                when (key.lowercase()) {
                    "user-agent" -> {
                        if (!naming) groups += mutableSetOf<String>() to mutableListOf()
                        groups.last().first += value.lowercase()
                        naming = true
                    }
                    "allow", "disallow" -> {
                        naming = false
                        // An empty "Disallow:" forbids nothing.
                        if (value.isNotEmpty()) groups.lastOrNull()?.second?.add(value to (key.lowercase() == "allow"))
                    }
                }
            }
            val ours = groups.filter { (names, _) -> names.any { it.substringBefore('/') == AGENT } }.ifEmpty { groups.filter { "*" in it.first } }
            return Robots(ours.flatMap { it.second })
        }
    }
}
