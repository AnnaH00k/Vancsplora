package tech.hookin.vancsplora.server

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalTime
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.model.Kept as Item

class SearchesTest {
    private val folder: Path = Files.createTempDirectory("searches")
    private val clock = FixedClock()
    private var database = Database.open(folder)
    private val events = SomeEvents()

    @AfterTest
    fun tidy() {
        database.close()
        folder.toFile().deleteRecursively()
    }

    private val accounts get() = Accounts(database, clock)
    private fun searches(ours: List<CityEvent> = emptyList()) = Searches(database, events, ours, emptyList(), clock)

    private fun someone(): Caller = runBlocking {
        val caller = accounts.caller(accounts.join(accounts.makeOwner("Ada")!!.first, "x", Platform.Ios, "Phone")!!.token)!!
        accounts.push(caller, "ab".repeat(32))
        caller
    }

    private suspend fun keep(caller: Caller, id: String, query: SearchQuery?, seen: Set<String>? = null) {
        clock.now += 1.minutes
        val value = query?.let { Api.json.encodeToJsonElement(Wish.serializer(), Wish(id, it, seen)) }
        Keeping(accounts, clock).sync(caller, 0, listOf(Item(KeptKind.Wish, id, value, clock.now)))
    }

    private suspend fun messages(): List<String> = database.read { all("SELECT text FROM push_outbox ORDER BY made, text") { it.text(0) } }
    private suspend fun clear() = database.write { run("DELETE FROM push_outbox") }
    private val music = SearchQuery(activities = setOf(Activity.Music))

    @Test
    fun whatIsThereFromTheStartIsNoNews() = runBlocking {
        val caller = someone()
        // The phone says it has seen nothing yet. That alone must not lead to a message.
        keep(caller, "w", music, seen = emptySet())
        searches().round()
        assertEquals(emptyList(), messages())
        events.list += concert("second")
        searches().round()
        assertEquals(listOf("Something new fits a search you saved."), messages())
        clear()
        repeat(3) { searches().round() }
        assertEquals(emptyList(), messages())
    }

    @Test
    fun oneMessagePerRoundHoweverManyFit() = runBlocking {
        val caller = someone()
        keep(caller, "a", music)
        keep(caller, "b", SearchQuery("third"))
        searches().round()
        events.list += listOf(concert("second"), concert("third"))
        searches().round()
        assertEquals(listOf("2 new things fit searches you saved."), messages())
        assertEquals(PushOpen.WISHES, database.read { one("SELECT open FROM push_outbox") { it.text(0) } })
    }

    @Test
    fun nobodyHearsTwiceAfterARestartOrWhenSomethingWasAwayForAWhile() = runBlocking {
        val caller = someone()
        keep(caller, "w", music)
        searches().round()
        val before = events.list
        events.list = before + concert("second")
        searches().round()
        assertEquals(1, messages().size)
        // The message waits in the same file as the note that it was written.
        database.close()
        database = Database.open(folder)
        searches().round()
        assertEquals(1, messages().size)
        clear()
        events.list = before
        searches().round()
        events.list = before + concert("second")
        searches().round()
        assertEquals(emptyList(), messages())
    }

    @Test
    fun aFailureInTheMiddleNeitherLosesNorRepeats() = runBlocking {
        val caller = someone()
        keep(caller, "w", music)
        searches().round()
        events.list += concert("second")
        // The outbox cannot be written to, so the hit must not count as told either.
        database.write { run("CREATE TRIGGER broken BEFORE INSERT ON push_outbox BEGIN SELECT RAISE(ABORT, 'broken'); END") }
        assertTrue(runCatching { searches().round() }.isFailure)
        database.write { run("DROP TRIGGER broken") }
        searches().round()
        assertEquals(1, messages().size)
    }

    @Test
    fun anotherQueryOrAnotherHomeStartsAnew() = runBlocking {
        val caller = someone()
        events.list = listOf(concert("first"), concert("dear", "$90"))
        keep(caller, "w", SearchQuery(maxPrice = 40))
        searches().round()
        keep(caller, "w", SearchQuery(maxPrice = 200))
        searches().round()
        accounts.update(caller, MyDetails("Ada", MemberKind.Alien, GeoPoint(49.10, -122.66)))
        searches().round()
        assertEquals(emptyList(), messages())
        events.list += concert("second")
        searches().round()
        assertEquals(1, messages().size)
    }

    @Test
    fun savingASearchCountsFromThatMoment() = runBlocking {
        val caller = someone()
        keep(caller, "w", music)
        searches().remember(caller.member)
        events.list += concert("second")
        // Looking again after some other change tells nothing, and forgets nothing.
        searches().remember(caller.member)
        assertEquals(emptyList(), messages())
        searches().round()
        assertEquals(1, messages().size)
    }

    @Test
    fun whatThePhoneHasShownIsNoNews() = runBlocking {
        val caller = someone()
        keep(caller, "w", music)
        searches().round()
        events.list += concert("second")
        val key = Search(emptyList(), emptyList(), events.list).find(music, clock.today()).fits.map { it.key }.toSet()
        keep(caller, "w", music, seen = key)
        searches().round()
        assertEquals(emptyList(), messages())
    }

    @Test
    fun ourOwnEventsComeWithTheAppAndNotAsNews() = runBlocking {
        val caller = someone()
        keep(caller, "w", music)
        searches().round()
        searches(ours = listOf(concert("bundled"))).round()
        assertEquals(emptyList(), messages())
    }

    @Test
    fun goneSearchesLeaveNoHits() = runBlocking {
        val caller = someone()
        keep(caller, "w", music)
        searches().round()
        assertTrue(database.count("search_hit") > 0)
        keep(caller, "w", null)
        assertEquals(0, database.count("search_hit"))
        events.list += concert("second")
        // Kept once more, it starts from what is there now.
        keep(caller, "w", music)
        searches().round()
        assertEquals(emptyList(), messages())
    }

    @Test
    fun withoutEventsNothingIsDecided() = runBlocking {
        val caller = someone()
        val all = events.list
        events.list = emptyList()
        keep(caller, "w", music)
        assertFalse(searches().round())
        assertEquals(0, database.count("search_wish"))
        events.list = all
        assertTrue(searches().round())
        assertEquals(emptyList(), messages())
    }

    @Test
    fun roundsFollowTheTimesOfTheEvents() {
        val times = Config().eventTimes
        // 20:00 UTC is 13:00 in Vancouver.
        assertEquals(Instant.parse("2026-12-20T19:00:00Z"), searches().due(times))
        clock.now = Instant.parse("2026-12-20T12:59:00Z")
        assertEquals(Instant.parse("2026-12-20T02:00:00Z"), searches().due(times))
        clock.now += 1.hours
        assertEquals(Instant.parse("2026-12-20T13:00:00Z"), searches().due(times))
        assertEquals(clock.now, Instant.parse("2026-12-20T13:59:00Z"))
        assertEquals(Instant.parse("2026-12-19T19:00:00Z").plus(12.hours + 6.hours), searches().due(listOf(LocalTime(6, 0))))
    }

    @Test
    fun aRoundWaitsUntilEverySourceHasAnsweredOrFailed() = runBlocking {
        var works = false
        val feed = Feed("x", kotlinx.serialization.serializer<Int>(), folder, every = 11.hours, clock = clock) { if (works) 1 else throw FetchProblem("down") }
        val due = clock.now
        assertFalse(feed.settled(due))
        clock.now += 1.minutes
        feed.refresh()
        assertTrue(feed.settled(due))
        val next = clock.now + 1.hours
        assertFalse(feed.settled(next))
        clock.now = next
        works = true
        feed.refresh()
        assertTrue(feed.settled(next))
    }

    @Test
    fun theContentOfTheAppIsHere() {
        assertTrue(shippedEvents().isNotEmpty() && shippedNeighbourhoods().isNotEmpty())
        // With the real ones, as the server uses them.
        runBlocking { assertTrue(Searches(database, events, clock = clock).round()) }
    }
}
