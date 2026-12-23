package tech.hookin.vancsplora.model

import kotlin.test.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.YearMonth
import kotlinx.datetime.atTime
import kotlinx.serialization.builtins.ListSerializer

class LogbookTest {
    private val day = LocalDate(2027, 1, 13)
    /** One degree of latitude is 111.2 km, so this is 5.0 km south of downtown. */
    private val south = GeoPoint(Geo.DOWNTOWN.lat - 0.045, Geo.DOWNTOWN.lon)

    private fun stop(id: String, hour: Int, activity: Activity, high: Int?, point: GeoPoint? = south, kind: Stop.Kind = Stop.Kind.Idea, on: LocalDate = day) =
        Stop(kind, id, id, on.atTime(hour, 0), on.atTime(hour + 1, 0), 10, "Area", point, setOf(activity), high?.let { it / 2 }, high)

    private val plan = DayPlan("plan-1", PlanTheme.Culture, listOf(stop("museum", 10, Activity.Culture, 24), stop("cafe", 12, Activity.Food, 10), stop("walk", 14, Activity.Views, 0)))

    @Test
    fun aPlanCheckedOffAddsUp() {
        val done = logged(plan, Geo.DOWNTOWN, cost = null, with = " Sam ")!!
        assertEquals(listOf("museum", "cafe", "walk"), done.stops.map { it.id })
        assertEquals(17..34, done.spent)
        // 5 km there and 5 back, times 1.3.
        assertEquals(13, done.km)
        assertEquals("Sam", done.with)
        assertEquals(done.id, logged(plan, south, cost = 20)!!.id)
    }

    @Test
    fun singleStopsCountAlone() {
        val done = logged(plan, Geo.DOWNTOWN, stops = setOf("cafe"))!!
        assertEquals(listOf("cafe"), done.stops.map { it.id })
        assertEquals(5..10, done.spent)
        // Still the same outing, so a correction replaces it.
        assertEquals(logged(plan, Geo.DOWNTOWN)!!.id, done.id)
        assertNull(logged(plan, Geo.DOWNTOWN, stops = emptySet()))
    }

    @Test
    fun anUnknownPriceIsNotFree() {
        val show = DayPlan("p", PlanTheme.NightOut, listOf(stop("show", 19, Activity.Music, null, kind = Stop.Kind.Event), stop("cafe", 21, Activity.Food, 10)))
        val done = logged(show, Geo.DOWNTOWN)!!
        assertFalse(done.priced)
        assertEquals(1, statsOf(listOf(done)).unpriced)
        // Without the show, or with a real sum, everything is known.
        assertTrue(logged(show, Geo.DOWNTOWN, stops = setOf("cafe"))!!.priced)
        assertEquals(0, statsOf(listOf(done.copy(cost = 40))).unpriced)
    }

    @Test
    fun twoOutingsOnOneDayStayApart() {
        val other = plan.copy(stops = listOf(plan.stops.first(), stop("park", 12, Activity.Hiking, 0)))
        assertNotEquals(logged(plan, Geo.DOWNTOWN)!!.id, logged(other, Geo.DOWNTOWN)!!.id)
        // Moved to a later hour it is still the same plan.
        assertEquals(plan.key, plan.copy(stops = plan.stops.map { it.copy(start = it.end, travel = 25) }).key)
    }

    @Test
    fun statsMatchTheSumsByHand() {
        fun done(on: LocalDate, cost: Int?, vararg stops: Stop) = logged(DayPlan("p", PlanTheme.Food, stops.toList()), Geo.DOWNTOWN, cost = cost)!!
        val january = done(day, 30, stop("museum", 10, Activity.Culture, 24), stop("cafe", 12, Activity.Food, 10))
        val again = done(LocalDate(2027, 1, 20), null, stop("cafe", 9, Activity.Food, 10, on = LocalDate(2027, 1, 20)))
        val february = done(LocalDate(2027, 2, 2), 0, stop("show", 19, Activity.Music, null, kind = Stop.Kind.Event, on = LocalDate(2027, 2, 2)))
        val all = statsOf(listOf(january, again, february))
        assertEquals(LogStats(3, 3, 39, 35..40, true, 0, listOf(Activity.Food to 2, Activity.Culture to 1, Activity.Music to 1)), all)
        assertEquals(LogStats(1, 1, 13, 0..0, false, 0, listOf(Activity.Music to 1)), statsOf(listOf(january, again, february), YearMonth(2027, 2)))
        assertEquals(LogStats(0, 0, 0, 0..0, false, 0, emptyList()), statsOf(emptyList()))
    }

    @Test
    fun theSameThingRestsForAWhile() {
        val plain = logged(plan, Geo.DOWNTOWN)!!
        val trip = logged(DayPlan("adventure", PlanTheme.Trip, listOf(stop("bowen", 8, Activity.Hiking, 40, kind = Stop.Kind.Trip))), Geo.DOWNTOWN)!!
        assertEquals(setOf("museum", "cafe", "walk", "bowen"), doneLately(listOf(plain, trip), LocalDate(2027, 2, 3)))
        assertEquals(setOf("bowen"), doneLately(listOf(plain, trip), LocalDate(2027, 2, 4)))
        assertEquals(emptySet(), doneLately(listOf(plain, trip), LocalDate(2027, 3, 15)))
    }

    @Test
    fun theLogbookCanBeKept() {
        val done = listOf(logged(plan, Geo.DOWNTOWN, cost = 12, with = "Sam")!!)
        val list = ListSerializer(Done.serializer())
        val text = Api.json.encodeToString(list, done)
        assertEquals(done, Api.json.decodeFromString(list, text))
        // Where someone lives is nobody's business, not even the logbook's.
        assertFalse("${Geo.DOWNTOWN.lat}" in text)
    }

    @Test
    fun placesGoOnListsAndOffAgain() {
        fun place(id: String, hours: String? = null) = Place(id, id, PlaceKind.Food, city = "Vancouver", openingHours = hours, source = "Test")
        var lists = emptyList<PlaceList>().toggled(PlaceList.FAVOURITES, place("a"))
        assertEquals(listOf("a"), lists.single().places.map { it.id })
        lists = lists.added("l1", "  Coffee ").added("l2", "coffee").added("l3", " ")
        assertEquals(listOf("", "Coffee"), lists.map { it.name })
        lists = lists.toggled("l1", place("b")).toggled("l1", place("a")).toggled("l1", place("b"))
        assertEquals(listOf("a"), lists[1].places.map { it.id })
        assertEquals("Mo-Su 09:00-17:00", lists.updated(listOf(place("a", "Mo-Su 09:00-17:00")))[1].places.single().openingHours)
        assertEquals(lists, lists.removed(PlaceList.FAVOURITES))
        assertEquals(listOf(PlaceList.FAVOURITES), lists.removed("l1").map { it.id })
    }
}
