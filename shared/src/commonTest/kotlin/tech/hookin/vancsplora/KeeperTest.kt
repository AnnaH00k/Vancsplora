package tech.hookin.vancsplora

import kotlin.test.*
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.atTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import tech.hookin.vancsplora.data.Reply
import tech.hookin.vancsplora.data.wishId
import tech.hookin.vancsplora.model.*

class KeeperTest {
    private val server = FakeServer()
    private val clock = TestClock()
    private fun phone(settings: MemorySettings = MemorySettings(), at: () -> Instant = clock::now) = TestPhone(server, at, settings)

    private val day = LocalDate(2027, 1, 13)
    private fun stop(id: String, vararg activities: Activity) = Stop(Stop.Kind.Idea, id, id, day.atTime(10, 0), day.atTime(11, 0), 10, activities = activities.toSet(), low = 5, high = 10)
    private fun plan(id: String) = DayPlan("plan-1", PlanTheme.Culture, listOf(stop(id, Activity.Views, Activity.Culture)))
    private fun place(id: String, hours: String? = null) = Place(id, id, PlaceKind.Food, city = "Vancouver", openingHours = hours, source = "Test")
    private fun TestPhone.favour(vararg ids: String) = ids.forEach { saved.keepLists(saved.lists.toggled(PlaceList.FAVOURITES, place(it))) }
    private val TestPhone.favourites get() = saved.lists.first().places.map { it.id }

    private fun assertSame(a: TestPhone, b: TestPhone) {
        assertEquals(a.saved.trips, b.saved.trips)
        assertEquals(a.saved.ideas, b.saved.ideas)
        assertEquals(a.saved.likes, b.saved.likes)
        assertEquals(a.saved.plans.toSet(), b.saved.plans.toSet())
        assertEquals(a.saved.log.toSet(), b.saved.log.toSet())
        assertEquals(a.saved.lists.toSet(), b.saved.lists.toSet())
        assertEquals(a.saved.wishes.map { it.query }.toSet(), b.saved.wishes.map { it.query }.toSet())
        assertEquals(a.saved.films.toSet(), b.saved.films.toSet())
        assertEquals(a.saved.events.toSet(), b.saved.events.toSet())
    }

    private fun film(id: String) = Film(id, TitleKind.Series, id, link = "https://example.com", added = day)
    private fun event(id: String) = CityEvent(id, id, "", setOf(Topic.Music, Topic.Arts), url = "https://example.com", source = "Test", months = setOf(3, 1))

    @Test
    fun filmsAndEventsReachTheOtherPhone() = runTest {
        val (a, b) = phone().joinAndSync() to phone().joinAndSync()
        a.saved.keepFilm(film("dark")); a.saved.keepFilm(film("alf")); a.saved.toggleEvent(event("jazz"))
        a.keeper.sync(); b.keeper.sync()
        assertSame(a, b)
        assertEquals(2, b.saved.films.size)
        b.saved.keepFilm(b.saved.films.first { it.id == "dark" }.nextEpisode().rated(5)); b.saved.dropFilm("alf"); b.saved.toggleEvent(event("jazz"))
        b.keeper.sync(); a.keeper.sync()
        assertSame(a, b)
        assertEquals(listOf(1), a.saved.films.map { it.episode })
        assertEquals(emptyList(), a.saved.events)
        assertEquals(a.saved.films, TestPhone(server, clock::now, a.settings).saved.films)
        assertEquals(0, a.keeper.waiting)
    }

    @Test
    fun anUpdatedPhoneFetchesWhatItsOldVersionSkipped() = runTest {
        val (old, new) = phone().joinAndSync() to phone().joinAndSync()
        old.saved.toggleTrip("tofino"); old.keeper.sync()
        new.saved.keepFilm(film("dark")); new.saved.toggleTrip("whistler"); new.keeper.sync(); old.keeper.sync()
        // As the first version left it: it saw the number of the film go by, but not the film, and did not write down what it knows.
        old.saved.dropFilm("dark")
        val text = Api.json.parseToJsonElement(old.settings.getString("sync", "")).jsonObject
        val base = JsonArray(text.getValue("base").jsonArray.filter { it.jsonObject["kind"] != JsonPrimitive("Film") })
        old.settings.putString("sync", JsonObject(text - "kinds" + ("base" to base)).toString())
        old.restart()
        old.saved.toggleTrip("tofino")
        old.keeper.sync(); new.keeper.sync()
        assertSame(old, new)
        assertEquals(listOf("dark"), old.saved.films.map { it.id })
        assertEquals(setOf("whistler"), new.saved.trips)
        // Only once.
        val asked = server.syncs.size
        old.restart(); old.keeper.sync()
        assertEquals(asked + 1, server.syncs.size)
    }

    @Test
    fun theFirstSyncJoinsBothSidesAndDeletesNothing() = runTest {
        val (a, b) = phone() to phone()
        a.saved.toggleTrip("tofino"); a.saved.toggleLike(Activity.Surf); a.saved.togglePlan(plan("museum")); a.favour("cafe", "pool")
        b.saved.toggleTrip("whistler"); b.saved.toggleIdea("lynn"); b.saved.enter(logged(plan("beach"), Geo.DOWNTOWN, with = "Sam")!!); b.favour("bakery", "pool")
        // Both phones numbered their wishes, and mean different ones.
        a.saved.keepWish(Wish("wish-1", SearchQuery("surf")))
        b.saved.keepWish(Wish("wish-1", SearchQuery("snow"), seen = setOf("x")))
        a.joinAndSync(); b.joinAndSync(); a.keeper.sync()
        assertSame(a, b)
        assertEquals(setOf("tofino", "whistler"), a.saved.trips)
        assertEquals(setOf("cafe", "pool", "bakery"), a.favourites.toSet())
        assertEquals(3, a.favourites.size)
        assertEquals(setOf("surf", "snow"), a.saved.wishes.map { it.query.words }.toSet())
        assertEquals(setOf("x"), b.saved.wishes.first { it.query.words == "snow" }.seen)
        assertEquals(PlaceList.FAVOURITES, b.saved.lists.first().id)
        assertEquals("Sam", a.saved.log.single().with)
        assertIs<Reply.Yes<Unit>>(a.keeper.sync())
    }

    @Test
    fun changesAndRemovalsReachTheOtherPhone() = runTest {
        val (a, b) = phone().joinAndSync() to phone().joinAndSync()
        a.saved.toggleTrip("tofino"); a.saved.toggleIdea("lynn"); a.favour("cafe")
        a.keeper.sync(); b.keeper.sync()
        assertSame(a, b)
        assertEquals(listOf("cafe"), b.favourites)
        b.saved.toggleTrip("tofino"); b.favour("cafe")
        b.keeper.sync(); a.keeper.sync()
        assertSame(a, b)
        assertEquals(emptySet(), a.saved.trips)
        assertEquals(listOf(PlaceList.FAVOURITES), a.saved.lists.map { it.id })
        a.saved.toggleTrip("tofino")
        a.keeper.sync(); b.keeper.sync()
        assertEquals(setOf("tofino"), b.saved.trips)
    }

    @Test
    fun ofTwoChangesTheLaterOneStaysOnBoth() = runTest {
        val (a, b) = phone().joinAndSync() to phone().joinAndSync()
        a.favour("cafe"); a.keeper.sync(); b.keeper.sync()
        a.favour("pool"); a.keeper.note()
        b.favour("bakery"); b.keeper.note()
        // The later one arrives first.
        b.keeper.sync(); a.keeper.sync(); b.keeper.sync()
        assertSame(a, b)
        assertEquals(listOf("cafe", "bakery"), a.favourites)
        assertEquals(0, a.keeper.waiting)
    }

    @Test
    fun aSlowClockDoesNotLoseAgainstWhatThePhoneHasSeen() = runTest {
        val a = phone().joinAndSync()
        val b = phone(at = { clock.now() - 5.hours }).joinAndSync()
        a.saved.keepLists(a.saved.lists.added("l", "Coffee")); a.keeper.sync(); b.keeper.sync()
        b.saved.keepLists(b.saved.lists.toggled("l", place("cafe"))); b.keeper.sync(); a.keeper.sync()
        assertSame(a, b)
        assertEquals(1, a.saved.lists[1].places.size)
    }

    @Test
    fun aChangeDuringARequestIsNotLost() = runTest {
        val a = phone().joinAndSync()
        a.saved.toggleTrip("tofino"); a.favour("cafe")
        server.meanwhile = { a.saved.toggleTrip("whistler"); a.saved.toggleTrip("tofino"); a.favour("pool") }
        a.keeper.sync()
        assertEquals(setOf("whistler"), a.saved.trips)
        assertEquals(listOf("cafe", "pool"), a.favourites)
        val b = phone().joinAndSync()
        assertSame(a, b)
        // Also in the very first one.
        val c = phone()
        c.saved.toggleIdea("lynn"); c.join()
        server.meanwhile = { c.saved.toggleIdea("museum") }
        c.keeper.sync(); b.keeper.sync()
        assertEquals(setOf("lynn", "museum"), b.saved.ideas)
    }

    @Test
    fun whatWaitsSurvivesClosingTheApp() = runTest {
        val a = phone().joinAndSync()
        val b = phone().joinAndSync()
        server.up = false
        a.saved.toggleTrip("tofino"); a.keeper.note()
        assertEquals(1, a.keeper.waiting)
        assertEquals(Reply.Offline, a.keeper.sync())
        assertEquals(Reply.Offline, a.keeper.trouble)
        // This one was not even written down before the app closed.
        a.saved.toggleIdea("lynn")
        a.restart()
        server.up = true
        a.keeper.sync(); b.keeper.sync()
        assertEquals(setOf("tofino") to setOf("lynn"), b.saved.trips to b.saved.ideas)
        assertEquals(0, a.keeper.waiting)
        assertNull(a.keeper.trouble)
    }

    @Test
    fun anAnswerThatGotLostDoesNoHarm() = runTest {
        val (a, b) = phone().joinAndSync() to phone().joinAndSync()
        a.saved.toggleTrip("tofino"); a.keeper.note()
        // The server took it, but the phone never heard back and closed before it could write that down.
        val before = (a.settings as MemorySettings).getString("sync", "")
        a.keeper.sync()
        a.settings.putString("sync", before)
        a.restart()
        a.keeper.sync(); b.keeper.sync()
        assertSame(a, b)
        assertEquals(1, server.live.size)
    }

    @Test
    fun muchIsSentAndReadInPieces() = runTest {
        server.page = 70
        val a = phone()
        repeat(450) { a.saved.toggleTrip("trip$it") }
        a.joinAndSync()
        assertEquals(450, server.live.size)
        assertEquals(listOf(200, 200, 50), server.syncs.map { Api.json.decodeFromString(SyncRequest.serializer(), it.body).items.size }.filter { it > 0 })
        val b = phone().joinAndSync()
        assertSame(a, b)
        repeat(300) { a.saved.toggleTrip("trip$it") }
        a.keeper.sync(); b.keeper.sync()
        assertEquals(150, b.saved.trips.size)
        assertSame(a, b)
    }

    @Test
    fun phonesDoNotSendEachOtherTheSameThingForever() = runTest {
        val (a, b) = phone().joinAndSync() to phone().joinAndSync()
        a.saved.togglePlan(plan("museum")); a.favour("cafe")
        a.saved.keepWish(SearchQuery(activities = setOf(Activity.Views, Activity.Surf), areas = setOf(SearchArea.Island, SearchArea.Vancouver)).let { Wish(wishId(it), it) })
        a.keeper.sync(); b.keeper.sync(); a.keeper.sync()
        // Each phone looks at the wish and at the map, and each knows something else.
        listOf(a to "09:00-17:00", b to "10:00-18:00").forEach { (phone, hours) ->
            phone.saved.keepWish(phone.saved.wishes.single().copy(seen = setOf(hours)))
            phone.saved.keepLists(phone.saved.lists.updated(listOf(place("cafe", hours))))
        }
        val before = server.kept.toMap()
        repeat(3) { a.restart(); b.restart(); a.keeper.sync(); b.keeper.sync() }
        assertEquals(before, server.kept.toMap())
        assertTrue(server.syncs.takeLast(6).all { Api.json.decodeFromString(SyncRequest.serializer(), it.body).items.isEmpty() })
        assertTrue(server.live.none { "seen" in "${it.value}" })
        // The order in a set says nothing.
        assertEquals(wishId(SearchQuery(activities = setOf(Activity.Surf, Activity.Views))), wishId(SearchQuery(activities = setOf(Activity.Views, Activity.Surf))))
        assertEquals(setOf("09:00-17:00"), a.saved.wishes.single().seen)
    }

    @Test
    fun whatIsTooLongStaysOnThePhone() = runTest {
        val (a, b) = phone().joinAndSync() to phone().joinAndSync()
        a.favour("cafe"); a.keeper.sync(); b.keeper.sync()
        a.favour(*Array(400) { "place$it" }); a.saved.toggleTrip("tofino")
        a.keeper.sync(); b.keeper.sync()
        assertEquals(setOf("tofino"), b.saved.trips)
        assertEquals(listOf("cafe"), b.favourites)
        assertEquals(0, a.keeper.waiting)
        assertEquals(1, a.keeper.onlyHere)
        // A change to the shorter one elsewhere does not cut the long one.
        b.favour("pool"); b.keeper.sync(); a.keeper.sync()
        assertEquals(401, a.favourites.size)
    }

    @Test
    fun whatThisVersionCannotReadIsLeftAlone() = runTest {
        val a = phone().joinAndSync()
        val newer = Api.json.parseToJsonElement("""{"id":"l","name":"Space","places":[{"id":"x","name":"X","kind":"Spaceport","city":"Moon","source":"Test"}]}""")
        server.kept[KeptKey(KeptKind.List, "l")] = Kept(KeptKind.List, "l", newer, clock.now()) to 1_000L
        server.kept[KeptKey(KeptKind.Plan, "p")] = Kept(KeptKind.Plan, "p", Api.json.parseToJsonElement("""{"id":"p","theme":"Food","stops":[]}"""), clock.now()) to 1_001L
        a.keeper.sync(); a.restart(); a.saved.toggleTrip("tofino"); a.keeper.sync()
        assertEquals(newer, server.kept.getValue(KeptKey(KeptKind.List, "l")).first.value)
        assertEquals(emptyList(), a.saved.plans)
        assertEquals(1, a.saved.lists.size)
    }

    @Test
    fun aServerPutBackToAnOlderCopyGetsEverythingAgain() = runTest {
        val a = phone().joinAndSync()
        a.saved.toggleTrip("tofino"); a.keeper.sync()
        val putBack = server.copy()
        a.saved.toggleTrip("whistler"); a.keeper.sync()
        putBack()
        // Something new on its way at that moment must not hide it.
        a.saved.toggleTrip("victoria"); a.keeper.sync()
        assertEquals(setOf("tofino", "whistler", "victoria"), a.saved.trips)
        assertEquals(a.saved.trips, server.live.map { it.id }.toSet())
        assertEquals(0, a.keeper.waiting)
    }

    @Test
    fun anOlderCopyIsNoticedAlsoWhenAnotherPhoneCameFirst() = runTest {
        val (a, b) = phone().joinAndSync() to phone().joinAndSync()
        a.saved.toggleTrip("tofino"); a.keeper.sync(); b.keeper.sync()
        val putBack = server.copy()
        a.saved.toggleTrip("whistler"); a.keeper.sync()
        putBack()
        b.saved.toggleTrip("victoria"); b.keeper.sync()
        a.keeper.sync(); b.keeper.sync()
        assertEquals(setOf("tofino", "whistler", "victoria"), a.saved.trips)
        assertSame(a, b)
    }

    @Test
    fun anOlderCopyDoesNotUndoWhatChangedSince() = runTest {
        val a = phone().joinAndSync()
        a.favour("cafe", "pool"); a.saved.toggleTrip("tofino"); a.saved.toggleTrip("whistler"); a.keeper.sync()
        val putBack = server.copy()
        a.favour("cafe"); a.saved.toggleTrip("tofino"); a.keeper.sync()
        putBack()
        a.restart()
        a.keeper.sync()
        assertEquals(listOf("pool"), a.favourites)
        assertEquals(setOf("whistler"), a.saved.trips)
        val b = phone().joinAndSync()
        assertSame(a, b)
    }

    @Test
    fun whatTheServerHasNoRoomForIsShownAndTriedAgain() = runTest {
        server.room = 2
        val a = phone().joinAndSync()
        a.saved.toggleTrip("tofino"); a.saved.toggleTrip("whistler"); a.keeper.sync()
        a.saved.toggleTrip("victoria"); a.keeper.sync()
        assertEquals(1, a.keeper.onlyHere)
        assertEquals(0, a.keeper.waiting)
        // Nothing to do until something changes, or the phone would ask every minute for ever.
        assertFalse(a.keeper.due)
        a.restart(); a.keeper.sync()
        assertEquals(1, a.keeper.onlyHere)
        a.saved.toggleTrip("tofino"); a.keeper.sync()
        assertEquals(0, a.keeper.onlyHere)
        assertEquals(setOf("whistler", "victoria"), server.live.map { it.id }.toSet())
        assertEquals(setOf("whistler", "victoria"), a.saved.trips)
    }

    @Test
    fun anotherAccountStartsFromTheBeginning() = runTest {
        val a = phone().joinAndSync()
        a.saved.toggleTrip("tofino"); a.keeper.sync()
        a.crew.signOut()
        a.saved.toggleTrip("whistler")
        server.kept.clear()
        a.joinAndSync()
        assertEquals(setOf("tofino", "whistler"), server.live.map { it.id }.toSet())
        assertEquals(setOf("tofino", "whistler"), a.saved.trips)
    }

    @Test
    fun theExactHomeNeverLeavesThePhone() = runTest {
        val a = phone()
        a.saved.chooseHome(Home(Home.Kind.Exact, "1234 West 4th Avenue", GeoPoint(49.268123, -123.154987)))
        a.saved.enter(logged(plan("museum"), a.saved.origin)!!)
        a.joinAndSync()
        assertNull(server.start)
        a.saved.keepWish(SearchQuery("surf").let { Wish(wishId(it), it) })
        assertTrue(a.keeper.due)
        a.keeper.sync()
        assertEquals(Api.snap(GeoPoint(49.268123, -123.154987)), server.start)
        assertFalse(a.keeper.due)
        // A phone without a home does not take it away, and does not take turns with the first one.
        val b = phone().joinAndSync()
        val before = server.asked.count { "start" in it.body }
        a.keeper.sync(); b.keeper.sync(); a.keeper.sync()
        assertEquals(before, server.asked.count { "start" in it.body })
        assertNotNull(server.start)
        a.saved.dropWish(a.saved.wishes.single().id)
        a.keeper.sync()
        assertNull(server.start)
        server.asked.forEach { asked -> listOf("49.268", "123.154", "1234", "4th").forEach { assertFalse(it in asked.body || it in asked.url, asked.body) } }
    }

    @Test
    fun withoutAnAccountNothingIsSentOrWrittenDown() = runTest {
        val a = phone()
        a.saved.toggleTrip("tofino"); a.keeper.note()
        assertFalse(a.keeper.due)
        assertEquals(Reply.SignedOut, a.keeper.sync())
        assertEquals(emptyList(), server.asked)
        assertEquals(setOf("trips.saved", "crew.known"), a.settings.keys)
    }
}
