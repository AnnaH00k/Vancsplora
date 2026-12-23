package tech.hookin.vancsplora.model

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.Serializable

/** Today's suggestions with what the reader did to them. [begun] plans are left alone until they are over. */
@Serializable
data class PlannedDay(
    val suggestions: DaySuggestions,
    val roll: Int = 0,
    val begun: Set<String> = emptySet(),
    /** Stops of plans that were begun and are over. They are not suggested again on the same day. */
    val done: Set<String> = emptySet(),
) {
    val all: List<DayPlan> get() = listOfNotNull(suggestions.adventure) + suggestions.plans
}

/** The same for everyone on a [date], until someone rolls the dice. */
fun seedOf(date: LocalDate, roll: Int): Long = date.toEpochDays() * 1000 + roll

/** What [planner] makes of [old] at [now]: kept, repaired, or a new day. */
fun PlannedDay?.next(planner: DayPlanner, now: LocalDateTime): PlannedDay {
    if (this == null) return PlannedDay(planner.plan(now, seedOf(now.date, 0)))
    val over = done + stopsOver(now)
    val next = planner.refresh(suggestions, now, seedOf(now.date, roll), begun, over)
    val sameDate = next.date == suggestions.date
    return PlannedDay(
        next,
        roll = if (sameDate && next.overnight == suggestions.overnight) roll else 0,
        begun = all.filter { it.id in begun && it.end > now }.map { it.id }.toSet(),
        done = if (sameDate) over else emptySet(),
    )
}

/** New suggestions, except for what has begun. */
fun PlannedDay.rolled(planner: DayPlanner, now: LocalDateTime): PlannedDay {
    val over = done + stopsOver(now)
    return copy(
        suggestions = planner.replace(suggestions, now, seedOf(now.date, roll + 1), begun, over),
        roll = roll + 1, begun = all.filter { it.id in begun && it.end > now }.map { it.id }.toSet(), done = over,
    )
}

private fun PlannedDay.stopsOver(now: LocalDateTime): Set<String> = all.filter { it.id in begun && it.end <= now }.flatMap { it.stops }.map { it.id }.toSet()
