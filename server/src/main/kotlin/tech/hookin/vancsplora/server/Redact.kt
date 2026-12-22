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

internal fun redact(text: String): String = text.replace(QUERY, "?(removed)")

/** `%safeMsg` in logback.xml: the message without query strings. */
class SafeMessage : MessageConverter() {
    override fun convert(event: ILoggingEvent): String = redact(super.convert(event))
}

/** `%safeEx` in logback.xml: the stack trace without query strings. */
class SafeThrowable : ThrowableProxyConverter() {
    override fun throwableProxyToString(proxy: IThrowableProxy): String = redact(super.throwableProxyToString(proxy))
}
