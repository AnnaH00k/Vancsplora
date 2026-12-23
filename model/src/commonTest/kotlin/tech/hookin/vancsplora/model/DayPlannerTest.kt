package tech.hookin.vancsplora.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant

class DayPlannerTest {
    private val checked = LocalDate(2026, 12, 23)
    private val link = listOf(Link("Page", "https://example.com"))

    private fun idea(
        id: String, vararg activities: Activity, hours: String? = "Mo-Su 10:00-18:00", shelter: Shelter = Shelter.Indoor, light: Light = Light.Any,
        minutes: Int = 90, months: Set<Int> = emptySet(), overnight: Boolean = false, book: Boolean = false, at: GeoPoint = Geo.DOWNTOWN,
    ) = Idea(id, id, id, activities.toSet(), shelter, light, minutes, hours, months, "Downtown", at, 0, 10, overnight, book, null, link, checked)

    private fun near(i: Int) = GeoPoint(49.2856 - i % 7 * 0.004, -123.1115 - i % 5 * 0.006)

    private val town = listOf(
        idea("museum", Activity.Culture, at = near(1)), idea("gallery", Activity.Culture, Activity.Cosy, at = near(2)),
        idea("pool", Activity.Swimming, hours = "Mo-Su 06:30-21:30; PH 10:00-16:00", at = near(3)),
        idea("rink", Activity.Skating, hours = "Mo-Su 09:00-23:00", at = near(4)),
        idea("noodles", Activity.Food, hours = "Mo-Su 11:00-23:00", minutes = 60, at = near(5)),
        idea("diner", Activity.Food, hours = "24/7", minutes = 60, overnight = true, at = near(6)),
        idea("late-tea", Activity.Cosy, hours = "Mo-Su 12:00-02:00", minutes = 60, overnight = true, at = near(7)),
        idea("market", Activity.Market, hours = "Sa,Su 10:00-16:00", shelter = Shelter.Covered, at = near(8)),
        idea("seawall", Activity.Hiking, hours = null, shelter = Shelter.Outdoor, light = Light.Day, at = near(9)),
        idea("lookout", Activity.Views, hours = null, shelter = Shelter.Outdoor, light = Light.Sunset, at = near(10)),
        idea("dawn-beach", Activity.Beach, hours = null, shelter = Shelter.Outdoor, light = Light.Sunrise, minutes = 60, at = near(11)),
        idea("night-bridge", Activity.Views, hours = null, shelter = Shelter.Outdoor, light = Light.Dark, minutes = 45, overnight = true, at = near(12)),
        idea("bar", Activity.Nightlife, hours = "Mo-Su 19:00-03:00", overnight = true, at = near(13)),
        idea("summer-boats", Activity.Paddling, hours = null, shelter = Shelter.Outdoor, months = setOf(6, 7, 8), at = near(14)),
        idea("booked-tour", Activity.Games, book = true, at = near(15)),
        idea("bookshop", Activity.Cosy, hours = "Mo-Sa 10:00-19:00; Su 11:00-18:00; PH off", minutes = 45, at = near(16)),
    )

    private val island = Trip(
        "island", "Island", "", "Sea", 90, "", listOf("Go"), 0, setOf(TripTag.DayTrip, TripTag.Hiking), Season.entries.toSet(), Budget.Low,
        listOf("a", "b", "c"), links = link, checked = checked, point = GeoPoint(49.38, -123.33),
    )

    private fun at(day: Int, hour: Int, minute: Int = 0, month: Int = 1, year: Int = 2027) = LocalDateTime(year, month, day, hour, minute)
    private fun hours(date: LocalDate, sky: (Int) -> Sky) =
        (0..23).map { h -> HourForecast(LocalDateTime(date.year, date.month, date.day, h, 0).toInstant(DayPlanner.ZONE), 6.0, sky(h), 80, if (sky(h) == Sky.Rain) 2.0 else 0.0) }

    private fun all(day: DaySuggestions) = listOfNotNull(day.adventure) + day.plans

    /** Written without the planner's own helpers, so both would have to be wrong in the same way. */
    private fun problems(day: DaySuggestions, now: LocalDateTime, wet: Set<Int> = emptySet()): List<String> = buildList {
        val names = all(day).flatMap { it.stops }.map { it.id }
        if (names.size != names.toSet().size) add("twice: $names")
        all(day).forEach { plan ->
            if (plan.stops.isEmpty()) add("${plan.id} is empty")
            if (plan.start < now) add("${plan.id} starts in the past")
            plan.stops.zipWithNext().forEach { (a, b) ->
                val gap = (b.start.toInstant(DayPlanner.ZONE) - a.end.toInstant(DayPlanner.ZONE)).inWholeMinutes
                if (gap < b.travel) add("${b.id}: $gap minutes for a way of ${b.travel}")
            }
            plan.stops.filter { it.kind == Stop.Kind.Idea }.forEach { stop ->
                val idea = town.first { it.id == stop.id }
                val hours = idea.hours?.let(OpeningHours::parse)
                if (hours != null) {
                    if (!hours.isOpen(stop.start)) add("${stop.id} is shut at ${stop.start}")
                    val closes = hours.closesAt(stop.start)
                    if (closes != null && closes < stop.end) add("${stop.id} shuts at $closes, before ${stop.end}")
                }
                val sun = Sun.on(stop.start.date)
                val minute = stop.start.hour * 60 + stop.start.minute
                if (idea.light == Light.Day && (minute < sun.rise || stop.end.hour * 60 + stop.end.minute > sun.set)) add("${stop.id} in the dark at ${stop.start}")
                if (idea.light == Light.Dark && minute in sun.rise..sun.set) add("${stop.id} by day")
                if (idea.light == Light.Sunrise && minute !in sun.rise - 45..sun.rise) add("${stop.id} misses the sunrise at ${stop.start}")
                if (idea.shelter == Shelter.Outdoor && stop.start.date == now.date && (stop.start.hour..stop.end.hour).any { it in wet && (it < stop.end.hour || stop.end.minute > 0) }) add("${stop.id} in the rain")
                if (idea.months.isNotEmpty() && stop.start.date.month.ordinal + 1 !in idea.months) add("${stop.id} out of season")
                if (idea.book) add("${stop.id} needs a booking")
                if (day.overnight && !idea.overnight && plan.theme != PlanTheme.Sunrise) add("${stop.id} is not for the night")
            }
        }
    }

    @Test
    fun neverSuggestsTheImpossible() {
        var plans = 0
        for (seed in 0L until 3000L) {
            val now = LocalDateTime(2027, 1 + (seed % 12).toInt(), 1 + (seed * 7 % 28).toInt(), (seed * 5 % 24).toInt(), (seed * 13 % 60).toInt())
            val wet = if (seed % 3 == 0L) (8..13).toSet() else emptySet()
            val planner = DayPlanner(town, listOf(island), forecast = hours(now.date) { if (it in wet) Sky.Rain else Sky.Cloudy })
            val day = planner.plan(now, seed)
            assertEquals(emptyList(), problems(day, now, wet), "seed $seed at $now: $day")
            plans += day.plans.size
        }
        assertTrue(plans > 6000, "only $plans plans")
    }

    @Test
    fun staysTheSameForTheSameSeed() {
        val planner = DayPlanner(town, listOf(island))
        assertEquals(planner.plan(at(13, 9), 7), planner.plan(at(13, 9), 7))
        assertTrue((0L..20L).map { planner.plan(at(13, 9), it) }.toSet().size > 10)
    }

    @Test
    fun aRainyMorningStaysInside() {
        val now = at(16, 9)
        val planner = DayPlanner(town, listOf(island), forecast = hours(now.date) { if (it < 14) Sky.Rain else Sky.Clear })
        repeat(200) { seed ->
            all(planner.plan(now, seed.toLong())).flatMap { it.stops }.filter { it.start.hour < 14 }.forEach { stop ->
                assertTrue(stop.kind == Stop.Kind.Idea && town.first { it.id == stop.id }.shelter != Shelter.Outdoor, "$stop")
            }
        }
    }

    @Test
    fun theNightStartsAtHalfPastEleven() {
        val planner = DayPlanner(town, listOf(island))
        assertFalse(planner.plan(at(16, 23, 29), 1).overnight)
        val night = planner.plan(at(16, 23, 30), 1)
        assertTrue(night.overnight)
        assertEquals(PlanTheme.Overnight, assertNotNull(night.adventure).theme)
        assertEquals(at(17, 9, 0).date, night.plans.single { it.theme == PlanTheme.Sunrise }.start.date)
        // Past midnight it is still the same evening, and at five a new day begins.
        val later = planner.refresh(night, at(17, 1), 1)
        assertTrue(later.overnight)
        assertEquals(LocalDate(2027, 1, 16), later.date)
        assertEquals(emptyList(), problems(later, at(17, 1)))
        val morning = planner.refresh(later, at(17, 5), 1)
        assertFalse(morning.overnight)
        assertEquals(LocalDate(2027, 1, 17), morning.date)
    }

    @Test
    fun christmasDayOnlyUsesHoursThatMentionIt() {
        val now = at(25, 9, month = 12, year = 2026)
        val planner = DayPlanner(town, listOf(island))
        val sure = setOf("pool", "diner", "seawall", "lookout", "dawn-beach", "night-bridge")
        repeat(100) { seed ->
            val stops = all(planner.plan(now, seed.toLong())).flatMap { it.stops }
            assertTrue(stops.isNotEmpty())
            assertTrue(stops.all { it.id in sure }, "$stops")
        }
        // The afternoon before, shops close early.
        repeat(100) { seed ->
            all(planner.plan(at(24, 12, month = 12, year = 2026), seed.toLong())).flatMap { it.stops }
                .filter { it.id in setOf("museum", "noodles", "rink", "gallery") }
                .forEach { assertTrue(it.end.hour * 60 + it.end.minute <= 16 * 60 && it.hoursMayDiffer, "$it") }
        }
    }

    private fun concert(start: String) = CityEvent(
        "gig", "Gig", "", setOf(Topic.Music), LocalDate(2027, 1, 13), startTime = start, area = "Gastown", price = "$20", url = "https://example.com", source = "x",
    )

    @Test
    fun anEventThatHasBegunIsReplaced() {
        val planner = DayPlanner(emptyList(), events = listOf(concert("19:00")), areas = mapOf("gastown" to near(1)))
        val day = planner.plan(at(13, 17), 1)
        val stop = assertNotNull(day.adventure).stops.single()
        assertEquals(at(13, 19), stop.start)
        assertEquals(20, stop.high)
        assertEquals(day, planner.refresh(day, at(13, 18), 1))
        assertNull(planner.refresh(day, at(13, 19, 5), 1).adventure)
        val withMore = DayPlanner(town, events = listOf(concert("19:00")), areas = mapOf("gastown" to near(1)))
        val next = withMore.refresh(day, at(13, 19, 5), 1)
        assertNotEquals("gig", assertNotNull(next.adventure).stops.first().id)
        assertEquals(emptyList(), problems(next, at(13, 19, 5)))
    }

    @Test
    fun onlyWhatNoLongerWorksIsReplaced() {
        for (seed in 0L until 300L) {
            val planner = DayPlanner(town, listOf(island))
            val start = at(16, 9)
            var day = planner.plan(start, seed)
            assertEquals(day, planner.refresh(day, start, seed))
            for (minute in listOf(10 * 60, 11 * 60 + 7, 13 * 60, 15 * 60 + 40, 18 * 60, 21 * 60, 23 * 60)) {
                val now = at(16, minute / 60, minute % 60)
                val next = planner.refresh(day, now, seed)
                assertEquals(emptyList(), problems(next, now), "seed $seed at $now")
                day.plans.filter { it.start >= now }.forEach { old -> assertTrue(old in next.plans, "seed $seed at $now changed $old") }
                day = next
            }
        }
    }

    @Test
    fun aPlanThatHasBegunIsLeftAlone() {
        val planner = DayPlanner(town, listOf(island))
        val day = planner.plan(at(16, 9), 3)
        val mine = day.plans.first { it.end > at(16, 13) }
        assertTrue(mine in planner.refresh(day, at(16, 12, 30), 3, begun = setOf(mine.id)).plans)
        assertFalse(mine in planner.refresh(day, at(16, 23), 3, begun = setOf(mine.id)).plans)
    }

    @Test
    fun newRainMovesPlansInside() {
        val now = at(16, 10)
        val day = (0L..200L).map { DayPlanner(town).plan(now, it) }.first { d -> d.plans.any { p -> p.stops.any { it.id == "seawall" } } }
        val wet = DayPlanner(town, forecast = hours(now.date) { Sky.Rain }).refresh(day, now, 1)
        assertTrue(all(wet).flatMap { it.stops }.none { it.id in setOf("seawall", "lookout") })
        assertEquals(3, wet.plans.size)
    }

    @Test
    fun tripsLeaveTimeToGetBack() {
        val planner = DayPlanner(emptyList(), listOf(island))
        val stop = assertNotNull(planner.plan(at(16, 8), 1).adventure).stops.single()
        assertEquals(Stop.Kind.Trip, stop.kind)
        assertTrue(stop.end.hour <= 21)
        // In January it is dark by five.
        assertNull(planner.plan(at(16, 13), 1).adventure)
        assertNull(planner.plan(at(25, 8, month = 12, year = 2026), 1).adventure)
    }

    @Test
    fun favouritesComeUpMoreOften() {
        fun skating(favourites: Set<Activity>) = (0L until 400L).count { seed -> DayPlanner(town, favourites = favourites).plan(at(13, 12), seed).adventure?.stops?.any { it.id == "rink" } == true }
        val more = skating(setOf(Activity.Skating))
        val usual = skating(emptySet())
        assertTrue(more > usual && more < 400, "$usual, with favourites $more")
        assertTrue((0L until 50L).none { seed -> all(DayPlanner(town, skip = setOf("rink")).plan(at(13, 12), seed)).any { p -> p.stops.any { it.id == "rink" } } })
    }
}
