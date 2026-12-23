package tech.hookin.vancsplora.model

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate

class SunTest {
    /** Almanac times for Vancouver, all written on the UTC-7 clock. */
    @Test
    fun matchesTheAlmanac() {
        fun check(date: LocalDate, rise: Int, set: Int) {
            val sun = Sun.on(date)
            assertTrue(abs(sun.rise - rise) <= 4 && abs(sun.set - set) <= 4, "$date: $sun")
        }
        check(LocalDate(2026, 12, 21), 9 * 60 + 5, 17 * 60 + 16)
        check(LocalDate(2026, 6, 21), 5 * 60 + 7, 21 * 60 + 22)
        check(LocalDate(2027, 3, 20), 7 * 60 + 14, 19 * 60 + 23)
    }

    @Test
    fun readsPrices() {
        assertEquals(15..30, priceIn("$15 to $30"))
        assertEquals(20..20, priceIn("From $19.50"))
        assertEquals(0..0, priceIn("Free"))
        assertEquals(0..12, priceIn("Free for members, $12 for others"))
        assertNull(priceIn("Ticket needed"))
        assertNull(priceIn("Ticket needed. Children 6 and under are free"))
        assertNull(priceIn("Some shows free"))
        assertEquals(0..0, priceIn("Free, registration needed"))
        assertEquals(0..39, priceIn("Most shows $39, some free. Youth pass $20"))
        assertEquals(25..25, priceIn("$25, children free"))
        assertNull(priceIn(null))
    }
}
