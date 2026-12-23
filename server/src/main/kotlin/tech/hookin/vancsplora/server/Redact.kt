package tech.hookin.vancsplora.server

import ch.qos.logback.classic.pattern.MessageConverter
import ch.qos.logback.classic.pattern.ThrowableProxyConverter
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.IThrowableProxy

/**
 * The query part of any web address, such as "?q=1234+West+4th". Our own code never logs an address someone typed,
 * but libraries put whole URLs into their messages and errors, so the log pattern removes them as a second guard.
 */
private val QUERY = Regex("\\?[^\\s\\])>\"']*=[^\\s\\])>\"']*")

/** What someone sent, as the JSON reader quotes it in its errors, up to the end of the message. */
private val JSON_INPUT = Regex("JSON input: .*(\\R(?!\\s*at ).*)*")
/** Tokens of ours, of Apple and of Google, whole web tokens, and hashes. */
private val LONG_SECRET = Regex("[A-Za-z0-9_-]{40,}(\\.[A-Za-z0-9_-]{10,})*")
/** Invitation codes, typed in groups or not. */
private val CODE = Regex("\\b[A-Z2-9]{4}(-[A-Z2-9]{4}){4}\\b|\\b[A-Z2-9]{20}\\b")
/** A point anywhere in the world, as "49.265, -123.155" or as fields, which also go one by one. */
private val POINT = Regex("-?\\d{1,3}\\.\\d+(E-?\\d+)?[,; ]+-?\\d{1,3}\\.\\d+(E-?\\d+)?")
private val COORDINATE = Regex("\\b(lat|lon)\"?\\s*[=:]\\s*-?[\\d.]+(E-?\\d+)?", RegexOption.IGNORE_CASE)
/** What someone wrote, as a field. Up to the end of the line, because only the reader of JSON knows where it ends. */
private val WRITTEN = Regex("\\btext(=|\"\\s*:).*")

internal fun redact(text: String): String =
    text.replace(QUERY, "?(removed)").replace(JSON_INPUT, "JSON input: (removed)").replace(LONG_SECRET, "(removed)").replace(CODE, "(removed)")
        .replace(COORDINATE, "(removed)").replace(POINT, "(removed)").replace(WRITTEN, "(removed)")

/** `%safeMsg` in logback.xml: the message without query strings and secrets. */
class SafeMessage : MessageConverter() {
    override fun convert(event: ILoggingEvent): String = redact(super.convert(event))
}

/** `%safeEx` in logback.xml: the stack trace without query strings and secrets. */
class SafeThrowable : ThrowableProxyConverter() {
    override fun throwableProxyToString(proxy: IThrowableProxy): String = redact(super.throwableProxyToString(proxy))
}
