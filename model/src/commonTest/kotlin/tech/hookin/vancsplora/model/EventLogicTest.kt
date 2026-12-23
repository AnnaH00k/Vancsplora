package tech.hookin.vancsplora.model

import kotlin.test.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth

class EventLogicTest {
    private val sunday = LocalDate(2026, 12, 20)

    private fun event(name: String, start: String? = null, end: String? = start, months: Set<Int> = emptySet(), time: String? = null, id: String = name, whenText: String? = null) =
        CityEvent(id, name, "", setOf(Topic.Music), start?.let(LocalDate::parse), end?.let(LocalDate::parse), time, whenText, months, url = "https://example.org", source = "test")

    private fun sections(vararg events: CityEvent, today: LocalDate = sunday) =
        sectionEvents(events.toList(), today).map { (section, list) -> section to list.map { it.name } }

    @Test
    fun weekendIsTheOneAhead() {
        assertEquals(sunday..sunday, DateFilter.Weekend.days(sunday))
        assertEquals(LocalDate(2026, 12, 26)..LocalDate(2026, 12, 27), DateFilter.Weekend.days(LocalDate(2026, 12, 21)))
        assertEquals(LocalDate(2026, 12, 26)..LocalDate(2026, 12, 27), DateFilter.Weekend.days(LocalDate(2026, 12, 26)))
        assertEquals(LocalDate(2026, 12, 26), DateFilter.Week.days(sunday)?.endInclusive)
        assertNull(DateFilter.Any.days(sunday))
    }

    @Test
    fun datesDecideWhatMatches() {
        val week = DateFilter.Week.days(sunday)
        assertTrue(event("a", "2026-12-26").isWithin(week))
        assertFalse(event("a", "2026-12-27").isWithin(week))
        assertTrue(event("long", "2026-11-01", "2027-02-01").isWithin(week))
        assertTrue(event("open start", null, "2027-02-01").isWithin(week))
        assertFalse(event("undated", months = setOf(12)).isWithin(week))
        assertTrue(event("undated").isWithin(null))
    }

    @Test
    fun sectionsFollowTheCalendar() = assertEquals(
        listOf(
            EventSection.ThisWeek to listOf("today"),
            EventSection.OnNow to listOf("ends soon", "ends later"),
            EventSection.LaterThisMonth to listOf("new year's eve"),
            EventSection.AroundNow to listOf("every december"),
            EventSection.InMonth(YearMonth(2027, 1)) to listOf("early", "late", "some january"),
            EventSection.InMonth(YearMonth(2027, 11)) to listOf("autumn"),
            EventSection.DatesToCome to listOf("mystery"),
        ),
        sections(
            event("mystery"), event("autumn", months = setOf(11)), event("some january", months = setOf(1)),
            event("every december", months = setOf(12)), event("late", "2027-01-05", time = "20:00"), event("early", "2027-01-05", time = "09:00"),
            event("new year's eve", "2026-12-31"), event("ends later", null, "2027-01-10"), event("ends soon", "2026-11-01", "2026-12-24"),
            event("today", "2026-12-20"), event("yesterday", "2026-12-19"),
        ),
    )

    @Test
    fun decemberNextYearIsNotThisMonth() =
        assertEquals(EventSection.InMonth(YearMonth(2027, 12)), sections(event("x", "2027-12-21")).single().first)

    @Test
    fun liveListingsDoNotRepeatOurs() {
        val ours = listOf(event("PuSh Festival", "2027-01-20", "2027-02-07"), event("CelticFest Vancouver", months = setOf(3), whenText = "March"))
        val live = listOf(
            event("The 22nd Annual PuSh Festival 2027", "2027-01-20", "2027-02-07", id = "l1"),
            event("CelticFest 2027", "2027-03-12", "2027-03-14", id = "l2"),
            event("Jazz night", "2027-01-03", time = "20:00", id = "l3"),
            event("Jazz night", "2027-01-03", time = "20:00", id = "l4"),
            event("Jazz night", "2027-01-10", time = "20:00", id = "l5"),
        )
        val merged = mergeEvents(ours, live)
        assertEquals(listOf("PuSh Festival", "CelticFest Vancouver", "l3", "l5"), merged.map { it.id })
        assertEquals(LocalDate(2027, 3, 12), merged[1].start)
        assertNull(merged[1].whenText)
        assertEquals(merged.size, merged.map { it.id }.toSet().size)
    }

    @Test
    fun aLiveListingAddsWhatWeDoNotKnow() {
        val live = event("Jazz Night", "2027-01-08", time = "19:00", id = "live").copy(endTime = "23:00", point = Geo.DOWNTOWN)
        for (ours in listOf(event("Jazz Night", months = setOf(1), id = "ours"), event("Jazz Night", "2027-01-08", id = "ours"))) {
            val merged = mergeEvents(listOf(ours), listOf(live)).single()
            assertEquals(listOf("ours", "19:00", "23:00", Geo.DOWNTOWN), listOf(merged.id, merged.startTime, merged.endTime, merged.point))
        }
    }

    @Test
    fun oneProgrammeInTwoBranchesIsTwoEvents() {
        val branches = listOf("Kitsilano", "Kerrisdale").map { event("Story time", "2027-01-08", time = "10:30", id = it).copy(venue = it) }
        assertEquals(2, mergeEvents(emptyList(), branches).size)
    }

    @Test
    fun theSameNameAtAnotherTimeStays() {
        val merged = mergeEvents(listOf(event("Polar Bear Swim", "2027-01-01")), listOf(event("Polar Bear Swim", "2028-01-01", id = "next")))
        assertEquals(2, merged.size)
    }

    @Test
    fun namesMadeOfCommonWordsStillDiffer() {
        assertNotEquals(eventKey("The Vancouver Festival"), eventKey("The Annual"))
        assertEquals(eventKey("Vancouver Sun Run"), eventKey("Sun Run 2027"))
    }

    @Test
    fun theDateColumnSaysWhatIsKnown() {
        val d = { s: String -> LocalDate.parse(s) }
        assertEquals(EventWhen.Day(d("2026-12-26"), "19:30"), event("a", "2026-12-26", time = "19:30").whenLead(sunday))
        assertEquals(EventWhen.Span(d("2026-12-26"), d("2027-01-07")), event("a", "2026-12-26", "2027-01-07").whenLead(sunday))
        assertEquals(EventWhen.Until(d("2027-01-03")), event("a", "2026-11-27", "2027-01-03").whenLead(sunday))
        assertEquals(EventWhen.Until(d("2027-01-10")), event("a", null, "2027-01-10").whenLead(sunday))
        assertEquals(EventWhen.Months(listOf(6, 7)), event("a", months = setOf(7, 6)).whenLead(sunday))
        assertEquals(EventWhen.Unknown, event("a").whenLead(sunday))
    }

    @Test
    fun anAreaHasAPlaceOnlyWhenItNamesOne() {
        val kits = GeoPoint(49.26, -123.16)
        val hoods = listOf(
            Neighbourhood("kits", "Kitsilano", "Vancouver", kits),
            Neighbourhood("dt-nw", "Downtown", "New Westminster", GeoPoint(49.2, -122.9)),
            Neighbourhood("dt", "Downtown", "Vancouver", GeoPoint(49.28, -123.12)),
            Neighbourhood("cc1", "City Centre", "Richmond", GeoPoint(49.17, -123.14)),
            Neighbourhood("cc2", "City Centre", "Surrey", GeoPoint(49.19, -122.85)),
        )
        assertEquals(kits, areaPoint(" kitsilano", hoods))
        assertEquals(GeoPoint(49.28, -123.12), areaPoint("Downtown", hoods))
        assertNull(areaPoint("City Centre", hoods))
        assertNull(areaPoint("Squamish", hoods))
        assertEquals(DISTRICTS["yaletown"], areaPoint("Yaletown", hoods))
        assertEquals(SearchArea.SeaToSky, SearchArea.of(townPoint("Squamish")!!))
        assertEquals(SearchArea.Metro, SearchArea.of(townPoint(" richmond")!!))
        assertNull(areaPoint(null, hoods))
        assertEquals(1, kmTo(kits, kits))
        assertEquals(5, kmTo(GeoPoint(49.2856, -123.1115), kits))
    }
}
