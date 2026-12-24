package tech.hookin.vancsplora.model

import kotlin.math.roundToInt
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.minus
import kotlinx.datetime.yearMonth
import kotlinx.serialization.Serializable

/** One place someone has been to, or one thing they did. */
@Serializable
data class DoneStop(
    val kind: Stop.Kind,
    val id: String,
    val name: String,
    val area: String? = null,
    val point: GeoPoint? = null,
    val activities: Set<Activity> = emptySet(),
)

/** A plan or trip that really happened. It never says where home is, only how far the way was. */
@Serializable
data class Done(
    val id: String,
    val date: LocalDate,
    val stops: List<DoneStop>,
    /** Whole kilometres, there and back. */
    val km: Int,
    /** What it was expected to cost, dollars per person. */
    val low: Int,
    val high: Int,
    /** What it did cost, if someone wrote it down. */
    val cost: Int? = null,
    val with: String = "",
    /** False when some of it had no price, so [low] and [high] leave that out. */
    val priced: Boolean = true,
) {
    val spent: IntRange get() = cost?.let { it..it } ?: low..high
}

/**
 * What goes into the logbook when [plan] is checked off, or only its [stops] that were really visited. Null when there
 * are none. The same plan always gets the same id, so checking it off twice does not count twice.
 */
fun logged(plan: DayPlan, origin: GeoPoint, stops: Set<String> = plan.stops.map { it.id }.toSet(), cost: Int? = null, with: String = ""): Done? {
    val been = plan.stops.filter { it.id in stops }
    if (been.isEmpty()) return null
    val date = plan.start.date
    return Done(
        outingId(date, plan), date,
        been.map { DoneStop(it.kind, it.id, it.name, it.area, it.point, it.activities) },
        roundTrip(origin, been.mapNotNull { it.point }), been.sumOf { it.low ?: 0 }, been.sumOf { it.high ?: 0 }, cost, with.trim(), priced = been.all { it.high != null },
    )
}

/** One entry per plan and day, however many of its stops were visited. */
fun outingId(date: LocalDate, plan: DayPlan): String = "$date ${plan.key}"

/** For a trip that was not part of a plan, on the day it ended. */
fun logged(trip: Trip, date: LocalDate, origin: GeoPoint, cost: Int? = null, with: String = ""): Done {
    val share = if (trip.price?.forTwo == true) 2 else 1
    fun each(sum: Int) = (sum + share - 1) / share
    return Done(
        "$date ${trip.id}", date,
        listOf(DoneStop(Stop.Kind.Trip, trip.id, trip.name, trip.region, trip.point, trip.tags.mapNotNull { it.activity }.toSet())),
        roundTrip(origin, listOfNotNull(trip.point)), trip.price?.let { each(it.low) } ?: 0, trip.price?.let { each(it.high) } ?: 0, cost, with.trim(), priced = trip.price != null,
    )
}

/** Streets and ferries are not straight: 1.3 times the lines between the stops, as for walking times. */
private fun roundTrip(origin: GeoPoint, points: List<GeoPoint>): Int {
    if (points.isEmpty()) return 0
    val way = listOf(origin) + points + origin
    return (way.zipWithNext { a, b -> Geo.km(a, b) }.sum() * 1.3).roundToInt()
}

/** A logbook in figures. */
data class LogStats(
    val adventures: Int,
    /** Different ones: coming back does not discover a place again. */
    val places: Int,
    val km: Int,
    val spent: IntRange,
    /** True when some of [spent] is what things usually cost, not what someone wrote down. */
    val estimated: Boolean,
    /** Outings with something in them that nobody knows the price of. It is missing in [spent]. */
    val unpriced: Int,
    /** How many adventures had each activity, most first. */
    val activities: List<Pair<Activity, Int>>,
)

/** All of [done], or only what happened in [month]. */
fun statsOf(done: List<Done>, month: YearMonth? = null): LogStats {
    val mine = if (month == null) done else done.filter { it.date.yearMonth == month }
    return LogStats(
        adventures = mine.size,
        places = mine.flatMap { it.stops }.map { if (it.kind == Stop.Kind.Event) it.area ?: it.id else it.id }.distinct().size,
        km = mine.sumOf { it.km },
        spent = mine.sumOf { it.spent.first }..mine.sumOf { it.spent.last },
        estimated = mine.any { it.cost == null && it.high > 0 },
        unpriced = mine.count { it.cost == null && !it.priced },
        activities = mine.flatMap { d -> d.stops.flatMap { it.activities }.distinct() }.groupingBy { it }.eachCount().toList()
            .sortedWith(compareByDescending<Pair<Activity, Int>> { it.second }.thenBy { it.first }),
    )
}

/** What others may know of it. */
fun LogStats.figures() = LogFigures(adventures, places, km, activities.associate { (activity, count) -> activity.name to count })

/** What the day planner leaves out for a while: stops for three weeks, trips for two months. */
fun doneLately(done: List<Done>, today: LocalDate): Set<String> = done.flatMap { d ->
    d.stops.filter { d.date >= today.minus(if (it.kind == Stop.Kind.Trip) 60 else 21, DateTimeUnit.DAY) }.map { it.id }
}.toSet()
