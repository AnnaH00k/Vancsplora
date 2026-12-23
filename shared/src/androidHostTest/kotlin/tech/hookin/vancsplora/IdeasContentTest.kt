package tech.hookin.vancsplora

import java.io.File
import java.security.MessageDigest
import kotlin.test.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import tech.hookin.vancsplora.model.*

/** Reads the shipped ideas.json from disk, and plans a year of days with the real content. */
class IdeasContentTest {
    private val folder: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .flatMap { sequenceOf(File(it, PATH), File(it, "shared/$PATH")) }.first { it.isDirectory }
    private val text = File(folder, "ideas.json").readText()
    private val ideas = Api.json.decodeFromString(ListSerializer(Idea.serializer()), text)
    private val trips = Api.json.decodeFromString(ListSerializer(Trip.serializer()), File(folder, "trips.json").readText())

    @Test
    fun everyIdeaIsComplete() = ideas.forEach { idea ->
        assertTrue(Regex("[a-z0-9]+(-[a-z0-9]+)*").matches(idea.id), idea.id)
        assertTrue(idea.name.length in 3..45 && idea.summary.length in 20..220, idea.id)
        assertTrue(idea.activities.isNotEmpty() && idea.minutes in 20..360 && idea.low in 0..idea.high, idea.id)
        assertTrue(idea.links.isNotEmpty() && idea.links.all { it.url.startsWith("https://") && it.label.isNotBlank() }, idea.id)
        assertTrue(idea.months.all { it in 1..12 }, idea.id)
        assertTrue(idea.point.lat in 49.0..49.45 && idea.point.lon in -123.35..-122.4, idea.id)
        if (idea.shelter == Shelter.Indoor) assertNotNull(idea.hours, idea.id)
        idea.hours?.let { assertNotNull(OpeningHours.parse(it), "${idea.id}: $it") }
    }

    @Test
    fun thereIsEnoughForEveryDay() {
        assertEquals(ideas.size, ideas.map { it.id }.toSet().size)
        assertTrue(ideas.size >= 80, "${ideas.size}")
        assertTrue(ideas.count { it.shelter != Shelter.Outdoor } >= 25, "rain")
        assertTrue(ideas.count { it.free } >= 20, "free")
        assertTrue(ideas.count { it.overnight } >= 12, "overnight")
        assertTrue(ideas.count { it.light == Light.Sunrise } >= 2, "sunrise")
        assertTrue(trips.count { it.nights == 0 } >= 20, "day trips")
    }

    /** The app's fonts have no other letters, and the web version has nothing to fall back to. */
    @Test
    fun textOnlyUsesLettersTheFontHas() = assertEquals(emptySet(), text.filter { it.code > 0xFF }.toSet())

    /** Whatever the hour or the weather, the page is never empty. */
    @Test
    fun everyHourOfTheYearHasSomethingToDo() {
        val thin = mutableListOf<String>()
        for (month in 1..12) for (day in listOf(3, 11, 19, 25)) for (hour in 0..23) for (wet in listOf(false, true)) {
            val now = LocalDateTime(2027, month, day, hour, 10)
            val rain = if (!wet) emptyList() else (0..47).map {
                HourForecast(kotlin.time.Instant.fromEpochSeconds(LocalDate(2027, month, day).toEpochDays() * 86_400 + 7 * 3600 + it * 3600L), 8.0, Sky.Rain, 90, 2.0)
            }
            val made = DayPlanner(ideas, trips, forecast = rain).plan(now, (month * 1000 + day * 24 + hour).toLong())
            val needed = when { month == 12 && day == 25 -> 0; hour in 5..16 -> 3; hour in 17..19 -> 2; else -> 1 }
            if (made.plans.size < needed || made.plans.isEmpty()) thin += "$now wet=$wet: ${made.plans.size} plans"
        }
        assertTrue(thin.isEmpty(), "${thin.size}: ${thin.take(25)}")
    }

    /**
     * Writes a few days to shared/build/sample-plans.txt, to read after changing the content: numbers cannot tell
     * whether a plan is any good. Set VANCSPLORA_EVENTS to a saved answer of /v1/events to include events.
     */
    @Test
    fun samplePlansToRead() {
        val events = System.getenv("VANCSPLORA_EVENTS")?.let { path ->
            val root = Api.json.parseToJsonElement(File(path).readText())
            val list = root as? JsonArray ?: root.jsonObject.values.first { it is JsonArray }
            Api.json.decodeFromJsonElement(ListSerializer(CityEvent.serializer()), list)
        }.orEmpty()
        val planner = DayPlanner(ideas, trips, events)
        val text = SAMPLES.map(LocalDateTime::parse).joinToString("\n") { now ->
            val day = planner.plan(now, now.date.toEpochDays() * 1000)
            "== $now\n" + (listOfNotNull(day.adventure) + day.plans).joinToString("\n") { plan ->
                "  ${plan.id} ${plan.theme} ${plan.low}-${plan.high}: " + plan.stops.joinToString(" > ") { "${it.start.time} ${it.name} (${it.travel} min)" }
            }
        }
        val build = generateSequence(folder) { it.parentFile }.first { it.name == "src" }.resolveSibling("build")
        File(build, "sample-plans.txt").writeText(text)
        assertTrue("plan1" in text)
    }

    /**
     * Installed apps only take new ideas and trips when the version is higher. After changing either file, raise
     * "version" in catalogue.json and copy the new "content" value from this test's message.
     */
    @Test
    fun theVersionWasRaised() {
        val sum = MessageDigest.getInstance("SHA-256").digest((text + File(folder, "trips.json").readText()).encodeToByteArray())
            .take(8).joinToString("") { "%02x".format(it) }
        assertTrue("\"content\":\"$sum\"" in File(folder, "catalogue.json").readText(), "ideas.json or trips.json changed: raise the version and set \"content\":\"$sum\"")
    }

    private companion object {
        const val PATH = "src/commonMain/composeResources/files/content/en"
        val SAMPLES = listOf(
            "2026-12-23T10:05", "2026-12-23T17:30", "2026-12-23T23:10", "2026-12-23T23:40", "2026-12-24T09:00", "2026-12-25T10:00",
            "2026-12-26T10:00", "2027-01-02T08:30", "2027-01-05T14:00", "2027-07-10T10:00",
        )
    }
}
