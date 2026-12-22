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
        "events", ListSerializer(CityEvent.serializer()), config.dataDir, every = 6.hours, keepFor = 2.days, clock = clock,
        off = "Off, no Ticketmaster key is set".takeIf { config.ticketmasterKey == null },
        count = { it.size },
        load = {
            Ticketmaster(out, config.ticketmasterKey!!, config.hiddenEvents, clock).events()
                .ifEmpty { throw FetchProblem("The source sent no events") }
        },
    )

    internal val weather = Feed(
        "weather", Weather.serializer(), config.dataDir, every = 30.minutes, keepFor = 12.hours, clock = clock,
        load = { openMeteo.weather() },
    )

    /** Old waves are worse than no waves. */
    internal val surf = Feed(
        "surf", ListSerializer(SurfReport.serializer()), config.dataDir, every = 1.hours, keepFor = 12.hours, clock = clock,
        count = { it.size }, load = { openMeteo.surf() },
    )

    private val all = listOf(places, events, weather, surf)

    /** Removals have to work at once, also on a copy restored from disk. */
    private val hidden = config.hiddenEvents

    fun start(scope: CoroutineScope) = all.forEach { feed -> scope.launch { feed.run() } }

    override fun events(): List<CityEvent> = tidyEvents(events.current()?.value.orEmpty(), hidden)
    override fun places(): Pair<PlaceIndex, Instant>? = places.current()?.let { kept -> index?.let { it to kept.at } }
    override fun weather(): Weather? = weather.current()?.value
    override fun surf(): List<SurfReport>? = surf.current()?.value
    override fun health() = Health(all.all { it.healthy() }, all.associate { it.name to it.state() })
}
