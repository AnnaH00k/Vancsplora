package tech.hookin.vancsplora.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

class PlannedDayTest {
    private val ideas = Activity.entries.mapIndexed { i, activity ->
        Idea("$activity", "$activity", "", setOf(activity), Shelter.Indoor, minutes = 60, hours = "Mo-Su 08:00-22:00", area = "Downtown",
            point = GeoPoint(49.28 + i * 0.002, -123.11), low = 0, high = 5, links = emptyList(), checked = LocalDate(2026, 12, 23))
    }
    private val planner = DayPlanner(ideas)
    private fun at(day: Int, hour: Int) = LocalDateTime(2027, 1, day, hour, 0)

    @Test
    fun staysAllDayAndChangesOvernight() {
        val first = (null as PlannedDay?).next(planner, at(13, 9))
        assertEquals(first, first.next(planner, at(13, 9)))
        val tomorrow = first.copy(roll = 4).next(planner, at(14, 9))
        assertEquals(0, tomorrow.roll)
        assertNotEquals(first.suggestions.plans, tomorrow.suggestions.plans)
    }

    @Test
    fun rollingKeepsWhatHasBegun() {
        val day = (null as PlannedDay?).next(planner, at(13, 9)).copy(begun = setOf("plan2"))
        val mine = day.suggestions.plans.first { it.id == "plan2" }
        val rolled = day.rolled(planner, at(13, 9))
        assertEquals(1, rolled.roll)
        assertTrue(mine in rolled.suggestions.plans)
        assertNotEquals(day.suggestions.adventure, rolled.suggestions.adventure)
        // Once it is over, it no longer counts as begun.
        assertEquals(emptySet(), rolled.next(planner, at(13, 22)).begun)
    }

    @Test
    fun whatIsDoneDoesNotComeBackToday() {
        val day = (null as PlannedDay?).next(planner, at(13, 9))
        val mine = day.suggestions.plans.first()
        val stops = mine.stops.map { it.id }.toSet()
        val later = day.copy(begun = setOf(mine.id)).next(planner, mine.end)
        assertEquals(stops, later.done)
        assertEquals(emptySet(), later.begun)
        fun shown(d: PlannedDay) = d.all.flatMap { it.stops }.map { it.id }.toSet()
        assertEquals(emptySet(), shown(later) intersect stops)
        assertEquals(emptySet(), shown(later.next(planner, at(13, 16))) intersect stops)
        assertEquals(emptySet(), shown(later.rolled(planner, mine.end)) intersect stops)
        assertEquals(emptySet(), later.next(planner, at(14, 9)).done)
        // It waits to be checked off, also on the next day, and only once.
        assertEquals(listOf(mine), later.waiting)
        assertEquals(listOf(mine), later.next(planner, at(14, 9)).rolled(planner, at(14, 9)).waiting)
        assertEquals(emptyList(), later.settled(mine, happened = true).waiting)
        // Checking off early ends the plan and keeps its stops from coming back.
        val early = day.copy(begun = setOf(mine.id)).settled(mine, happened = true)
        assertEquals(emptySet<String>() to stops, early.begun to early.done)
    }

    @Test
    fun aNewHomeMovesTheTimes() {
        val day = (null as PlannedDay?).next(planner, at(13, 9))
        val richmond = GeoPoint(49.1666, -123.1336)
        val moved = day.next(DayPlanner(ideas, origin = richmond), at(13, 9))
        assertTrue(moved.all.isNotEmpty())
        moved.all.forEach { assertEquals(minutesBetween(richmond, it.stops.first().point!!), it.stops.first().travel) }
        assertEquals(moved, moved.next(DayPlanner(ideas, origin = richmond), at(13, 9)))
    }

    @Test
    fun closedDaysAreLeftOut() {
        val shut = DayPlanner(ideas.map { it.copy(closed = setOf(LocalDate(2027, 1, 13))) })
        assertEquals(emptyList(), shut.plan(at(13, 9), 1).plans)
        assertTrue(shut.plan(at(14, 9), 1).plans.isNotEmpty())
    }

    @Test
    fun survivesBeingSaved() {
        val day = (null as PlannedDay?).next(planner, at(13, 9))
        assertEquals(day, Api.json.decodeFromString(PlannedDay.serializer(), Api.json.encodeToString(PlannedDay.serializer(), day)))
    }
}
