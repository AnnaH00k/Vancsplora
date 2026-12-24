package tech.hookin.vancsplora.server

import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import tech.hookin.vancsplora.model.*

/** All our sources, with how often to ask each and how long an old answer is still worth showing. */
class Feeds(config: Config, out: Outbound, clock: Clock = Clock.System) : Data {
    private val openMeteo = OpenMeteo(out)

    /** Built together with the list of places, so a search never waits for it. */
    @Volatile private var index: PlaceIndex? = null

    internal val places = Feed(
        "places", ListSerializer(Place.serializer()), config.dataDir, every = 24.hours, clock = clock,
        count = { it.size }, onChange = { index = PlaceIndex(it) }, load = OsmPlaces(out)::places,
    )

    internal val events = Feed(
        "events", ListSerializer(CityEvent.serializer()), config.dataDir, every = 11.hours, keepFor = 2.days, at = config.eventTimes, clock = clock,
        off = "Off, no Ticketmaster key is set".takeIf { config.ticketmasterKey == null },
        count = { it.size },
        load = {
            Ticketmaster(out, config.ticketmasterKey!!, config.hiddenEvents, clock).events()
                .ifEmpty { throw FetchProblem("The source sent no events") }
        },
    )

    private val reader = EventSites(out, clock)

    /** One feed per website, so that one that breaks neither hurts the others nor hides. Having no events is normal. */
    internal val sites = SITES.map { site ->
        Feed(
            "events-${site.id}", ListSerializer(CityEvent.serializer()), config.dataDir, every = 11.hours, keepFor = 7.days, at = config.eventTimes,
            clock = clock, count = { it.size }, load = { reader.events(site) },
        )
    }

    internal val weather = Feed(
        "weather", Weather.serializer(), config.dataDir, every = 30.minutes, keepFor = 12.hours, clock = clock,
        load = { openMeteo.weather() },
    )

    /** Old waves are worse than no waves. */
    internal val surf = Feed(
        "surf", ListSerializer(SurfReport.serializer()), config.dataDir, every = 1.hours, keepFor = 12.hours, clock = clock,
        count = { it.size }, load = { openMeteo.surf() },
    )

    private val core = listOf(places, events, weather, surf)
    private val today = { clock.today() }

    private val catalogue by lazy(::shippedCatalogue)

    /** Removals have to work at once, also on a copy restored from disk. */
    private val hidden = config.hiddenEvents

    fun start(scope: CoroutineScope) = (core + sites).forEach { feed -> scope.launch { feed.run() } }

    /** Whether every source of events has answered or failed since [moment]. */
    fun eventsSettled(moment: Instant): Boolean = (listOf(events) + sites).all { it.settled(moment) }

    /** For [Hunting]: every source of events that is switched on. */
    fun eventSources(): List<suspend () -> Boolean> = (listOf(events) + sites).filter { it.isOn }.map { feed -> { feed.refresh() } }

    override fun events(): List<CityEvent> = tidyEvents(combined((listOf(events) + sites).map { it.current()?.value.orEmpty() }, today()), hidden)
    override fun places(): Pair<PlaceIndex, Instant>? = places.current()?.let { kept -> index?.let { it to kept.at } }
    override fun weather(): Weather? = weather.current()?.value
    override fun catalogue(): Catalogue = catalogue
    override fun surf(): List<SurfReport>? = surf.current()?.value
    override fun health() = Health(core.all { it.healthy() } && sites.any { it.healthy() }, (core + sites).associate { it.name to it.state() })
}
