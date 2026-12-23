package tech.hookin.vancsplora.model

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.Month
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.plus

private const val DAY = 24 * 60

/** Minutes after midnight on the day it starts. [end] passes 1440 when it runs into the next day. */
data class OpenRange(val start: Int, val end: Int) {
    val opens: LocalTime get() = LocalTime(start / 60, start % 60)
    val closes: LocalTime get() = LocalTime(end / 60 % 24, end % 60)
}

/**
 * The common part of OpenStreetMap's opening_hours syntax, such as "Mo-Fr 09:00-18:00; Sa 10:00-17:00; PH off".
 *
 * [parse] returns null for anything it does not fully understand, because no status is better than a wrong one.
 * Hours that run past midnight belong to the day they start on.
 */
class OpeningHours private constructor(private val rules: List<Rule>) {

    /** True when the text covers public holidays, either by naming them or by being open around the clock. */
    val coversHolidays: Boolean = rules.any { it.holidays || it.always }

    /** The usual hours on a weekday that is not a holiday. Empty means closed. */
    fun ranges(day: DayOfWeek): List<OpenRange> = combine(rules.filter { day in it.days })

    /** The hours that start on [date], holidays included. */
    fun ranges(date: LocalDate): List<OpenRange> {
        val named = rules.filter { it.holidays }
        // A holiday rule wins wherever it stands in the text. Some people write "PH off" first.
        return if (named.isNotEmpty() && BcHolidays.isHoliday(date)) combine(named) else ranges(date.dayOfWeek)
    }

    /** True on a public holiday the text says nothing about. The real hours may be shorter, or none. */
    fun mayDiffer(date: LocalDate): Boolean = !coversHolidays && BcHolidays.isHoliday(date)

    fun isOpen(at: LocalDateTime): Boolean = around(at.date).any { (from, to) -> at >= from && at < to }

    /** When it next closes. Null when it is closed now, or when it stays open all week. */
    fun closesAt(at: LocalDateTime): LocalDateTime? {
        if (!isOpen(at)) return null
        val spans = around(at.date)
        var end = at
        // Ranges that touch or overlap count as one, such as 00:00-24:00 every day.
        while (true) end = spans.filter { it.first <= end && it.second > end }.maxOfOrNull { it.second } ?: break
        return end.takeIf { it.date < at.date.plus(7, DateTimeUnit.DAY) }
    }

    /** When it next opens. Null when it is open now, or when nothing opens within a week. */
    fun opensAt(at: LocalDateTime): LocalDateTime? =
        if (isOpen(at)) null else around(at.date).map { it.first }.filter { it > at }.minOrNull()

    /** Every span from two days before [date], for hours past midnight, to a week after it. */
    private fun around(date: LocalDate): List<Pair<LocalDateTime, LocalDateTime>> = (-2..7).flatMap { offset ->
        val day = date.plus(offset, DateTimeUnit.DAY)
        ranges(day).map { day.atMinute(it.start) to day.atMinute(it.end) }
    }

    private fun LocalDate.atMinute(minute: Int) =
        LocalDateTime(plus(minute / DAY, DateTimeUnit.DAY), LocalTime(minute % DAY / 60, minute % 60))

    /** A later rule replaces an earlier one for the same day, unless it was joined with a comma. */
    private fun combine(matching: List<Rule>): List<OpenRange> =
        matching.fold(emptyList<OpenRange>()) { so, rule -> if (rule.adds) so + rule.ranges else rule.ranges }
            .distinct().sortedBy { it.start }

    private class Rule(
        val days: Set<DayOfWeek>,
        val holidays: Boolean,
        val ranges: List<OpenRange>,
        val adds: Boolean,
        val always: Boolean,
    )

    companion object {
        /** OpenStreetMap itself stops at 255 characters. */
        private const val MAX_LENGTH = 255
        private val NAMES = listOf("mo", "tu", "we", "th", "fr", "sa", "su")
        private val ALL_DAYS = DayOfWeek.entries.toSet()

        fun parse(text: String): OpeningHours? {
            if (text.length > MAX_LENGTH) return null
            val rules = text.split(';').map { it.trim() }.filter { it.isNotEmpty() }.flatMap { part ->
                Reader(part.lowercase().replace('–', '-')).rules() ?: return null
            }
            return if (rules.isEmpty()) null else OpeningHours(rules)
        }
    }

    /** Reads one part between semicolons. Every function returns null when the text does not fit. */
    private class Reader(private val text: String) {
        private var at = 0

        fun rules(): List<Rule>? {
            val found = mutableListOf<Rule>()
            do {
                found += rule(adds = found.isNotEmpty()) ?: return null
            } while (take(","))
            return found.takeIf { at == text.length }
        }

        private fun rule(adds: Boolean): Rule? {
            if (take("24/7")) return Rule(ALL_DAYS, false, listOf(OpenRange(0, DAY)), adds, always = true)
            var days = ALL_DAYS
            var holidays = false
            if (startsWithDay()) {
                val chosen = mutableSetOf<DayOfWeek>()
                do {
                    if (take("ph")) holidays = true else chosen += daySpan() ?: return null
                } while (take(","))
                days = chosen
            }
            if (take("off") || take("closed")) return Rule(days, holidays, emptyList(), adds, always = false)
            val ranges = mutableListOf<OpenRange>()
            do {
                ranges += range() ?: return null
                // A comma followed by a day starts a new rule, not another range.
            } while (!commaThenDay() && take(","))
            return Rule(days, holidays, ranges, adds, always = false)
        }

        private fun daySpan(): Set<DayOfWeek>? {
            val first = day() ?: return null
            if (!take("-")) return setOf(first)
            val last = day() ?: return null
            val length = (last.isoDayNumber - first.isoDayNumber + 7) % 7
            return (0..length).map { DayOfWeek.entries[(first.ordinal + it) % 7] }.toSet()
        }

        private fun day(): DayOfWeek? = NAMES.indexOfFirst { take(it) }.takeIf { it >= 0 }?.let { DayOfWeek.entries[it] }

        private fun range(): OpenRange? {
            val start = time() ?: return null
            if (!take("-")) return null
            val end = time() ?: return null
            return when {
                start >= DAY || start == end || end > start + DAY -> null
                end < start -> OpenRange(start, end + DAY)
                else -> OpenRange(start, end)
            }
        }

        /** "9:00" to "48:00". Hours past 24 mean the next day. */
        private fun time(): Int? {
            skipSpace()
            val hour = digits(1..2) ?: return null
            if (at >= text.length || text[at] != ':') return null
            at++
            val minute = digits(2..2) ?: return null
            return (hour * 60 + minute).takeIf { minute < 60 && it <= 2 * DAY }
        }

        private fun digits(count: IntRange): Int? {
            val from = at
            while (at < text.length && text[at] in '0'..'9') at++
            return if (at - from in count) text.substring(from, at).toInt() else null
        }

        private fun startsWithDay(from: Int = at): Boolean {
            val rest = text.substring(from).trimStart()
            return rest.startsWith("ph") || NAMES.any { rest.startsWith(it) }
        }

        private fun commaThenDay(): Boolean {
            skipSpace()
            return at < text.length && text[at] == ',' && startsWithDay(at + 1)
        }

        private fun take(token: String): Boolean {
            skipSpace()
            if (!text.startsWith(token, at)) return false
            at += token.length
            skipSpace()
            return true
        }

        private fun skipSpace() { while (at < text.length && text[at].isWhitespace()) at++ }
    }
}

/** The eleven statutory holidays in British Columbia's Employment Standards Act. */
object BcHolidays {
    fun isHoliday(date: LocalDate): Boolean = date in of(date.year)

    fun of(year: Int): Set<LocalDate> = setOf(
        LocalDate(year, Month.JANUARY, 1),
        monday(year, Month.FEBRUARY, 3), // Family Day
        easter(year).minus(2, DateTimeUnit.DAY), // Good Friday
        mondayFrom(LocalDate(year, Month.MAY, 18)), // Victoria Day, the Monday before May 25
        LocalDate(year, Month.JULY, 1),
        monday(year, Month.AUGUST, 1), // BC Day
        monday(year, Month.SEPTEMBER, 1), // Labour Day
        LocalDate(year, Month.SEPTEMBER, 30), // National Day for Truth and Reconciliation
        monday(year, Month.OCTOBER, 2), // Thanksgiving
        LocalDate(year, Month.NOVEMBER, 11),
        LocalDate(year, Month.DECEMBER, 25),
    )

    private fun monday(year: Int, month: Month, number: Int) =
        mondayFrom(LocalDate(year, month, 1)).plus(7 * (number - 1), DateTimeUnit.DAY)

    private fun mondayFrom(date: LocalDate) = date.plus((8 - date.dayOfWeek.isoDayNumber) % 7, DateTimeUnit.DAY)

    /** The anonymous Gregorian calculation. */
    private fun easter(year: Int): LocalDate {
        val a = year % 19
        val b = year / 100
        val c = year % 100
        val d = (19 * a + b - b / 4 - (b - (b + 8) / 25 + 1) / 3 + 15) % 30
        val e = (32 + 2 * (b % 4) + 2 * (c / 4) - d - c % 4) % 7
        val f = d + e - 7 * ((a + 11 * d + 22 * e) / 451) + 114
        return LocalDate(year, f / 31, f % 31 + 1)
    }
}

/**
 * Whether these hours can be trusted on [date]. Weekly hours say nothing about holidays, and even "PH" hours are rarely
 * meant for Christmas Day itself: only what never closes counts then.
 */
fun OpeningHours.holdOn(date: LocalDate): Boolean {
    val noon = LocalDateTime(date, LocalTime(12, 0))
    return if (date.month == Month.DECEMBER && date.day == 25) isOpen(noon) && closesAt(noon) == null else !mayDiffer(date)
}
