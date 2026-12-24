package tech.hookin.vancsplora

import kotlin.test.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.atTime
import tech.hookin.vancsplora.data.Saved
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.screens.MapKind
import tech.hookin.vancsplora.theme.Look

class SavedTest {
    private val day = LocalDate(2027, 1, 13)
    private fun stop(id: String, hour: Int) = Stop(Stop.Kind.Idea, id, id, day.atTime(hour, 0), day.atTime(hour + 1, 0), 10, low = 5, high = 10)
    private val plan = DayPlan("plan-1", PlanTheme.Culture, listOf(stop("museum", 10), stop("cafe", 12)))

    @Test
    fun everythingIsThereAgainAfterARestart() {
        val settings = MemorySettings()
        val done = logged(plan, Geo.DOWNTOWN, cost = 12, with = "Sam")!!
        Saved(settings).apply {
            toggleTrip("tofino"); toggleIdea("museum"); togglePlan(plan); toggleLike(Activity.Surf); enter(done)
            keepWish(Wish("wish-1", SearchQuery(maxPrice = 100)))
            keepLists(lists.added("l1", "Coffee").toggled("l1", Place("p", "Cafe", PlaceKind.Food, city = "Vancouver", source = "Test")))
        }
        val again = Saved(settings)
        assertEquals(setOf("tofino") to setOf("museum"), again.trips to again.ideas)
        assertEquals(listOf(plan), again.plans)
        assertEquals(setOf(Activity.Surf), again.likes)
        assertEquals(listOf(done), again.log)
        assertEquals("wish-1", again.wishes.single().id)
        assertEquals(listOf("", "Coffee"), again.lists.map { it.name })
        assertEquals("p", again.lists[1].places.single().id)
    }

    @Test
    fun everythingCanBeDeletedAgain() {
        val settings = MemorySettings()
        fun Saved.fill() {
            chooseHome(Home(Home.Kind.Area, "Kitsilano", Geo.DOWNTOWN)); toggleTrip("tofino"); toggleIdea("museum"); togglePlan(plan); toggleLike(Activity.Surf)
            enter(logged(plan, Geo.DOWNTOWN)!!); keepWish(Wish("wish-1", SearchQuery(maxPrice = 100))); keepLists(lists.added("l1", "Coffee"))
            keepFilm(Film("movie-1", TitleKind.Movie, "Dark", link = "https://example.com", added = LocalDate(2026, 12, 24)))
            toggleEvent(CityEvent("jazz", "Jazz", "", setOf(Topic.Music), url = "https://example.com", source = "Test")); showOnMap(setOf(MapKind.Bars))
        }
        val saved = Saved(settings).apply { finishIntro(); fill() }
        assertEquals(setOf(MapKind.Bars), Saved(settings).onMap)
        saved.clear()
        for (it in listOf(saved, Saved(settings))) {
            assertEquals(emptyMap(), it.kept())
            assertNull(it.home)
            assertEquals(MapKind.FIRST, it.onMap)
            assertTrue(it.introSeen)
        }
        assertTrue(settings.keys.none { "Kitsilano" in settings.getStringOrNull(it).orEmpty() || "museum" in settings.getStringOrNull(it).orEmpty() })
    }

    @Test
    fun nothingVanishesFromAMapSomeoneChoseBefore() {
        val settings = MemorySettings()
        settings.putString("map.kinds", "Shops Pools")
        val saved = Saved(settings)
        assertEquals(setOf(MapKind.Shops, MapKind.SecondHand, MapKind.Furniture, MapKind.Hardware, MapKind.Pools), saved.onMap)
        saved.showOnMap(setOf(MapKind.Shops))
        assertEquals(setOf(MapKind.Shops), Saved(settings).onMap)
    }

    @Test
    fun theLookFollowsTheDeviceUntilSomeoneChooses() {
        val settings = MemorySettings()
        val saved = Saved(settings)
        assertEquals(Look.System, saved.look)
        saved.chooseLook(Look.Dark)
        assertEquals(Look.Dark, saved.look)
        assertEquals(Look.Dark, Saved(settings).look)
        // It is this phone's own business, and nothing about the person.
        assertEquals(emptyMap(), saved.kept())
        saved.clear()
        assertEquals(Look.Dark, Saved(settings).look)
        settings.putString("look", "Sepia")
        assertEquals(Look.System, Saved(settings).look)
    }

    @Test
    fun aKeptPlanStaysKeptWhenItsTimesMove() {
        val saved = Saved(MemorySettings())
        saved.togglePlan(plan)
        val later = plan.copy(stops = listOf(stop("museum", 14), stop("cafe", 16)))
        assertTrue(later in saved)
        saved.togglePlan(later)
        assertEquals(emptyList(), saved.plans)
    }

    @Test
    fun oneUnreadableEntryDoesNotTakeTheOthersWithIt() {
        val settings = MemorySettings()
        val done = logged(plan, Geo.DOWNTOWN)!!
        Saved(settings).apply { enter(done); enter(done.copy(id = "second")) }
        val broken = settings.getString("logbook", "").replaceFirst("\"kind\":\"Idea\"", "\"kind\":\"Spaceflight\"")
        settings.putString("logbook", broken)
        val again = Saved(settings)
        assertEquals(1, again.log.size)
        again.enter(done.copy(id = "third"))
        assertEquals(2, Saved(settings).log.size)
        // The text as it was is still there for a version that can read it.
        assertEquals(broken, settings.getStringOrNull("logbook.unread"))
        settings.putString("logbook", "nonsense")
        assertEquals(emptyList(), Saved(settings).log)
        assertEquals("nonsense", settings.getStringOrNull("logbook.unread"))
    }

    @Test
    fun aFullStorageLosesNothingOnThePage() {
        val settings = MemorySettings()
        val saved = Saved(settings)
        settings.full = true
        saved.toggleIdea("museum"); saved.toggleTrip("tofino"); saved.togglePlan(plan); saved.enter(logged(plan, Geo.DOWNTOWN)!!)
        assertEquals(listOf(1, 1, 1, 1), listOf(saved.ideas.size, saved.trips.size, saved.plans.size, saved.log.size))
    }
}
