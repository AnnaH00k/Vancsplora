package tech.hookin.vancsplora.data

/**
 * Finds the events in a text/event-stream, however the network cut it into pieces. Only their names matter here: ours
 * carry no data, so unlike a browser this also reports events without any.
 */
internal class EventReader {
    private val line = ArrayList<Byte>()
    private var tooLong = false
    private var afterReturn = false
    private var name: String? = null
    private var any = false

    /** The names of the events that were completed by the first [size] bytes of [piece]. */
    fun read(piece: ByteArray, size: Int = piece.size): List<String> {
        val done = mutableListOf<String>()
        for (i in 0 until size) {
            val byte = piece[i]
            // A line ends with a line feed, a carriage return, or both.
            val second = afterReturn && byte == LF
            afterReturn = byte == CR
            when {
                second -> {}
                byte == LF || byte == CR -> end()?.let { done += it }
                line.size < LONGEST -> line += byte
                else -> tooLong = true
            }
        }
        return done
    }

    /** What the line that just ended completes: only an empty one ends an event. */
    private fun end(): String? {
        val text = line.toByteArray().decodeToString().removePrefix("\uFEFF")
        val broken = tooLong
        line.clear()
        tooLong = false
        if (text.isEmpty()) return (name ?: "message".takeIf { any }).also { name = null; any = false }
        val field = text.substringBefore(':')
        // A line that starts with a colon is a comment.
        if (field.isEmpty() || broken) return null
        any = any || field == "data"
        if (field == "event") name = text.substringAfter(':', "").removePrefix(" ").ifEmpty { null }
        return null
    }

    private companion object {
        const val LF = '\n'.code.toByte()
        const val CR = '\r'.code.toByte()
        /** Nothing we wait for is longer. A server gone mad must not fill the phone's memory. */
        const val LONGEST = 1_000
    }
}
