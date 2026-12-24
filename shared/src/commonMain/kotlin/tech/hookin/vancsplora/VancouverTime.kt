package tech.hookin.vancsplora

import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.FixedOffsetTimeZone
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.datetime.toLocalDateTime

enum class PartOfDay { Morning, Afternoon, Evening }

/**
 * Local time in Vancouver, wherever the reader is.
 *
 * British Columbia stopped changing its clocks on 8 March 2026 and stays on UTC-7 all year.
 * The offset is fixed here because older devices and browsers still ship the previous rules.
 */
object VancouverTime {
    val zone: FixedOffsetTimeZone = UtcOffset(hours = -7).asTimeZone()

    fun now(instant: Instant = Clock.System.now()): LocalDateTime = instant.toLocalDateTime(zone)

    fun partOfDay(time: LocalDateTime): PartOfDay = when (time.hour) {
        in 4..11 -> PartOfDay.Morning
        in 12..16 -> PartOfDay.Afternoon
        else -> PartOfDay.Evening
    }

    fun isWeekend(time: LocalDateTime): Boolean =
        time.dayOfWeek == DayOfWeek.SATURDAY || time.dayOfWeek == DayOfWeek.SUNDAY
}
