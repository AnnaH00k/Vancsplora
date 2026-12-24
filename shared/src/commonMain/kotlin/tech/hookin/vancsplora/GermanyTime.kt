package tech.hookin.vancsplora

import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/**
 * Local time in Germany, wherever the reader is.
 *
 * The European rule is written out here because the web app ships without time zone data, so asking for
 * "Europe/Berlin" would fail there.
 */
object GermanyTime {
    private val winter = UtcOffset(hours = 1).asTimeZone()
    private val summer = UtcOffset(hours = 2).asTimeZone()

    fun now(instant: Instant = Clock.System.now()): LocalDateTime {
        val year = instant.toLocalDateTime(winter).year
        val isSummer = instant >= change(year, 3) && instant < change(year, 10)
        return instant.toLocalDateTime(if (isSummer) summer else winter)
    }

    /** The clocks change at 01:00 UTC on the last Sunday. Both months, March and October, have 31 days. */
    private fun change(year: Int, month: Int): Instant {
        val last = LocalDate(year, month, 31)
        return last.minus(last.dayOfWeek.isoDayNumber % 7, DateTimeUnit.DAY).atTime(1, 0).toInstant(UtcOffset.ZERO)
    }
}
