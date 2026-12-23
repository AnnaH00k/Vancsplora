package tech.hookin.vancsplora.server

import java.net.InetAddress
import java.net.URI
import java.text.Normalizer

private val SPACES = Regex("[\\s\\p{Cntrl}\\p{Cf}]+")
private val MARKS = Regex("\\p{M}+")
private val APOSTROPHES = Regex("['’‘`]")
private val NOT_WORDS = Regex("[^\\p{L}\\p{N}]+")

/** Text from outside, on one line and not longer than [max]. Null when nothing is left. */
internal fun clean(text: String?, max: Int): String? =
    text?.replace(SPACES, " ")?.trim()?.take(max)?.takeIf { it.isNotEmpty() }

/** For comparing: lower case, no accents, no punctuation. "Café O'Brien" becomes "cafe obrien". */
internal fun plain(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD)
    .replace(MARKS, "").lowercase().replace(APOSTROPHES, "").replace(NOT_WORDS, " ").trim()

/** A normal public web address, or null. Keeps `javascript:` and links with a hidden user name out of the app. */
internal fun webAddress(text: String?): String? {
    val link = text?.trim()?.takeIf { it.length <= 500 } ?: return null
    val uri = runCatching { URI(link) }.getOrNull() ?: return null
    val fine = uri.scheme?.lowercase() in setOf("http", "https") && uri.userInfo == null && uri.host?.contains('.') == true
    return link.takeIf { fine }
}

private val IPV4 = Regex("(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}")
private val IPV6 = Regex("[0-9a-fA-F:.]{2,45}")

/** One spelling per address, or null when [text] is not an address. Never looks a name up. */
internal fun canonicalAddress(text: String): String? =
    if (IPV4.matches(text) || (':' in text && IPV6.matches(text))) {
        runCatching { InetAddress.getByName(text).hostAddress }.getOrNull()
    } else null

private val HIDDEN = setOf(
    CharCategory.CONTROL, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR, CharCategory.SURROGATE, CharCategory.PRIVATE_USE,
)
/** Turn the direction of writing around, so that a text shows something else than it says. */
private val TURNING = ('\u202A'..'\u202E') + ('\u2066'..'\u2069')

private fun mayHide(text: String, at: Int): Boolean {
    val c = text[at]
    val pair = c.isHighSurrogate() && text.getOrNull(at + 1)?.isLowSurrogate() == true || c.isLowSurrogate() && at > 0 && text[at - 1].isHighSurrogate()
    return !pair && (c.category in HIDDEN || c in TURNING)
}

/** True without control characters, tricks with the direction of writing and broken characters. Emoji are fine. */
internal fun isPlain(text: String): Boolean = text.indices.none { mayHide(text, it) }

/** Someone else's text on one line of a terminal, where control characters could do more than show. */
internal fun forTerminal(text: String): String = text.indices.joinToString("") { if (mayHide(text, it)) " " else "${text[it]}" }.replace(SPACES, " ").trim()
