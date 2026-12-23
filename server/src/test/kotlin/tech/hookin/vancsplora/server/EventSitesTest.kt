package tech.hookin.vancsplora.server

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.serialization.builtins.serializer
import tech.hookin.vancsplora.model.CityEvent
import tech.hookin.vancsplora.model.Topic

class EventSitesTest {
    private val today = LocalDate(2026, 12, 23)
    private fun site(id: String) = SITES.first { it.id == id }
    private fun List<Found>.shown(id: String) = mapNotNull { cityEvent(it, site(id), today) }

    // ---- Calendars ----

    @Test
    fun readsACalendar() {
        val events = readCalendar(sample("calendar.ics")).shown("nature-vancouver")
        assertEquals(3, events.size, "$events")
        val (fish, party, lights) = events
        assertEquals("Small Fish, Big Impact: Mapping And Protecting Bc's Forage Fish Habitat", fish.name)
        assertEquals("Beach spawning forage fish may be small, but they matter ; a lot.", fish.summary)
        assertEquals("19:30" to "21:00", fish.startTime to fish.endTime)
        assertEquals("Free", fish.price)
        assertEquals("Hall", fish.venue)
        assertTrue(Topic.Outdoors in fish.topics && Topic.Free in fish.topics)
        // 03:30 UTC is the evening before in Vancouver, and a party past midnight is one evening.
        assertEquals(LocalDate(2026, 12, 29), party.start)
        assertEquals(party.start, party.end)
        assertEquals("20:30" to "02:00", party.startTime to party.endTime)
        assertEquals("Late party - with \"friends\"", party.name)
        assertEquals("$15 to $32.50", party.price)
        assertEquals(LocalDate(2026, 12, 24) to LocalDate(2026, 12, 26), lights.start to lights.end)
        assertNull(lights.startTime)
    }

    @Test
    fun aWebPageInsteadOfACalendarIsAProblem() {
        assertFailsWith<FetchProblem> { readCalendar("<!DOCTYPE html><html>Moved</html>") }
        assertEquals(emptyList(), readCalendar("BEGIN:VCALENDAR\r\nEND:VCALENDAR\r\n"))
    }

    // ---- Libraries ----

    @Test
    fun readsALibraryFeed() {
        fun names(xml: String) = readLibrary(xml.byteInputStream()).shown("vpl").map { it.name }
        // The clinic is cancelled and the third one is online.
        assertEquals(listOf("Family Stay and Play"), names(sample("library.xml")))
        assertEquals(emptyList(), names(sample("library.xml").replace("is_full>false", "is_full>true")))
        val events = readLibrary(sample("library.xml").replace("is_cancelled>true", "is_cancelled>false").byteInputStream()).shown("vpl")
        assertEquals(listOf("Family Stay and Play", "Drop-in Resume Clinic"), events.map { it.name })
        val play = events[0]
        assertEquals("Family Stay and Play", play.name)
        assertEquals("09:30" to "11:30", play.startTime to play.endTime)
        assertEquals("West Point Grey Branch", play.venue)
        assertEquals(49.2637, play.point!!.lat, 0.001)
        assertTrue(Topic.Family in play.topics && Topic.Free in play.topics)
        assertFalse('<' in play.summary)
        assertFalse(Topic.Family in events[1].topics)
    }

    @Test
    fun xmlCannotReadFilesOrBlowUp() {
        val file = Files.createTempFile("secret", ".txt").also { Files.writeString(it, "SECRET") }
        val nasty = """<?xml version="1.0"?><!DOCTYPE rss [<!ENTITY x SYSTEM "${file.toUri()}">]><rss><channel><item><title>&x;</title></item></channel></rss>"""
        val read = runCatching { readLibrary(nasty.byteInputStream()) }
        assertFalse(read.getOrNull().orEmpty().any { "SECRET" in it.name.orEmpty() })
        assertFailsWith<FetchProblem> { readLibrary("<rss><item>".byteInputStream()) }
        Files.delete(file)
    }

    // ---- Pages ----

    private fun page(vararg json: String) = json.joinToString("", "<html>", "</html>") { "<script type=\"application/ld+json\">$it</script>" }

    @Test
    fun readsEventDataInAPage() {
        val events = readPage(
            page(
                """{"@type":"Event","name":"Mochitsuki &amp; Friends","url":"https://tourismburnaby.com/events/m/","startDate":"2026-12-29T11:00-7:00","endDate":"2026-12-29T15:00-7:00","description":"<p>Pound rice cakes with us.</p> <p>Admission is free!</p>","location":{"name":"Nikkei Centre","address":"6688 Southoaks"},"offers":{"price":"0"}}""",
                "{ broken",
                """{"@graph":[{"@type":"WebPage"},{"@type":["MusicEvent"],"name":"Jazz","url":"https://tourismburnaby.com/events/j/","startDate":"2027-01-02","offers":[{"price":"25","priceCurrency":"CAD"}]}]}""",
                """{"@type":"Event","name":"Gone","url":"https://tourismburnaby.com/events/g/","startDate":"2027-01-02","eventStatus":"https://schema.org/EventCancelled"}""",
            ),
        ).shown("burnaby")
        assertEquals(listOf("Mochitsuki & Friends", "Jazz"), events.map { it.name })
        assertEquals("Free", events[0].price)
        assertEquals("Pound rice cakes with us.", events[0].summary)
        assertEquals("11:00", events[0].startTime)
        assertEquals("$25", events[1].price)
        assertTrue(Topic.Music in events[1].topics)
        assertFailsWith<FetchProblem> { readPage("<html>New design</html>") }
    }

    @Test
    fun onlyRealPricesCount() {
        assertEquals("$18 to $25", priceWords("Tickets are $25, students $18."))
        assertNull(priceWords("Win a $100 gift card at the mall"))
        assertEquals("Free", priceWords("Come by. Free admission!"))
        assertEquals("Free", priceWords("Cost: $0"))
        assertNull(priceWords("Feel free to bring a chair"))
    }

    @Test
    fun summariesBeginWhereTheTextDoes() {
        fun summary(name: String, text: String, place: String? = null) = assertNotNull(
            cityEvent(Found(name, text, "2026-12-30T19:00", null, "https://example.org/a", place), SITES.first { it.id == "roundhouse" }, LocalDate(2026, 12, 23)),
        ).summary
        assertEquals("Paintings from ten years of work.", summary("Free in the Chaos", "October 3 - January 4 Free in the Chaos Annex Paintings from ten years of work.", "Annex"))
        assertEquals("Ian Asher has exploded onto the music scene.", summary("Ian Asher", "Ian Asher has exploded onto the music scene."))
        assertEquals("Main Hall Sat Jan 23, 8pm Tickets: $17", summary("Lunch", "Main HallSat Jan 23, 8pmTickets: $17"))
        assertEquals("$17", priceWords("Main HallSat Jan 23, 8pmTickets: $17"))
        assertEquals("Meet here: by the lake house.", summary("Walk", "Meet here: https://maps.example/abc by the lake house."))
    }

    @Test
    fun namesKeepTheirLetters() {
        assertEquals("nec\u0027a\u0027mat ct Strathcona".replace("c\u0027", "c"), plainText("n\u0259\u0301c\u0313a\u0294mat ct Strathcona"))
        assertEquals("Café Müller", plainText("Caf&eacute; M&#252;ller 🎉"))
    }

    @Test
    fun hostileTextIsHarmless() {
        val name = "&lt;script&gt;alert(1)&lt;/script&gt;Show\u202E\u0000" + "x".repeat(5_000)
        val event = cityEvent(Found(name, "&amp;lt;b&amp;gt;Hi", "2026-12-30", null, "https://pne.ca/event/x"), site("pne"), today)!!
        assertFalse('<' in event.name || '\u202E' in event.name || event.name.length > 140, event.name)
        assertFalse('<' in event.summary, event.summary)
        assertNull(cityEvent(Found("Show", null, "2026-13-45", null, "https://pne.ca/event/x"), site("pne"), today))
        assertNull(cityEvent(Found("Show", null, "2026-12-30", null, "https://user:pw@pne.ca/"), site("pne"), today))
        assertNull(cityEvent(Found("Show", null, "2029-12-30", null, "https://pne.ca/"), site("pne"), today))
    }

    // ---- Manners ----

    @Test
    fun followsRobotsRules() {
        val rules = Robots.parse("User-agent: *\nDisallow: /wp-admin/\nDisallow: /*?add=\nAllow: /wp-admin/ok\nDisallow: /*.pdf$\n\nUser-agent: badbot\nDisallow: /")
        assertTrue(rules.allows("/events/?ical=1"))
        assertFalse(rules.allows("/wp-admin/x"))
        assertTrue(rules.allows("/wp-admin/ok"))
        assertFalse(rules.allows("/shop?add=1"))
        assertFalse(rules.allows("/a.pdf"))
        assertTrue(rules.allows("/a.pdf?x"))
        val named = Robots.parse("User-agent: *\nDisallow:\nUser-agent: VancsploraServer\nUser-agent: other\nDisallow: /events")
        assertFalse(named.allows("/events/"))
        assertTrue(Robots.parse("<html>nothing here</html>").allows("/events/"))
        assertFalse(Robots.parse("User-agent: *\nDisallow: /").allows("/"))
    }

    @Test
    fun asksForTheRulesFirstAndObeysThem() = runBlocking {
        val asked = mutableListOf<String>()
        fun sites(robots: String, status: HttpStatusCode = HttpStatusCode.OK) = EventSites(
            Outbound(MockEngine { request ->
                asked += request.url.encodedPath
                if (request.url.encodedPath == "/robots.txt") respond(robots, status) else respond(sample("calendar.ics"))
            }),
            FixedClock(Instant.parse("2026-12-23T20:00:00Z")),
        )
        assertEquals(3, sites("User-agent: *\nDisallow: /private").events(site("nature-vancouver")).size)
        assertEquals(listOf("/robots.txt", "/events/"), asked)
        asked.clear()
        assertFailsWith<FetchProblem> { sites("User-agent: *\nDisallow: /events").events(site("nature-vancouver")) }
        assertEquals(listOf("/robots.txt"), asked)
        assertEquals(3, sites("none", HttpStatusCode.NotFound).events(site("nature-vancouver")).size)
        assertFailsWith<FetchProblem> { sites("down", HttpStatusCode.ServiceUnavailable).events(site("nature-vancouver")) }
        Unit
    }

    /** Some sites link to pages about something else, and one of those must not cost us the rest. */
    @Test
    fun oneBadPageDoesNotSpoilTheRest() = runBlocking {
        fun show(name: String) = page("""{"@type":"Event","name":"$name","startDate":"2026-12-29T19:00","url":"https://viff.org/whats-on/$name/"}""")
        fun viff(vararg broken: String) = EventSites(
            Outbound(MockEngine { request ->
                when (val path = request.url.encodedPath) {
                    "/robots.txt" -> respond("")
                    "/whats-on/" -> respond("""<a href="/whats-on/one/"></a><a href="https://viff.org/whats-on/two/"></a><a href="/whats-on/three/"></a>""")
                    else -> path.trim('/').substringAfter('/').let { if (it in broken) respond("gone", HttpStatusCode.NotFound) else respond(show(it)) }
                }
            }),
            FixedClock(Instant.parse("2026-12-23T20:00:00Z")),
        )
        // The empty robots.txt forbids nothing.
        assertEquals(listOf("one", "two", "three"), viff().events(site("viff")).map { it.name })
        assertEquals(listOf("one", "three"), viff("two").events(site("viff")).map { it.name })
        assertFailsWith<FetchProblem> { viff("one", "two").events(site("viff")) }
        Unit
    }

    @Test
    fun anEventElsewhereIsNotAtTheHouse() {
        fun found(place: String?) = cityEvent(Found("Show", "A show.", "2026-12-30T19:00", null, "https://example.org/a", place), site("dance-centre"), today)!!
        assertEquals("Downtown" to true, found(null).let { it.area to (it.point != null) })
        assertEquals("Downtown" to true, found("Scotiabank Dance Centre").let { it.area to (it.point != null) })
        assertEquals(null to false, found("Shadbolt Centre, Burnaby").let { it.area to (it.point != null) })
        // This one speaks for all of Coquitlam.
        assertEquals("Coquitlam", cityEvent(Found("Lights", "", "2026-12-30", null, "https://example.org/a", "Lafarge Lake"), site("coquitlam"), today)!!.area)
    }

    @Test
    fun quotesOneWholeSentence() {
        fun summary(text: String) = cityEvent(Found("Show", text, "2026-12-30T19:00", null, "https://example.org/a"), site("dance-centre"), today)!!.summary
        assertEquals("Experience Bach's St. Matthew Passion with J. Smith.", summary("Experience Bach's St. Matthew Passion with J. Smith. Tickets at the door."))
        assertEquals("Come to the hall at 5.", summary("Come to the hall at 5. Bring friends."))
    }

    @Test
    fun oneListWithoutDoubles() {
        fun event(id: String, name: String, source: String, venue: String? = null, time: String? = null) =
            CityEvent(id, name, "", emptySet(), LocalDate(2026, 12, 28), LocalDate(2026, 12, 28), time, venue = venue, url = "https://x.ca", source = source)
        val old = event("tm-2", "Old", "Ticketmaster").copy(start = LocalDate(2026, 12, 1), end = LocalDate(2026, 12, 1))
        val list = combined(
            listOf(
                listOf(event("tm-1", "Festival of Lights", "Ticketmaster", "VanDusen Garden", "17:00"), old),
                listOf(event("a", "The Festival of Lights 2026", "Garden", "VanDusen Botanical Garden", "17:00"), event("a2", "Festival of Lights", "Garden")),
                listOf(event("b", "Story time", "Vancouver", "Kitsilano", "10:30"), event("c", "Story time", "Vancouver", "Kerrisdale", "10:30")),
                listOf(event("d", "Story time", "Richmond", "Ironwood", "10:30"), event("e", "Story time", "Richmond", "Kitsilano", "14:00")),
            ),
            today,
        )
        // Two branches, or two cities, may well offer the same thing at the same time.
        assertEquals(listOf("tm-1", "b", "c", "d", "e"), list.map { it.id })
    }

    // ---- The clock ----

    /** Vancouver is on UTC-7 all year, so the hour in Germany where the server stands moves, and this one must not. */
    @Test
    fun refreshesAtVancouverTimes() {
        val times = listOf(LocalTime(6, 0), LocalTime(12, 0), LocalTime(19, 0))
        val before = java.util.TimeZone.getDefault()
        try {
            for (zone in listOf("Europe/Berlin", "America/Vancouver", "Asia/Tokyo")) {
                java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(zone))
                val feed = Feed("x", Int.serializer(), Files.createTempDirectory("feed"), every = 11.hours, at = times) { 1 }
                fun due(at: String) = feed.due(Instant.parse(at)).toString()
                for (day in listOf("2026-12-23", "2027-07-01")) {
                    assertEquals("${day}T13:00:00Z", due("${day}T12:59:59Z"))
                    assertEquals("${day}T19:00:00Z", due("${day}T13:00:00Z"))
                }
                assertEquals("2026-12-24T02:00:00Z", due("2026-12-23T19:00:09Z"))
                assertEquals("2026-12-24T13:00:00Z", due("2026-12-24T02:00:30Z"))
            }
        } finally {
            java.util.TimeZone.setDefault(before)
        }
    }

    @Test
    fun timesCanBeSet() {
        assertEquals(listOf(LocalTime(0, 0), LocalTime(6, 30)), Config.from(mapOf("EVENT_TIMES" to "06:30, 00:00")).eventTimes)
        assertEquals(3, Config.from(emptyMap()).eventTimes.size)
        for (bad in listOf("6am", "25:00", "06:00:00")) assertFailsWith<IllegalArgumentException> { Config.from(mapOf("EVENT_TIMES" to bad)) }
    }

    @Test
    fun everySiteIsAllowedOutAndNamedOnce() {
        assertEquals(SITES.size, SITES.map { it.id }.toSet().size)
        assertTrue(SITES.all { it.host in Outbound.HOSTS && it.path.startsWith("/") && Regex("[a-z-]+").matches(it.id) })
    }
}
