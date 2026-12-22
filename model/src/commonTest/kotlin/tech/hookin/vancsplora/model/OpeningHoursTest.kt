package tech.hookin.vancsplora.model

import kotlin.random.Random
import kotlin.test.*
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

class OpeningHoursTest {
    private fun hours(text: String) = assertNotNull(OpeningHours.parse(text), text)
    private fun at(text: String) = LocalDateTime.parse(text)

    // 2027-01-11 is an ordinary Monday.
    private val shop = "Mo-Fr 09:00-18:00; Sa 10:00-17:00; Su,PH off"

    @Test
    fun ordinaryWeek() {
        val h = hours(shop)
        assertTrue(h.isOpen(at("2027-01-11T09:00")))
        assertFalse(h.isOpen(at("2027-01-11T08:59")))
        assertTrue(h.isOpen(at("2027-01-11T17:59")))
        assertFalse(h.isOpen(at("2027-01-11T18:00")))
        assertEquals(at("2027-01-11T18:00"), h.closesAt(at("2027-01-11T12:00")))
        assertEquals(at("2027-01-11T09:00"), h.opensAt(at("2027-01-11T06:00")))
        assertEquals(at("2027-01-18T09:00"), h.opensAt(at("2027-01-16T20:00")))
        assertNull(h.closesAt(at("2027-01-17T12:00")))
        assertNull(h.opensAt(at("2027-01-11T12:00")))
        assertEquals(listOf(OpenRange(600, 1020)), h.ranges(DayOfWeek.SATURDAY))
        assertEquals(emptyList(), h.ranges(DayOfWeek.SUNDAY))
    }

    @Test
    fun aroundTheClock() {
        for (text in listOf("24/7", "00:00-24:00", "Mo-Su 00:00-24:00")) {
            val h = hours(text)
            assertTrue(h.isOpen(at("2027-01-11T00:00")))
            assertTrue(h.isOpen(at("2027-01-11T23:59")))
            assertNull(h.closesAt(at("2027-01-11T12:00")))
            assertNull(h.opensAt(at("2027-01-11T12:00")))
        }
        assertFalse(hours("24/7").mayDiffer(LocalDate(2026, 12, 25)))
        assertTrue(hours("00:00-24:00").mayDiffer(LocalDate(2026, 12, 25)))
    }

    @Test
    fun severalRangesADay() {
        val h = hours("Mo,We,Fr 11:30-14:00,17:00-22:00")
        assertTrue(h.isOpen(at("2027-01-11T13:00")))
        assertFalse(h.isOpen(at("2027-01-11T15:00")))
        assertEquals(at("2027-01-11T17:00"), h.opensAt(at("2027-01-11T15:00")))
        assertEquals(at("2027-01-13T11:30"), h.opensAt(at("2027-01-11T22:00")))
        assertFalse(h.isOpen(at("2027-01-12T13:00")))
    }

    @Test
    fun hoursPastMidnightBelongToTheDayTheyStart() {
        for (text in listOf("Fr,Sa 18:00-02:00", "Fr,Sa 18:00-26:00")) {
            val h = hours(text)
            assertTrue(h.isOpen(at("2027-01-16T01:59"))) // Saturday, from Friday night
            assertFalse(h.isOpen(at("2027-01-16T02:00")))
            assertTrue(h.isOpen(at("2027-01-17T01:00")))
            assertFalse(h.isOpen(at("2027-01-15T01:00")))
            assertEquals(at("2027-01-16T02:00"), h.closesAt(at("2027-01-15T23:00")))
            assertEquals("02:00", h.ranges(DayOfWeek.FRIDAY).single().closes.toString())
        }
        // Closed on Sunday does not cut Saturday night short.
        assertTrue(hours("Mo-Sa 18:00-02:00; Su off").isOpen(at("2027-01-17T01:00")))
        // Across New Year.
        assertTrue(hours("Mo-Su 20:00-03:00; PH off").isOpen(at("2027-01-01T02:00")))
    }

    @Test
    fun midnightExactly() {
        val h = hours("Mo-Fr 08:00-24:00")
        assertTrue(h.isOpen(at("2027-01-11T23:59")))
        assertFalse(h.isOpen(at("2027-01-12T00:00")))
        assertEquals(at("2027-01-12T00:00"), h.closesAt(at("2027-01-11T20:00")))
        assertEquals(h.ranges(DayOfWeek.MONDAY), hours("Mo-Fr 08:00-00:00").ranges(DayOfWeek.MONDAY))
        // Two ranges that meet at midnight are one long opening.
        val late = hours("Fr 20:00-24:00; Sa 00:00-04:00")
        assertEquals(at("2027-01-16T04:00"), late.closesAt(at("2027-01-15T21:00")))
    }

    @Test
    fun laterRulesReplaceEarlierOnes() {
        val h = hours("Mo-Su 10:00-20:00; We 12:00-16:00; Su off")
        assertEquals(listOf(OpenRange(720, 960)), h.ranges(DayOfWeek.WEDNESDAY))
        assertEquals(emptyList(), h.ranges(DayOfWeek.SUNDAY))
        assertEquals(listOf(OpenRange(600, 1200)), h.ranges(DayOfWeek.MONDAY))
    }

    @Test
    fun aCommaBeforeADayAddsInsteadOfReplacing() {
        val h = hours("Mo-Fr 08:00-12:00, We 14:00-18:00, Sa 10:00-12:00")
        assertEquals(listOf(OpenRange(480, 720), OpenRange(840, 1080)), h.ranges(DayOfWeek.WEDNESDAY))
        assertEquals(listOf(OpenRange(600, 720)), h.ranges(DayOfWeek.SATURDAY))
    }

    @Test
    fun dayRangesWrapAroundTheWeek() {
        val h = hours("Fr-Mo 10:00-12:00")
        assertEquals(1, h.ranges(DayOfWeek.SUNDAY).size)
        assertEquals(1, h.ranges(DayOfWeek.MONDAY).size)
        assertEquals(0, h.ranges(DayOfWeek.TUESDAY).size)
    }

    @Test
    fun looseSpellingIsStillClear() {
        for (text in listOf("mo-fr 9:00-18:00", " Mo - Fr  09:00 - 18:00 ; ", "Mo–Fr 09:00–18:00", "Mo,Tu,We,Th,Fr 09:00-18:00"))
            assertEquals(listOf(OpenRange(540, 1080)), hours(text).ranges(DayOfWeek.THURSDAY), text)
    }

    @Test
    fun holidays() {
        val familyDay = LocalDate(2027, 2, 15)
        assertFalse(hours(shop).isOpen(at("2027-02-15T12:00")))
        assertFalse(hours(shop).mayDiffer(familyDay))
        assertEquals(at("2027-02-16T09:00"), hours(shop).opensAt(at("2027-02-14T12:00")))
        // The place of the holiday rule in the text does not matter.
        assertFalse(hours("PH off; Mo-Fr 09:00-18:00").isOpen(at("2027-02-15T12:00")))
        assertTrue(hours("Mo-Fr 09:00-18:00; Su,PH 12:00-16:00").isOpen(at("2027-02-15T15:00")))
        assertFalse(hours("Mo-Fr 09:00-18:00; Su,PH 12:00-16:00").isOpen(at("2027-02-15T17:00")))

        val silent = hours("Mo-Fr 09:00-18:00")
        assertTrue(silent.mayDiffer(familyDay))
        assertFalse(silent.mayDiffer(LocalDate(2027, 2, 16)))
        assertFalse(silent.coversHolidays)
    }

    @Test
    fun statutoryHolidaysOf2027() = assertEquals(
        listOf(
            "2027-01-01", "2027-02-15", "2027-03-26", "2027-05-24", "2027-07-01", "2027-08-02",
            "2027-09-06", "2027-09-30", "2027-10-11", "2027-11-11", "2027-12-25",
        ),
        BcHolidays.of(2027).map { it.toString() },
    )

    @Test
    fun holidayEdgeYears() {
        assertTrue(BcHolidays.isHoliday(LocalDate(2026, 5, 18))) // May 25 is a Monday, so the one before
        assertFalse(BcHolidays.isHoliday(LocalDate(2026, 5, 25)))
        assertTrue(BcHolidays.isHoliday(LocalDate(2026, 4, 3)))
        assertTrue(BcHolidays.isHoliday(LocalDate(2028, 4, 14)))
        assertTrue(BcHolidays.isHoliday(LocalDate(2026, 9, 7)))
        (2000..2100).forEach { assertEquals(11, BcHolidays.of(it).size, "$it") }
    }

    @Test
    fun alwaysClosed() {
        val h = hours("off")
        assertFalse(h.isOpen(at("2027-01-11T12:00")))
        assertNull(h.opensAt(at("2027-01-11T12:00")))
    }

    @Test
    fun anythingUnclearIsRefused() {
        val unclear = listOf(
            "", " ", ";", ";;", "Mo", "Mo-", "Mo-Fr", "-", ",", ":", "09:00", "09:00-", "Mo-Fr 09:00", "Mo-Fr 09:00-",
            "May-Sep 09:00-18:00", "Mar 10-Oct 31: Mo-Su 10:00-18:00", "2027 Mo 09:00-18:00", "week 1-20 Mo 09:00-18:00",
            "sunrise-sunset", "Mo-Fr 09:00-sunset", "Mo[1] 09:00-18:00", "SH off", "Mo-Fr 09:00+", "Mo-Fr 09:00-18:00+",
            "Mo-Fr 09:00-18:00 \"by appointment\"", "Mo-Fr 09:00-18:00 || \"call\"", "Mo-Fr 9am-5pm", "Mo-Fr 09-18",
            "Mo-Fr 09:00-18:60", "Mo 25:00-26:00", "Mo 09:00-49:00", "Mo 09:00-09:00", "Mo 900:00-1800:00", "Mo 09:0-18:00",
            "Monday 09:00-18:00", "Mo-Fr 09:00-18:00 open", "PH-Su 09:00-12:00", "Mo-Fr 09:00-18:00,", "Mo-Fr,, 09:00-18:00",
            "Mo-Fr: 09:00-18:00", "unknown", "Mo-Fr 09:00-18:00; unknown", "offf", "24/77", "24/7 09:00-10:00", "PH", "PH,Mo",
            "Mo-Fr ٠٩:٠٠-١٨:٠٠", "x".repeat(10_000), "Mo 09:00-10:00;".repeat(5_000), "Mo 99999999999:00-10:00",
            "Mo-We-Fr 09:00-18:00", "Mo 09:00-10:00-11:00", "easter 10:00-12:00", "Mo-Fr 09:00-18:00/30",
        )
        unclear.forEach { assertNull(OpeningHours.parse(it), it.take(60)) }
    }

    @Test
    fun noisyTextNeverThrows() {
        val random = Random(7)
        val bits = listOf("Mo", "Fr", "Su", "PH", "-", ",", ";", ":", " ", "09:00", "24:00", "02:00", "48:00", "24/7", "off", "closed", "9", "é", "\n", "\"")
        val moment = at("2026-12-31T23:30")
        repeat(50_000) {
            val text = List(random.nextInt(1, 9)) { bits.random(random) }.joinToString("")
            val h = OpeningHours.parse(text) ?: return@repeat
            val open = h.isOpen(moment)
            val closes = h.closesAt(moment)
            val opens = h.opensAt(moment)
            if (open) assertNull(opens, text) else assertNull(closes, text)
            closes?.let { assertTrue(it > moment && !h.isOpen(it), text) }
            opens?.let { assertTrue(it > moment && h.isOpen(it), text) }
        }
    }
}
