package tech.hookin.vancsplora.model

import kotlin.random.Random
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable

/** One thing to do at a set time. For a [Kind.Trip], [start] is leaving home and [end] is being back. */
@Serializable
data class Stop(
    val kind: Kind,
    /** The idea's, event's or trip's own id. */
    val id: String,
    val name: String,
    val start: LocalDateTime,
    val end: LocalDateTime,
    /** Getting there from the stop before, or from home. */
    val travel: Int,
    val area: String? = null,
    val point: GeoPoint? = null,
    val activities: Set<Activity> = emptySet(),
    /** Dollars per person. Null when the price is not known. */
    val low: Int? = null,
    val high: Int? = null,
    /** True around public holidays, when posted hours are often wrong. */
    val hoursMayDiffer: Boolean = false,
) {
    @Serializable enum class Kind { Idea, Event, Trip }
}

/** What a plan is mostly about, for its heading. */
@Serializable enum class PlanTheme { Trip, Outdoors, Culture, Food, Cosy, NightOut, Overnight, Sunrise }

@Serializable
data class DayPlan(val id: String, val theme: PlanTheme, val stops: List<Stop>) {
    val start: LocalDateTime get() = stops.first().start
    val end: LocalDateTime get() = stops.last().end
    /** Known prices added up. */
    val low: Int get() = stops.sumOf { it.low ?: 0 }
    val high: Int get() = stops.sumOf { it.high ?: 0 }
    val pricesKnown: Boolean get() = stops.all { it.high != null }
}

/** Everything suggested for one day. From 23:30 to 05:00 it is still [date], but [overnight]. */
@Serializable
data class DaySuggestions(val date: LocalDate, val overnight: Boolean, val adventure: DayPlan?, val plans: List<DayPlan>)

/**
 * Makes plans that really work: open on arrival, dry enough, light enough, and with time to get there.
 *
 * Times inside are whole minutes after midnight on the planned day, so 1500 is one in the morning after.
 *
 * @param forecast hour by hour. Hours it does not cover count as dry, because a guess is better than an empty page.
 * @param favourites come up a little more often, and never exclusively
 * @param skip ids done lately, or not wanted
 */
class DayPlanner(
    private val ideas: List<Idea>,
    private val trips: List<Trip> = emptyList(),
    private val events: List<CityEvent> = emptyList(),
    private val forecast: List<HourForecast> = emptyList(),
    private val origin: GeoPoint = Geo.DOWNTOWN,
    private val favourites: Set<Activity> = emptySet(),
    private val skip: Set<String> = emptySet(),
    /** Centres of neighbourhoods by name, for events that only name an area. */
    private val areas: Map<String, GeoPoint> = emptyMap(),
) {
    /** The same [seed] at the same time gives the same day. */
    fun plan(now: LocalDateTime, seed: Long): DaySuggestions = Day(now).fresh(Random(seed), emptySet())

    /** A new day that repeats nothing from [old], as far as there is enough else to do, and nothing in [done]. Plans in [begun] stay. */
    fun replace(old: DaySuggestions, now: LocalDateTime, seed: Long, begun: Set<String> = emptySet(), done: Set<String> = emptySet()): DaySuggestions {
        val before = listOfNotNull(old.adventure) + old.plans
        val running = before.filter { it.id in begun && it.end > now }
        fun ids(plans: List<DayPlan>) = plans.flatMap { it.stops }.map { it.id }.toSet()
        val day = Day(now)
        val fresh = day.fresh(Random(seed), ids(before) + done).takeIf { it.adventure != null && it.plans.size >= old.plans.size }
            ?: day.fresh(Random(seed), ids(running) + done)
        fun kept(id: String) = running.firstOrNull { it.id == id }
        val plans = fresh.plans.map { kept(it.id) ?: it }
        return fresh.copy(
            adventure = kept(ADVENTURE) ?: fresh.adventure,
            plans = (plans + running.filter { r -> r.id != ADVENTURE && plans.none { it.id == r.id } }).sortedBy { it.id },
        )
    }

    /**
     * Keeps what still works and replaces only what does not. A plan whose start has passed moves to a later time if
     * all of it still fits; otherwise the stops that no longer work are swapped. Plans in [begun] are left alone until
     * they are over, and then make room for something else. Stops in [done] do not come back today.
     */
    fun refresh(old: DaySuggestions, now: LocalDateTime, seed: Long, begun: Set<String> = emptySet(), done: Set<String> = emptySet()): DaySuggestions {
        val day = Day(now)
        if (old.date != day.date || old.overnight != day.overnight) return replace(old, now, seed, begun, done)
        // The clock is part of the seed, so a replacement is not the same plan that just stopped working.
        val random = Random(seed * 31 + day.minute(now))
        val used = (listOfNotNull(old.adventure) + old.plans).flatMap { it.stops }.map { it.id }.toMutableSet().apply { addAll(done) }
        fun renew(plan: DayPlan): DayPlan? = when {
            plan.id !in begun -> day.renew(plan, random, used)
            plan.end > now -> plan
            else -> null
        }
        val adventure = old.adventure?.let(::renew) ?: day.adventure(ADVENTURE, random, used)
        return old.copy(adventure = adventure, plans = day.fill(old.plans.mapNotNull(::renew), random, used))
    }

    /** Something that can be put into a plan, with the times it can start at worked out for this day. */
    private class Option(
        val stop: Stop,
        val minutes: Int,
        /** First and last possible arrival, one pair per opening. */
        val windows: List<IntRange>,
        val shelter: Shelter,
        val light: Light,
        val overnight: Boolean,
        val snow: Boolean,
    )

    private class Timed(val option: Option, val at: Int, val travel: Int) {
        val end get() = at + option.minutes
    }

    private inner class Day(private val now: LocalDateTime) {
        /** The hours before 05:00 belong to the evening before. */
        val date: LocalDate = if (now.hour < NIGHT_ENDS) now.date.minus(1, DateTimeUnit.DAY) else now.date
        val overnight: Boolean = minute(now) >= NIGHT_STARTS
        private val sun = Sun.on(date)
        private val sunNext = Sun.on(date.plus(1, DateTimeUnit.DAY)).let { Sun(it.rise + DAY, it.set + DAY) }
        /** Nothing starts sooner than this: people have to put their shoes on. */
        private val ready = roundUp(minute(now) + 20)
        private val latest = if (overnight) NIGHT_OVER else NIGHT_STARTS + 30
        private val wetHours: Map<Int, HourForecast> = forecast.associateBy { minute(it.at.toLocalDateTime(ZONE)) / 60 }

        private val options: List<Option> =
            (ideas.filter { !it.book && it.id !in skip }.map(::option) + events.filter { it.id !in skip }.mapNotNull(::option)).filter { it.windows.isNotEmpty() }
        private val known = options.associateBy { it.stop.id }

        fun minute(at: LocalDateTime): Int = (at.date.toEpochDays() - date.toEpochDays()).toInt() * DAY + at.hour * 60 + at.minute
        private fun time(minute: Int) = LocalDateTime(date.plus(minute / DAY, DateTimeUnit.DAY), LocalTime(minute % DAY / 60, minute % 60))
        private fun roundUp(minute: Int) = (minute + 4) / 5 * 5

        fun fresh(random: Random, avoid: Set<String>): DaySuggestions {
            val used = avoid.toMutableSet()
            val adventure = adventure(ADVENTURE, random, used)
            return DaySuggestions(date, overnight, adventure, fill(emptyList(), random, used))
        }

        // ---- What can be done, and when ----

        private fun option(idea: Idea): Option {
            val hours = idea.hours?.let(OpeningHours::parse)
            val open = when {
                idea.hours != null && hours == null -> emptyList()
                else -> (-1..1).flatMap { offset ->
                    val on = date.plus(offset, DateTimeUnit.DAY)
                    if (on in idea.closed) return@flatMap emptyList()
                    if (hours == null) return@flatMap listOf(maxOf(0, offset * DAY)..(offset + 1) * DAY)
                    // Posted weekly hours say nothing about holidays, and early closing is normal the evening before.
                    // Even "PH" hours are rarely meant for Christmas Day itself. Only what never closes counts then.
                    val sure = if (isChristmas(on)) hours.closesAt(on.atTime(12, 0)) == null && hours.isOpen(on.atTime(12, 0)) else hours.coversHolidays || !hours.mayDiffer(on)
                    val until = if (hours.coversHolidays || !isEve(on)) Int.MAX_VALUE else EVE_CLOSES + offset * DAY
                    if (sure) hours.ranges(on).map { it.start + offset * DAY..minOf(it.end + offset * DAY, until) } else emptyList()
                }.let(::joined)
            }
            val possible = open.flatMap { span -> lit(span, idea) }.filter { !it.isEmpty() }
            val inSeason = idea.months.isEmpty() || date.month.number in idea.months
            return Option(
                Stop(
                    Stop.Kind.Idea, idea.id, idea.name, time(0), time(0), 0, idea.area, idea.point, idea.activities, idea.low, idea.high,
                    hoursMayDiffer = hours != null && !hours.coversHolidays && inChristmasWeek(date),
                ),
                idea.minutes, if (inSeason) possible else emptyList(), idea.shelter, idea.light, idea.overnight, Activity.Snow in idea.activities,
            )
        }

        /** Arrivals between opening and closing that also have the light the idea needs. */
        private fun lit(open: IntRange, idea: Idea): List<IntRange> {
            fun within(from: Int, to: Int) = maxOf(open.first, from)..minOf(open.last, to) - idea.minutes
            fun moment(at: Int, before: Int) = maxOf(open.first, at - before)..minOf(open.last - idea.minutes, at - 10)
            return when (idea.light) {
                Light.Any -> listOf(within(0, 2 * DAY))
                Light.Day -> listOf(within(sun.rise, sun.set), within(sunNext.rise, sunNext.set))
                Light.Dark -> listOf(within(0, sun.rise - 30), within(sun.set + 30, sunNext.rise - 30))
                Light.Sunrise -> listOf(moment(sun.rise, 40), moment(sunNext.rise, 40))
                Light.Sunset -> listOf(moment(sun.set, minOf(idea.minutes, 75)))
            }
        }

        /** Only events with a time and a place we can point to. A festival that "runs in December" is no appointment. */
        private fun option(event: CityEvent): Option? {
            if (event.start != date || (event.end ?: date) != date) return null
            val at = event.startTime?.let(::clock) ?: return null
            val point = event.point ?: event.area?.let { areas[it.lowercase()] } ?: return null
            // Story time for babies is no plan for two adults. It stays in the list of events.
            if (event.isForChildren || SERVICE.containsMatchIn(event.name)) return null
            val end = event.endTime?.let(::clock)?.let { if (it <= at) it + DAY else it }
            val minutes = ((end ?: (at + 120)) - at).coerceIn(45, 240)
            val price = priceIn(event.price)
            return Option(
                Stop(Stop.Kind.Event, event.id, event.name, time(0), time(0), 0, event.venue ?: event.area, point, event.topics.flatMap { it.activities }.toSet(), price?.first, price?.last),
                minutes, listOf(at..at), if (Topic.Outdoors in event.topics) Shelter.Outdoor else Shelter.Indoor, Light.Any, overnight = false, snow = false,
            )
        }

        private fun clock(text: String): Int? {
            val (h, m) = text.split(':').takeIf { it.size == 2 } ?: return null
            return (h.toIntOrNull()?.takeIf { it in 0..23 } ?: return null) * 60 + (m.toIntOrNull()?.takeIf { it in 0..59 } ?: return null)
        }

        /** Spans that touch become one, such as Friday to 24:00 and Saturday from 00:00. */
        private fun joined(spans: List<IntRange>): List<IntRange> = spans.sortedBy { it.first }.fold(emptyList()) { so, next ->
            val last = so.lastOrNull()
            if (last != null && next.first <= last.last) so.dropLast(1) + listOf(last.first..maxOf(last.last, next.last)) else so + listOf(next)
        }

        /** Rain or snow spoils an hour outside, unless snow is the point. */
        private fun spoiled(hour: Int, snow: Boolean): Boolean {
            val h = wetHours[hour] ?: return false
            return when (h.sky) {
                Sky.Thunder -> true
                Sky.Snow -> !snow
                Sky.Rain -> true
                Sky.Drizzle -> (h.rainChance ?: 100) >= 50
                else -> (h.rain ?: 0.0) >= 0.3
            }
        }

        private fun fits(option: Option, at: Int): Boolean =
            option.shelter != Shelter.Outdoor || (at / 60..(at + option.minutes - 1) / 60).none { spoiled(it, option.snow) }

        /** The next time [option] works after [before], or null. */
        private fun next(option: Option, before: List<Timed>, wait: Int = MAX_WAIT, firstWait: Int = FIRST_WAIT): Timed? {
            val from = before.lastOrNull()?.option?.stop?.point ?: origin
            val travel = option.stop.point?.let { minutesBetween(from, it) } ?: 0
            val leave = before.lastOrNull()?.end ?: ready
            // Nobody plans to be at a museum door at six. Sunrises are the exception.
            val earliest = roundUp(leave + travel).let { if (overnight || option.light == Light.Sunrise) it else maxOf(it, MORNING) }
            val at = option.windows.mapNotNull { w -> roundUp(maxOf(earliest, w.first)).takeIf { it <= w.last } }.minOrNull() ?: return null
            val patience = if (before.isEmpty()) firstWait else wait
            if (at - earliest > patience || at + option.minutes > (if (option.overnight) maxOf(latest, LATE) else latest) || !fits(option, at)) return null
            return Timed(option, at, travel)
        }

        // ---- Putting plans together ----

        private fun weight(option: Option, km: Double): Double {
            var w = 1.0 / (1 + km / 6)
            if (option.stop.activities.any { it in favourites }) w *= 1.8
            if (option.stop.kind == Stop.Kind.Event) w *= 1.6
            if (option.light != Light.Any && option.light != Light.Day) w *= 1.4
            return w
        }

        private fun <T> Random.pick(from: List<Pair<T, Double>>): T? {
            var at = nextDouble() * from.sumOf { it.second }
            return from.firstOrNull { at -= it.second; at < 0 }?.first ?: from.lastOrNull()?.first
        }

        /** Adds stops until the plan is full, close together and not twice the same thing. */
        private fun extend(start: List<Timed>, count: Int, random: Random, used: Set<String>, first: (Option) -> Boolean = { true }): List<Timed> {
            val stops = start.toMutableList()
            while (stops.size < count) {
                val from = stops.lastOrNull()?.option?.stop?.point ?: origin
                val done = stops.flatMap { it.option.stop.activities }.toSet()
                val choices = options.mapNotNull { option ->
                    if (option.stop.id in used || stops.any { it.option === option }) return@mapNotNull null
                    if (overnight && !option.overnight) return@mapNotNull null
                    if (stops.isEmpty() && !first(option)) return@mapNotNull null
                    val main = option.stop.activities.firstOrNull()
                    if (main != null && stops.any { it.option.stop.activities.firstOrNull() == main }) return@mapNotNull null
                    if (Activity.Food in option.stop.activities && Activity.Food in done) return@mapNotNull null
                    val km = option.stop.point?.let { Geo.km(from, it) } ?: 0.0
                    if (stops.isNotEmpty() && km > MAX_KM) return@mapNotNull null
                    // Buses are rare at night.
                    if (overnight && km > NIGHT_KM) return@mapNotNull null
                    val timed = next(option, stops) ?: return@mapNotNull null
                    timed to weight(option, if (stops.isEmpty()) km / 3 else km)
                }
                stops += random.pick(choices) ?: break
            }
            return stops
        }

        private fun List<Timed>.toPlan(id: String, theme: PlanTheme? = null) =
            DayPlan(id, theme ?: themeOf(this), map { it.option.stop.copy(start = time(it.at), end = time(it.end), travel = it.travel) })

        private fun themeOf(stops: List<Timed>): PlanTheme {
            if (overnight) return PlanTheme.Overnight
            if (stops.any { it.option.light == Light.Sunrise }) return PlanTheme.Sunrise
            val all = stops.flatMap { it.option.stop.activities }
            if (stops.first().at >= EVENING && all.any { it in PlanTheme.NightOut.activities }) return PlanTheme.NightOut
            fun minutes(theme: PlanTheme) = stops.filter { s -> s.option.stop.activities.any { it in theme.activities } }.filter {
                // A gallery with a view is not "out in the open", and a cold beach is not "warm and dry".
                when (theme) {
                    PlanTheme.Outdoors -> it.option.shelter != Shelter.Indoor
                    PlanTheme.Cosy -> it.option.shelter != Shelter.Outdoor
                    else -> true
                }
            }.sumOf { it.option.minutes }
            if (minutes(PlanTheme.Outdoors) * 2 > stops.sumOf { it.option.minutes }) return PlanTheme.Outdoors
            return listOf(PlanTheme.Culture, PlanTheme.Food, PlanTheme.Cosy, PlanTheme.Outdoors).maxBy(::minutes)
        }

        /** How many stops still make sense at this hour. */
        private val size: Int get() = when {
            overnight -> 2
            ready < 15 * 60 -> 3
            ready < 20 * 60 -> 2
            else -> 1
        }

        /** Tops [kept] up to three plans that are about different things. */
        fun fill(kept: List<DayPlan>, random: Random, used: MutableSet<String>): List<DayPlan> {
            val plans = kept.toMutableList()
            val free = (1..if (overnight) PLANS - 1 else PLANS).map { "plan$it" }.filter { id -> plans.none { it.id == id } }
            free.forEach { id ->
                val themes = plans.map { it.theme }
                val tries = (0 until TRIES).map { extend(emptyList(), size, random, used) }.filter { it.isNotEmpty() }
                val best = tries.maxByOrNull { stops ->
                    stops.size * 2.0 - (if (themeOf(stops) in themes && !overnight) 2.5 else 0.0) -
                        stops.sumOf { it.travel } / 45.0 + (if (stops.any { it.option.stop.kind == Stop.Kind.Event }) 0.7 else 0.0)
                } ?: return@forEach
                used += best.map { it.option.stop.id }
                plans += best.toPlan(id)
            }
            // People still up at midnight may like a reason to get up again.
            if (overnight && plans.none { it.theme == PlanTheme.Sunrise }) dawn(random, used)?.let { plans += it }
            return plans.sortedBy { it.id }
        }

        private fun dawn(random: Random, used: MutableSet<String>): DayPlan? {
            val choices = options.filter { it.light == Light.Sunrise && it.stop.id !in used }.mapNotNull { next(it, emptyList(), firstWait = DAY) }.map { it to 1.0 }
            val first = random.pick(choices) ?: return null
            used += first.option.stop.id
            return listOf(first).toPlan("dawn", PlanTheme.Sunrise)
        }

        /** The day's surprise: a day trip while there is time for one, otherwise the biggest thing that still fits. */
        fun adventure(id: String, random: Random, used: MutableSet<String>): DayPlan? {
            val away = if (overnight) emptyList() else trips.filter { it.id !in used && it.id !in skip }.mapNotNull { trip -> trip(trip)?.let { trip to it } }
            // Two times out of three it leads out of town.
            if (away.isNotEmpty() && random.nextInt(3) < 2) {
                val (trip, stop) = random.pick(away.map { it to if (it.first.tags.any { tag -> tag.activity in favourites }) 1.8 else 1.0 })!!
                used += trip.id
                return DayPlan(id, PlanTheme.Trip, listOf(stop))
            }
            val big = extend(emptyList(), if (overnight) 1 else minOf(2, size), random, used) { it.minutes >= 90 || it.stop.kind == Stop.Kind.Event || it.light == Light.Sunrise || overnight }
                .ifEmpty { extend(emptyList(), 1, random, used) }
            if (big.isEmpty()) return away.randomOrNull(random)?.let { (trip, stop) -> used += trip.id; DayPlan(id, PlanTheme.Trip, listOf(stop)) }
            used += big.map { it.option.stop.id }
            return big.toPlan(id)
        }

        /** There, half a day, and back, or null when that no longer works today. */
        fun trip(trip: Trip): Stop? {
            if (trip.nights != 0 || seasonOf(date) !in trip.seasons) return null
            val way = trip.minutesFrom(origin)
            val leave = maxOf(ready + 10, TRIP_LEAVES)
            val there = leave + way
            val back = there + TRIP_STAY + way
            if (back > TRIP_BACK) return null
            val outside = TripTag.Culture !in trip.tags
            if (outside) {
                if (there + TRIP_STAY > sun.set + 20) return null
                val hours = there / 60 until (there + TRIP_STAY) / 60
                if (hours.count { spoiled(it, snow = TripTag.Snow in trip.tags) } > 1) return null
            }
            // Ferries and museums keep other hours on Christmas Day.
            if (date.month.number == 12 && date.day == 25) return null
            val price = trip.price?.takeIf { !it.forTwo }
            return Stop(Stop.Kind.Trip, trip.id, trip.name, time(leave), time(back), way, trip.region, trip.point, trip.tags.mapNotNull { it.activity }.toSet(), price?.low, price?.high)
        }

        /** The same plan if it still works, at a later time if need be, with impossible stops swapped. Null when nothing is left of it. */
        fun renew(plan: DayPlan, random: Random, used: MutableSet<String>): DayPlan? {
            val stop = plan.stops.first()
            if (stop.kind == Stop.Kind.Trip) {
                val current = trips.firstOrNull { it.id == stop.id && it.id !in skip }?.let(::trip) ?: return null
                return if (stop.start >= now && stop.travel == current.travel) plan else plan.copy(stops = listOf(current))
            }
            if (stands(plan)) return plan
            if (plan.theme == PlanTheme.Sunrise && overnight) return null
            val kept = plan.stops.fold(emptyList<Timed>()) { so, old -> known[old.id]?.let { next(it, so) }?.let { so + it } ?: so }
            if (kept.isEmpty()) return null
            val whole = extend(kept, minOf(plan.stops.size, maxOf(size, kept.size)), random, used)
            used += whole.map { it.option.stop.id }
            return whole.toPlan(plan.id)
        }

        /** Not started yet, planned from where the reader lives now, and every stop is still open and dry at its time. */
        private fun stands(plan: DayPlan): Boolean = plan.start >= now && plan.stops.first().let { first -> first.point == null || first.travel == minutesBetween(origin, first.point) } && plan.stops.all { stop ->
            val option = known[stop.id] ?: return@all false
            val at = minute(stop.start)
            option.windows.any { at in it } && fits(option, at)
        }
    }

    companion object {
        /** British Columbia stays on UTC-7 all year since March 2026. */
        val ZONE: TimeZone = UtcOffset(hours = -7).asTimeZone()
        const val PLANS = 3
        const val ADVENTURE = "adventure"
        private const val DAY = 24 * 60
        private const val NIGHT_STARTS = 23 * 60 + 30
        private const val NIGHT_ENDS = 5
        /** Overnight plans may run into breakfast. */
        private const val NIGHT_OVER = DAY + 10 * 60
        /** An evening may end here at places that are good overnight. */
        private const val LATE = DAY + 2 * 60
        private const val MORNING = 9 * 60
        private const val EVENING = 17 * 60
        private const val MAX_WAIT = 40
        private const val FIRST_WAIT = 180
        private const val MAX_KM = 7.0
        private const val NIGHT_KM = 9.0
        private const val TRIES = 24
        private const val TRIP_LEAVES = 8 * 60
        private const val TRIP_STAY = 4 * 60
        private const val TRIP_BACK = 21 * 60 + 30
        private const val EVE_CLOSES = 16 * 60

        /** Useful, but nobody's idea of a day out. */
        private val SERVICE = Regex("\\b(clinic|consults?|employment|orientation|registration|advisory|ambassadors|connector|help|teens?|tweens?|seniors?|practice|esl|ell|to go)\\b", RegexOption.IGNORE_CASE)

        private fun isChristmas(date: LocalDate) = date.month.number == 12 && date.day == 25
        private fun isEve(date: LocalDate) = date.month.number == 12 && (date.day == 24 || date.day == 31)
        fun inChristmasWeek(date: LocalDate) = (date.month.number == 12 && date.day >= 24) || (date.month.number == 1 && date.day <= 2)
    }
}

/** An hour of the forecast, starting at [at]. */
@Serializable
data class HourForecast(
    val at: Instant,
    val temperature: Double,
    val sky: Sky,
    /** Percent. */
    val rainChance: Int? = null,
    /** Millimetres of rain or melted snow. */
    val rain: Double? = null,
)

val PlanTheme.activities: Set<Activity> get() = when (this) {
    PlanTheme.Trip -> emptySet()
    PlanTheme.Outdoors, PlanTheme.Sunrise -> setOf(Activity.Hiking, Activity.Beach, Activity.Surf, Activity.Snow, Activity.Cycling, Activity.Paddling, Activity.Wildlife, Activity.Views)
    PlanTheme.Culture -> setOf(Activity.Culture)
    PlanTheme.Food -> setOf(Activity.Food, Activity.Market, Activity.Drinks)
    PlanTheme.Cosy -> setOf(Activity.Cosy, Activity.Wellness, Activity.Swimming, Activity.Skating, Activity.Games)
    PlanTheme.NightOut, PlanTheme.Overnight -> setOf(Activity.Music, Activity.Nightlife, Activity.Drinks, Activity.Games)
}

val Topic.activities: Set<Activity> get() = when (this) {
    Topic.Music -> setOf(Activity.Music)
    Topic.Food -> setOf(Activity.Food)
    Topic.Arts -> setOf(Activity.Culture)
    Topic.Outdoors -> setOf(Activity.Hiking)
    Topic.Sports -> setOf(Activity.Games)
    Topic.Family, Topic.Free, Topic.Seasonal -> emptySet()
}

val TripTag.activity: Activity? get() = when (this) {
    TripTag.Surf -> Activity.Surf
    TripTag.Snow -> Activity.Snow
    TripTag.Hiking -> Activity.Hiking
    TripTag.Beach -> Activity.Beach
    TripTag.Culture -> Activity.Culture
    TripTag.Wildlife -> Activity.Wildlife
    TripTag.CarFree, TripTag.DayTrip -> null
}
