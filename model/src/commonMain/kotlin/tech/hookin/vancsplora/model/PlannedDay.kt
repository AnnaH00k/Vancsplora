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
    /** Plans that were begun and are over, until someone says whether they happened. */
    val waiting: List<DayPlan> = emptyList(),
) {
    val all: List<DayPlan> get() = listOfNotNull(suggestions.adventure) + suggestions.plans
}

/** The same for everyone on a [date], until someone rolls the dice. */
fun seedOf(date: LocalDate, roll: Int): Long = date.toEpochDays() * 1000 + roll

/** What [planner] makes of [old] at [now]: kept, repaired, or a new day. */
fun PlannedDay?.next(planner: DayPlanner, now: LocalDateTime): PlannedDay {
    if (this == null) return PlannedDay(planner.plan(now, seedOf(now.date, 0)))
    val ended = ended(now)
    val over = done + ended.stopIds()
    val next = planner.refresh(suggestions, now, seedOf(now.date, roll), begun, over)
    val sameDate = next.date == suggestions.date
    return PlannedDay(
        next,
        roll = if (sameDate && next.overnight == suggestions.overnight) roll else 0,
        begun = all.filter { it.id in begun && it.end > now }.map { it.id }.toSet(),
        done = if (sameDate) over else emptySet(),
        waiting = (waiting + ended).takeLast(MOST_WAITING),
    )
}

/** New suggestions, except for what has begun. */
fun PlannedDay.rolled(planner: DayPlanner, now: LocalDateTime): PlannedDay {
    val ended = ended(now)
    val over = done + ended.stopIds()
    return copy(
        suggestions = planner.replace(suggestions, now, seedOf(now.date, roll + 1), begun, over),
        roll = roll + 1, begun = all.filter { it.id in begun && it.end > now }.map { it.id }.toSet(), done = over,
        waiting = (waiting + ended).takeLast(MOST_WAITING),
    )
}

/** [plan] was done, or not after all: it is neither running nor waiting any more. Done ones do not come back today. */
fun PlannedDay.settled(plan: DayPlan, happened: Boolean): PlannedDay = copy(
    begun = if (all.any { it == plan }) begun - plan.id else begun,
    done = if (happened) done + listOf(plan).stopIds() else done,
    waiting = waiting - plan,
)

private const val MOST_WAITING = 5

private fun PlannedDay.ended(now: LocalDateTime): List<DayPlan> = all.filter { it.id in begun && it.end <= now }
private fun List<DayPlan>.stopIds(): Set<String> = flatMap { it.stops }.map { it.id }.toSet()
