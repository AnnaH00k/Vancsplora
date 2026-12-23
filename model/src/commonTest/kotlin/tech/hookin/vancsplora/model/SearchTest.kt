package tech.hookin.vancsplora.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate

class SearchTest {
    private val checked = LocalDate(2026, 12, 23)
    private val today = LocalDate(2027, 1, 13) // a Wednesday
    private val far = GeoPoint(49.2630, -123.1150)

    private fun idea(id: String, activity: Activity, high: Int, hours: String? = null, months: Set<Int> = emptySet(), at: GeoPoint = far, closed: Set<LocalDate> = emptySet()) =
        Idea(id, id, "", setOf(activity), Shelter.Outdoor, minutes = 60, hours = hours, months = months, area = "Somewhere", point = at, low = high / 2, high = high, links = emptyList(), checked = checked, closed = closed)

    private fun trip(id: String, tag: TripTag, low: Int, high: Int, nights: Int = 0, mode: TravelMode = TravelMode.Bus, forTwo: Boolean = false, seasons: Set<Season> = Season.entries.toSet()) = Trip(
        id, id, "", "Island", 60, "", emptyList(), nights, setOf(tag), seasons, Budget.Low, emptyList(), links = emptyList(), checked = checked, point = GeoPoint(49.1528, -125.9048),
        legs = listOf(Leg(mode, "", 60, listOf(Geo.DOWNTOWN, far))), price = PriceEstimate(listOf(PriceLine("", low, high)), forTwo, checked = checked),
    )

    private val surrey = GeoPoint(49.1913, -122.8490)

    private fun event(id: String, day: Int, price: String?, topics: Set<Topic> = setOf(Topic.Music)) =
        CityEvent(id, id, "", topics, start = LocalDate(2027, 1, day), end = LocalDate(2027, 1, day), startTime = "19:30", price = price, url = "https://example.org", source = "Test", point = far)

    private val search = Search(
        listOf(idea("beach", Activity.Beach, 0), idea("lesson", Activity.Surf, 150), idea("summer", Activity.Paddling, 40, months = setOf(7)), idea("market", Activity.Market, 10, hours = "Sa 10:00-14:00")),
        listOf(trip("tofino", TripTag.Surf, 403, 833, 2), trip("river", TripTag.Surf, 243, 582, 2), trip("cabin", TripTag.Hiking, 100, 200, 1, forTwo = true)),
        listOf(event("jazz", 15, "$20 to $30"), event("secret", 16, null), event("festival", 20, "Free")),
    )

    private fun ids(hits: List<Hit>) = hits.map { it.id }

    @Test
    fun surfingForAHundredDollarsShowsTheClosest() {
        val found = search.find(SearchQuery(maxPrice = 100, activities = setOf(Activity.Surf)), today)
        assertEquals(emptyList(), found.fits)
        assertEquals(listOf("lesson", "river", "tofino"), ids(found.closest))
        // 75 to 150 for the lesson, and a fare there and back.
        assertEquals(81..157, found.closest.first().total)
        assertEquals(listOf(0, 143, 303), found.closest.map { it.over(100) })
    }

    @Test
    fun aBudgetPutsTheClosestToItFirst() {
        assertEquals(listOf("cabin", "jazz", "market", "festival", "beach").take(3), ids(search.find(SearchQuery(maxPrice = 110), today).fits).filter { it != "summer" }.take(3))
        assertEquals(listOf("jazz"), ids(search.find(SearchQuery(minPrice = 30, maxPrice = 40), today).fits).filter { it != "summer" })
    }

    @Test
    fun unknownPricesAreNeverHidden() {
        val found = search.find(SearchQuery(maxPrice = 50, activities = setOf(Activity.Music)), today)
        assertEquals(listOf("jazz", "festival"), ids(found.fits))
        assertEquals(listOf("secret"), ids(found.unpriced))
        assertNull(found.unpriced.single().total)
    }

    @Test
    fun datesMatchSeasonsOpeningDaysAndNights() {
        fun on(from: Int, to: Int) = ids(search.find(SearchQuery(from = LocalDate(2027, 1, from), to = LocalDate(2027, 1, to)), today).let { it.fits + it.unpriced }).toSet()
        assertEquals(setOf("beach", "lesson", "jazz"), on(15, 15))
        // A Saturday brings the market, and one night away becomes possible.
        assertEquals(setOf("beach", "lesson", "jazz", "secret", "market", "cabin"), on(15, 16))
        assertEquals(on(15, 16), on(16, 15))
        val july = search.find(SearchQuery(from = LocalDate(2027, 7, 1), to = LocalDate(2027, 7, 3)), today)
        assertTrue("summer" in ids(july.fits) && "jazz" !in ids(july.fits))
        val shut = Search(listOf(idea("shut", Activity.Cosy, 0, closed = setOf(today))), emptyList(), emptyList())
        assertEquals(emptyList(), shut.find(SearchQuery(from = today, to = today), today).fits)
    }

    @Test
    fun allGivenFiltersMustFit() {
        assertEquals(listOf("jazz"), ids(search.find(SearchQuery("jazz", 10, 60, setOf(SearchArea.Vancouver), LocalDate(2027, 1, 15), LocalDate(2027, 1, 15), setOf(Activity.Music)), today).fits))
        assertEquals(emptyList(), ids(search.find(SearchQuery("jazz", areas = setOf(SearchArea.Island)), today).fits))
        assertEquals(setOf("tofino", "river", "cabin"), ids(search.find(SearchQuery(areas = setOf(SearchArea.Island)), today).fits).toSet())
    }

    @Test
    fun areasMatchTheMap() {
        val known = mapOf(
            GeoPoint(49.2856, -123.1115) to SearchArea.Vancouver, GeoPoint(49.2995, -123.13) to SearchArea.Vancouver, GeoPoint(49.2694, -123.2594) to SearchArea.Vancouver,
            GeoPoint(49.3103, -123.0808) to SearchArea.NorthShore, GeoPoint(49.3357, -122.9386) to SearchArea.NorthShore, GeoPoint(49.3343, -123.2615) to SearchArea.NorthShore,
            GeoPoint(49.2142, -123.1873) to SearchArea.Metro, GeoPoint(49.2399, -122.9669) to SearchArea.Metro, GeoPoint(49.3145, -122.924) to SearchArea.Metro,
            GeoPoint(49.7015, -123.1558) to SearchArea.SeaToSky, GeoPoint(50.3697, -122.4993) to SearchArea.SeaToSky, GeoPoint(49.3795, -123.3313) to SearchArea.Coast,
            GeoPoint(48.854, -123.5) to SearchArea.Coast, GeoPoint(48.423, -123.368) to SearchArea.Island, GeoPoint(49.6185, -125.032) to SearchArea.Island,
            GeoPoint(49.2992, -121.7846) to SearchArea.Valley,
        )
        known.forEach { (point, area) -> assertEquals(area, SearchArea.of(point), "$point") }
    }

    @Test
    fun faresFollowTheZones() {
        assertEquals(0..0, Search.fare(Geo.DOWNTOWN, GeoPoint(49.2838, -123.1204)))
        assertEquals(6..7, Search.fare(Geo.DOWNTOWN, far))
        assertEquals(6..10, Search.fare(Geo.DOWNTOWN, GeoPoint(49.3103, -123.0808)))
        assertEquals(6..13, Search.fare(Geo.DOWNTOWN, GeoPoint(49.0525, -122.8837)))
        // A shuttle takes no transit ticket, so getting to it costs extra from further away.
        val shuttle = listOf(trip("snow", TripTag.Snow, 40, 42, mode = TravelMode.Shuttle))
        assertEquals(40..42, Search(emptyList(), shuttle, emptyList()).find(SearchQuery(), today).fits.single().total)
        assertEquals(46..49, Search(emptyList(), shuttle, emptyList(), far).find(SearchQuery(), today).fits.single().total)
    }

    @Test
    fun aWishPointsOutOnlyWhatIsNew() {
        fun found(vararg events: CityEvent) = Search(emptyList(), emptyList(), events.toList()).find(SearchQuery(maxPrice = 50, activities = setOf(Activity.Music)), today)
        val before = found(event("jazz", 15, "$20"), event("secret", 16, null))
        val wish = Wish("wish-1", SearchQuery(maxPrice = 50, activities = setOf(Activity.Music)))
        // What was there when the wish was made is not news.
        assertEquals(emptyList(), wish.news(before))
        val looked = wish.looked(before)
        assertEquals(emptyList(), looked.news(before))
        // The next date of a weekly event has another id, but it is the same event.
        val week = found(event("jazz", 22, "$20").copy(id = "jazz-22"), event("secret", 16, null), event("choir", 23, "$15"))
        assertEquals(listOf("choir"), looked.news(week).map { it.name })
        // A price that turns up and fits is worth hearing about, and one that gets too high is not.
        assertEquals(listOf("secret"), looked.news(found(event("secret", 16, "$30"))).map { it.name })
        assertEquals(emptyList(), looked.news(found(event("secret", 16, "$300"))))
        // A site that is down for a day does not make its events new again.
        assertEquals(emptyList(), looked.looked(found()).news(before))
        assertEquals(looked, looked.looked(before))
        assertEquals(looked, Api.json.decodeFromString(Wish.serializer(), Api.json.encodeToString(Wish.serializer(), looked)))
    }

    @Test
    fun daysThatHavePassedFindNothing() {
        val past = SearchQuery(from = LocalDate(2027, 1, 12), to = LocalDate(2027, 1, 10))
        assertTrue(past.isOver(today))
        assertEquals(emptyList(), search.find(past, today).let { it.fits + it.unpriced + it.closest })
        assertTrue(!past.isOver(LocalDate(2027, 1, 12)) && !SearchQuery(from = LocalDate(2027, 1, 1)).isOver(today) && !SearchQuery().isOver(today))
    }

    @Test
    fun wordsFindWhatTheAppCallsIt() {
        fun found(words: String) = ids(search.find(SearchQuery(words), today).let { it.fits + it.unpriced }).toSet()
        assertEquals(setOf("lesson", "tofino", "river"), found("surfing"))
        assertEquals(setOf("market"), found("Markets"))
        assertEquals(emptySet(), found("musing"))
        // The area counts even where the venue is shown.
        val show = event("show", 15, "$10").copy(venue = "Roundhouse", area = "Yaletown", point = null)
        assertEquals("Roundhouse", Search(emptyList(), emptyList(), listOf(show)).find(SearchQuery("yaletown"), today).fits.single().area)
    }

    @Test
    fun anEventIsFoundByItsTown() {
        fun at(area: String?, price: String? = "Free") = event("e", 15, price).copy(area = area, point = null)
        fun one(event: CityEvent, area: SearchArea? = null) = Search(emptyList(), emptyList(), listOf(event)).find(SearchQuery(areas = setOfNotNull(area)), today).fits.singleOrNull()
        // Three zones away, so free entry still costs the way there.
        assertEquals(6..13, one(at("Coquitlam"), SearchArea.Metro)?.total)
        assertNull(one(at("Coquitlam"), SearchArea.Metro)?.minutes)
        // Somewhere in town: next door or a ticket away.
        assertEquals(0..7, one(at("Vancouver"), SearchArea.Vancouver)?.total)
        // TransLink does not go there, and nobody knows where the other one is. Then the total says so.
        assertNull(one(at("Squamish"), SearchArea.SeaToSky)!!.travel)
        assertNull(one(at(null))!!.travel)
        assertNull(one(at(null), SearchArea.Vancouver))
    }

    @Test
    fun aSeriesIsJudgedByItsBestDate() {
        val series = listOf(event("friday", 15, "$80"), event("saturday", 16, "$20"), event("sunday", 17, "$20"), event("monday", 18, null)).map { it.copy(name = "Revue") }
        val found = Search(emptyList(), emptyList(), series).find(SearchQuery(maxPrice = 50), today)
        assertEquals(listOf("saturday"), ids(found.fits))
        assertEquals(1, found.fits.single().moreDates)
        assertEquals(emptyList(), found.unpriced + found.closest)
        assertEquals(listOf("friday"), ids(Search(emptyList(), emptyList(), series.take(1)).find(SearchQuery(maxPrice = 50), today).closest))
    }

    @Test
    fun holidaysAreNotOrdinaryDays() {
        val christmas = SearchQuery(from = LocalDate(2026, 12, 25), to = LocalDate(2026, 12, 25))
        val ideas = listOf(idea("gallery", Activity.Culture, 10, hours = "Tu-Sa 10:00-17:00"), idea("diner", Activity.Food, 10, hours = "24/7"), idea("beach", Activity.Beach, 0))
        assertEquals(setOf("diner", "beach"), ids(Search(ideas, emptyList(), emptyList()).find(christmas, checked).fits).toSet())
        assertEquals(3, Search(ideas, emptyList(), emptyList()).find(christmas.copy(to = LocalDate(2026, 12, 29)), checked).fits.size)
    }

    @Test
    fun aTripIsPricedFromHome() {
        fun priced(trip: Trip, from: GeoPoint) = Search(emptyList(), listOf(trip), emptyList(), from).find(SearchQuery(), today).fits.single().total
        fun with(id: String, mode: TravelMode, vararg lines: PriceLine) = trip(id, TripTag.Hiking, 0, 0, mode = mode).let { it.copy(price = it.price!!.copy(lines = lines.toList())) }
        val bus = with("cove", TravelMode.Bus, PriceLine("TransLink bus, 1 zone each way", 6, 7), PriceLine("Museum", 10, 10))
        assertEquals(16..17, priced(bus, Geo.DOWNTOWN))
        // The same ticket has to cover three zones from there.
        assertEquals(16..23, priced(bus, surrey))
        val coach = with("squamish", TravelMode.Bus, PriceLine("YVR Skylynx coach, return", 42, 46))
        assertEquals(42..46, priced(coach, Geo.DOWNTOWN))
        assertEquals(48..59, priced(coach, surrey))
        assertEquals(50..75, priced(with("bay", TravelMode.Car, PriceLine("Car share for a day, half each", 50, 75)), surrey))
    }

    @Test
    fun reversedPricesMeanTheSameRange() =
        assertEquals(search.find(SearchQuery(minPrice = 20, maxPrice = 160), today), search.find(SearchQuery(minPrice = 160, maxPrice = 20), today))

    @Test
    fun aVeryBroadWishForgetsNothingItShows() {
        val many = (1..1100).map { event("e$it", 15, "$5").copy(name = "Night no$it") }
        val found = Search(emptyList(), emptyList(), many).find(SearchQuery(), today)
        assertEquals(1100, found.fits.size)
        assertEquals(emptyList(), Wish("w", SearchQuery()).looked(found).news(found))
    }

    @Test
    fun aQueryCanBeKept() {
        val query = SearchQuery("surf", 10, 100, setOf(SearchArea.Island), today, null, setOf(Activity.Surf))
        assertEquals(query, Api.json.decodeFromString(SearchQuery.serializer(), Api.json.encodeToString(SearchQuery.serializer(), query)))
    }
}
