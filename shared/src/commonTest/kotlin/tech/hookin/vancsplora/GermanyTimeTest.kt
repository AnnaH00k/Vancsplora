package tech.hookin.vancsplora

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.datetime.LocalDateTime

class GermanyTimeTest {
    private fun germany(utc: String) = GermanyTime.now(Instant.parse(utc))

    @Test
    fun oneHourAheadOfUtcInWinterAndTwoInSummer() {
        assertEquals(LocalDateTime(2026, 12, 24, 13, 0), germany("2026-12-24T12:00:00Z"))
        assertEquals(LocalDateTime(2027, 7, 1, 14, 0), germany("2027-07-01T12:00:00Z"))
        assertEquals(LocalDateTime(2027, 1, 1, 0, 30), germany("2026-12-31T23:30:00Z"))
    }

    @Test
    fun clocksChangeOnTheLastSundaysOfMarchAndOctober() {
        assertEquals(LocalDateTime(2027, 3, 28, 1, 59), germany("2027-03-28T00:59:00Z"))
        assertEquals(LocalDateTime(2027, 3, 28, 3, 0), germany("2027-03-28T01:00:00Z"))
        assertEquals(LocalDateTime(2027, 10, 31, 2, 59), germany("2027-10-31T00:59:00Z"))
        assertEquals(LocalDateTime(2027, 10, 31, 2, 0), germany("2027-10-31T01:00:00Z"))
    }

    @Test
    fun eightHoursAheadOfVancouverInWinterAndNineInSummer() {
        val winter = Instant.parse("2026-12-24T22:42:00Z")
        assertEquals(LocalDateTime(2026, 12, 24, 15, 42), VancouverTime.now(winter))
        assertEquals(LocalDateTime(2026, 12, 24, 23, 42), GermanyTime.now(winter))
        // Already the next day in Germany.
        val summer = Instant.parse("2027-07-01T22:42:00Z")
        assertEquals(LocalDateTime(2027, 7, 1, 15, 42), VancouverTime.now(summer))
        assertEquals(LocalDateTime(2027, 7, 2, 0, 42), GermanyTime.now(summer))
    }
}
