package tech.hookin.vancsplora.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.time.measureTime
import kotlinx.datetime.LocalDate
import kotlinx.serialization.SerializationException
import tech.hookin.vancsplora.model.*

class SourcesTest {
    private val metro = Metro.load()

    // ---- Weather and surf ----

    @Test
    fun weather() {
        val weather = readWeather(sample("weather.json").byteInputStream())
        assertEquals(4.8, weather.temperature)
        assertEquals(Sky.Cloudy, weather.sky)
        assertEquals(5.7 to 0.5, weather.high to weather.low)
        assertEquals(10, weather.rainChance)
        assertEquals(Instant.parse("2026-12-20T19:30:00Z"), weather.updated)
        // The hour that is running counts, the ones before do not.
        assertEquals(listOf("2026-12-20T19:00:00Z", "2026-12-20T20:00:00Z"), weather.hours.map { "${it.at}" })
        assertEquals(HourForecast(Instant.parse("2026-12-20T20:00:00Z"), 5.1, Sky.Rain, 80, 1.2), weather.hours.last())
        assertTrue("Open-Meteo.com" in weather.source && "CC BY 4.0" in weather.source)
        assertFailsWith<SerializationException> { readWeather("""{"error":true,"reason":"busy"}""".byteInputStream()) }
    }

    @Test
    fun surf() {
        val waves = readSeaPoints(sample("marine.json").byteInputStream())
        val wind = readSeaPoints(sample("wind.json").byteInputStream())
        val reports = surfReports(waves, wind)
        assertEquals(listOf("tofino", "ucluelet", "jordan-river", "sombrio"), reports.map { it.spotId })
        val tofino = reports.first()
        assertEquals(3.14, tofino.waveHeight)
        assertEquals(12.75, tofino.wavePeriod)
        assertEquals("W" to "N", tofino.swellFrom to tofino.windFrom)
        assertEquals(12.6, tofino.windSpeed)
        assertEquals(9.2, tofino.waterTemperature)
        assertFailsWith<FetchProblem> { surfReports(waves.drop(1), wind) }
    }

    @Test
    fun directions() = assertEquals(listOf("N", "N", "NE", "S", "NW"), listOf(0.0, 359.0, 45.0, 180.0, 315.0).map(::compass))

    // ---- Events ----

    @Test
    fun events() {
        val today = LocalDate(2026, 12, 20)
        val found = readEvents(sample("ticketmaster.json").byteInputStream()).embedded!!.events.mapNotNull { cityEvent(it, today) }
        val events = tidyEvents(found, emptySet())
        // Cancelled, undated and repeated ones are gone, and the soonest comes first.
        assertEquals(listOf("Holiday Skate Show", "The Example Band"), events.map { it.name })
        val (show, concert) = events
        assertEquals(setOf(Topic.Arts, Topic.Family, Topic.Seasonal), show.topics)
        assertEquals(LocalDate(2026, 12, 28), show.end)
        assertNull(show.startTime)
        assertEquals(setOf(Topic.Music), concert.topics)
        assertEquals("19:30", concert.startTime)
        assertEquals("$45.50 to $120", concert.price)
        assertEquals("Example Theatre" to "Vancouver", concert.venue to concert.area)
        assertEquals("https://www.ticketmaster.ca/event/1100000000000001", concert.url)
        assertEquals("Rock, Pop", concert.summary)
    }

    // ---- Places ----

    @Test
    fun places() {
        val places = readPlaces(sample("overpass.json").byteInputStream(), metro)
        assertTrue(places.size >= 8, "${places.size}")
        assertTrue(places.all { it.source == "OpenStreetMap" && it.city in metro.names && it.name.isNotBlank() && it.category != null })
        assertTrue(places.all { it.url == null || it.url!!.startsWith("http") })
        assertTrue(places.any { it.openingHours != null } && places.any { it.address != null })
        assertTrue(places.map { it.kind }.toSet().size >= 5)
    }

    @Test
    fun halfAnAnswerIsRefused() {
        assertFailsWith<FetchProblem> {
            readPlaces("""{"elements":[],"remark":"runtime error: Query timed out"}""".byteInputStream(), metro)
        }
        val page = assertFailsWith<FetchProblem> { readPlaces("<?xml version=\"1.0\"?><html>runtime error</html>".byteInputStream(), metro) }
        assertEquals(BUSY, page.message)
    }

    private fun element(vararg tags: Pair<String, String>, lat: Double = 49.2827, lon: Double = -123.1207) =
        Element("node", 1, lat, lon, tags = mapOf(*tags))

    private fun one(vararg tags: Pair<String, String>) = place(element(*tags), metro)

    @Test
    fun closedPrivateAndUnnamedPlacesAreLeftOut() {
        assertNotNull(one("name" to "A", "shop" to "books"))
        assertNull(one("shop" to "books"))
        assertNull(one("name" to "  ", "shop" to "books"))
        assertNull(one("name" to "A", "disused:shop" to "books"))
        assertNull(one("name" to "A", "shop" to "books", "disused" to "yes"))
        assertNull(one("name" to "A", "shop" to "books", "abandoned" to "yes"))
        assertNull(one("name" to "A", "shop" to "vacant"))
        assertNull(one("name" to "A", "shop" to "books", "opening_hours" to "closed"))
        assertNull(one("name" to "A", "leisure" to "swimming_pool", "access" to "private"))
        assertNull(place(element("name" to "A", "shop" to "books", lat = 48.99, lon = -122.74), metro))
    }

    @Test
    fun fieldsAreCleaned() {
        val shop = one(
            "name" to " Book\u0000s  &\nCo ", "shop" to "books", "addr:street" to "Main Street", "addr:housenumber" to "12", "addr:unit" to "3",
            "website" to "javascript:alert(1)", "phone" to "+1 604 555 0100;+1 604 555 0101", "email" to "someone@example.com",
        )!!
        assertEquals("Book s & Co", shop.name)
        assertEquals("Bookshop", shop.category)
        assertEquals("3-12 Main Street", shop.address)
        assertEquals("+1 604 555 0100", shop.phone)
        assertNull(shop.url)
        assertEquals("osm-n1", shop.id)
        for (bad in listOf("ftp://example.com", "https://user@example.com", "https://localhost/", "www.example.com", "//example.com", "data:text/html,x")) {
            assertNull(webAddress(bad), bad)
        }
        assertEquals("https://example.com/a?b=c", webAddress(" https://example.com/a?b=c "))
    }

    @Test
    fun kindsAndCategories() {
        fun sorted(vararg tags: Pair<String, String>) = sort(mapOf(*tags))
        assertEquals(PlaceKind.Food to "Japanese restaurant", sorted("amenity" to "restaurant", "cuisine" to "japanese;sushi"))
        assertEquals(PlaceKind.Food to "Takeaway: pizza", sorted("amenity" to "fast_food", "cuisine" to "pizza"))
        assertEquals(PlaceKind.Food to "Café", sorted("amenity" to "cafe", "shop" to "bakery"))
        assertEquals(PlaceKind.Shop to "Pharmacy", sorted("amenity" to "pharmacy", "shop" to "chemist"))
        assertEquals(PlaceKind.Shop to "Garden furniture shop", sorted("shop" to "garden_furniture"))
        assertEquals(PlaceKind.Rink to "Ice rink", sorted("leisure" to "sports_centre", "sport" to "ice_hockey;ice_skating"))
        assertEquals(PlaceKind.Pool to "Swimming pool", sorted("leisure" to "sports_centre", "sport" to "swimming"))
        assertNull(sorted("leisure" to "sports_centre", "sport" to "tennis"))
    }

    @Test
    fun citiesComeFromTheBoundary() {
        fun city(lat: Double, lon: Double, written: String? = null) = metro.city(lat, lon, written)
        assertEquals("Vancouver", city(49.2827, -123.1207, "Burnaby"))
        assertEquals("Burnaby", city(49.2260, -122.9990))
        assertEquals("Richmond", city(49.1666, -123.1364))
        assertEquals("Surrey", city(49.1890, -122.8480))
        assertEquals("North Vancouver", city(49.3110, -123.0790))
        assertEquals("North Vancouver", city(49.3390, -123.0360))
        assertEquals("Langley", city(49.1040, -122.6600))
        // UBC is in no municipality.
        assertEquals("Vancouver", city(49.2606, -123.2460))
        assertEquals("UBC", metro.area(49.2606, -123.2460))
        assertNull(metro.area(49.2827, -123.1207))
        // Abbotsford, Bellingham, Nanaimo.
        assertNull(city(49.0504, -122.3045))
        assertNull(city(48.7519, -122.4787))
        assertNull(city(49.1659, -123.9401))
    }

    @Test
    fun theSameShopTwiceBecomesOne() {
        fun at(id: String, lat: Double, hours: String? = null) =
            Place(id, "Corner Books", PlaceKind.Shop, "Bookshop", city = "Vancouver", lat = lat, lon = -123.1, openingHours = hours, source = "OpenStreetMap")
        val left = withoutDoubles(listOf(at("a", 49.28), at("b", 49.2801, "Mo-Su 09:00-17:00"), at("c", 49.29)))
        assertEquals(setOf("b", "c"), left.map { it.id }.toSet())
    }

    // ---- Search ----

    private fun shop(id: String, name: String, category: String? = "Shop", city: String = "Vancouver", area: String? = null, kind: PlaceKind = PlaceKind.Shop) =
        Place(id, name, kind, category, area = area, city = city, source = "OpenStreetMap")

    private val index = PlaceIndex(
        listOf(
            shop("1", "The Tea House", "Restaurant", kind = PlaceKind.Food), shop("2", "Tea"), shop("3", "Teatro Café", area = "Kitsilano"),
            shop("4", "Leaves", "Tea shop"), shop("5", "Steam Works", "Bicycle shop", "Burnaby"), shop("6", "Murchie's Tea"),
            shop("7", "Tim Hortons", "Café", "Port Coquitlam", kind = PlaceKind.Food),
        ).shuffled(),
    )

    private fun ids(q: String, kind: PlaceKind? = null, city: String? = null, offset: Int = 0, limit: Int = 50) =
        index.search(q, kind, city, offset, limit).items.map { it.id }

    @Test
    fun namesComeFirstThenCategoryAndArea() {
        assertEquals(listOf("2", "3", "6", "1", "5", "4"), ids("tea"))
        assertEquals(listOf("2", "3", "6", "1", "5", "4"), ids("  TÉA "))
        assertEquals(listOf("3"), ids("kitsilano"))
        assertEquals(listOf("3"), ids("teatro cafe"))
        assertEquals(listOf("6"), ids("murchies"))
        assertEquals(listOf("7"), ids("tim hortons port coquitlam"))
        assertEquals(listOf("5"), ids("bike"))
        assertEquals(emptyList(), ids("?!"))
        assertEquals(emptyList(), ids("zzz"))
    }

    @Test
    fun filtersAndPages() {
        assertEquals(7, ids("").size)
        assertEquals(listOf("1"), ids("tea", PlaceKind.Food))
        assertEquals(listOf("5"), ids("", city = "burnaby"))
        assertEquals(emptyList(), ids("", city = "Atlantis"))
        assertEquals(ids("tea"), (0..5).flatMap { ids("tea", offset = it, limit = 1) })
        assertEquals(6, index.search("tea", null, null, 4, 1).total)
        assertEquals(emptyList(), ids("tea", offset = 100))
    }

    @Test
    fun fastEnoughForFortyThousand() {
        val words = listOf("Maple", "Harbour", "Cedar", "Golden", "Little", "Café", "Market", "Corner", "Pacific", "Sushi")
        val many = PlaceIndex(List(40_000) { i -> shop("$i", "${words[i % 10]} ${words[i / 10 % 10]} $i", "Corner store") })
        repeat(20) { many.search("pacific market", null, null, 0, 30) }
        val time = measureTime { repeat(20) { many.search("pacific market", null, null, 0, 30) } } / 20
        // About 5 ms on a desktop. The wide margin is for a busy build machine.
        assertTrue(time.inWholeMilliseconds < 150, "$time")
    }
}
