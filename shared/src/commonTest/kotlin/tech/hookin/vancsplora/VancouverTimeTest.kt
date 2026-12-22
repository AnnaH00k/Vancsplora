package tech.hookin.vancsplora

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

class VancouverTimeTest {
    @Test
    fun vancouverStaysSevenHoursBehindUtcInWinterAndSummer() {
        assertEquals(5, VancouverTime.now(Instant.parse("2026-12-20T12:00:00Z")).hour)
        assertEquals(5, VancouverTime.now(Instant.parse("2027-07-01T12:00:00Z")).hour)
    }

    @Test
    fun weekendFollowsVancouverNotUtc() {
        // Monday in UTC, still Sunday evening in Vancouver.
        val sunday = VancouverTime.now(Instant.parse("2026-12-21T03:00:00Z"))
        assertTrue(VancouverTime.isWeekend(sunday))
        assertEquals(PartOfDay.Evening, VancouverTime.partOfDay(sunday))
        assertFalse(VancouverTime.isWeekend(VancouverTime.now(Instant.parse("2026-12-21T20:00:00Z"))))
    }
}
