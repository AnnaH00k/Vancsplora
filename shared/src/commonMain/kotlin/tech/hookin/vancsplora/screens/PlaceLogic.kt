package tech.hookin.vancsplora.screens

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.number
import kotlinx.datetime.plus
import tech.hookin.vancsplora.appleMaps
import tech.hookin.vancsplora.model.Geo
import tech.hookin.vancsplora.model.GeoPoint
import tech.hookin.vancsplora.model.OpeningHours
import tech.hookin.vancsplora.model.Place
import tech.hookin.vancsplora.model.PlaceKind

/** Sent to our server as they are, so they are names and not translated text. */
val metroCities = listOf(
    "Vancouver", "Burnaby", "Richmond", "North Vancouver", "West Vancouver", "New Westminster", "Surrey", "Coquitlam",
    "Port Coquitlam", "Port Moody", "Delta", "Langley", "White Rock", "Maple Ridge", "Pitt Meadows",
)

/** Made once: making it for each of thousands of names keeps a phone busy for seconds. */
private val BETWEEN_WORDS = Regex("[^\\p{L}\\p{N}]+")

private fun words(text: String) = text.lowercase().split(BETWEEN_WORDS).filter { it.isNotEmpty() }

/** Every word typed has to begin a word of the place, in any order: "pool kits" finds Kitsilano Pool. */
fun Place.matches(query: String): Boolean = Listing(this).matches(words(query))

private fun Place.searchable() = words(listOfNotNull(name, kind.name, category, area, city, address).joinToString(" "))

/**
 * What the map can show or leave out, in the order of its filters. Finer than [PlaceKind], because someone who wants
 * dinner has no use for tyre shops.
 */
enum class MapKind {
    Groceries, Restaurants, Cafes, Takeaway, Bars, IrishPubs, SecondHand, Furniture, Hardware, Pharmacies, Shops, Pools, Rinks, Libraries, Community;

    companion object {
        /** Until someone chooses: food for the fridge and the evening, and what our own notes are about. */
        val FIRST = setOf(Groceries, Restaurants, Pools, Rinks, Libraries, Community)

        private val GROCERIES = setOf("Supermarket", "Grocery store", "Fruit and vegetable shop", "Wholesale store")
        private val CAFES = setOf("Café", "Bakery", "Pastry shop", "Coffee shop", "Tea shop", "Ice cream shop")
        private val BARS = setOf("Pub", "Bar", "Beer garden", "Nightclub")
        private val PHARMACIES = setOf("Pharmacy", "Drugstore")
        private val SECOND_HAND = setOf("Thrift store", "Second-hand shop", "Antique shop", "Flea market")
        private val FURNITURE = setOf("Furniture shop", "Mattress shop", "Home decor shop", "Housewares shop", "Kitchen shop")
        private val HARDWARE = setOf("Hardware store", "Hardware and building store", "Paint shop")
        private val FLEA = Regex("\\bflea market\\b", RegexOption.IGNORE_CASE)
        private val IRISH = Regex("\\birish\\b", RegexOption.IGNORE_CASE)

        /** What used to be shown as one kind and is now several. */
        private val SPLIT = mapOf(Shops to setOf(SecondHand, Furniture, Hardware), Bars to setOf(IrishPubs))

        /** The kinds someone chose, by [names]. [old] are from before some were split: then the parts are chosen too, so nothing vanishes from their map. */
        fun chosen(names: Collection<String>, old: Boolean): Set<MapKind> {
            val kinds = entries.filter { it.name in names }.toSet()
            return if (old) kinds + kinds.flatMap { SPLIT[it].orEmpty() } else kinds
        }

        /** By the plain words of our server, see OsmPlaces. */
        fun of(place: Place): MapKind = when (place.kind) {
            PlaceKind.Pool -> Pools
            PlaceKind.Rink -> Rinks
            PlaceKind.Library -> Libraries
            PlaceKind.Community -> Community
            else -> when (val what = place.category) {
                in GROCERIES -> Groceries
                in CAFES -> Cafes
                in BARS -> if (IRISH.containsMatchIn(place.name)) IrishPubs else Bars
                in PHARMACIES -> Pharmacies
                in SECOND_HAND -> SecondHand
                in FURNITURE -> Furniture
                in HARDWARE -> Hardware
                else -> if (place.kind == PlaceKind.Shop) (if (FLEA.containsMatchIn(place.name)) SecondHand else Shops) else if (what != null && "takeaway" in what.lowercase()) Takeaway else Restaurants
            }
        }
    }
}

/** So close to one of our own notes, a place of the same kind is that place under another name. */
private const val SAME_KM = 0.15

/**
 * Our own notes come first. The same place from elsewhere is left out, but not another branch of the same shop. Shops
 * and restaurants stand wall to wall, so there only one of the same name nearby is the same.
 */
fun mergePlaces(own: List<Place>, others: List<Place>): List<Place> {
    fun name(place: Place) = words(place.name).joinToString(" ")
    fun key(place: Place) = name(place) to place.city.lowercase()
    val (rows, single) = own.partition { it.kind == PlaceKind.Shop || it.kind == PlaceKind.Food }
    val known = single.map(::key).toSet()
    val points = single.groupBy { it.kind }.mapValues { (_, places) -> places.mapNotNull { it.point } }
    val named = rows.groupBy(::name)
    return (own + others.filter { other ->
        val at = other.point
        if (other.kind == PlaceKind.Shop || other.kind == PlaceKind.Food) named.isEmpty() || named[name(other)].orEmpty().none { ours ->
            ours.point.let { if (it == null || at == null) ours.city.equals(other.city, ignoreCase = true) else Geo.km(it, at) < SAME_KM }
        }
        else key(other) !in known && (at == null || points[other.kind].orEmpty().none { Geo.km(it, at) < SAME_KM })
    }).distinctBy { it.id }
}

/** A place as the map looks for it. What takes a while to work out is worked out once, and only when it is needed. */
class Listing(val place: Place) {
    val kind = MapKind.of(place)
    val hours: OpeningHours? by lazy(LazyThreadSafetyMode.PUBLICATION) { place.openingHours?.let(OpeningHours::parse) }
    /** Every word with a space before it, so that a search finds beginnings. */
    private val text by lazy(LazyThreadSafetyMode.PUBLICATION) { place.searchable().joinToString("") { " $it" } }

    /** Every word typed has to begin a word of the place, in any order. */
    fun matches(typed: List<String>) = typed.all { " $it" in text }
}

/** [fresh] knows better than what came with the app. */
fun List<Listing>.freshened(fresh: List<Place>): List<Listing> {
    if (fresh.isEmpty()) return this
    val news = fresh.associateBy { it.id }
    val here = HashSet<String>(size)
    val known = map { old -> here += old.place.id; news[old.place.id]?.let(::Listing) ?: old }
    val own = known.filter { it.place.source != OSM }.map { it.place }
    return known + mergePlaces(own, fresh.filter { it.id !in here }).drop(own.size).map(::Listing)
}

private const val OSM = "OpenStreetMap"

/** One line of the list: the place, how far it is from the start point, and whether it is open. */
class Result(val place: Place, val km: Double?, val status: PlaceStatus?)

/** [rows] are the nearest. The map shows all of them, see [thinned]. [any] is whether something was found before asking what is open. */
class Findings(val rows: List<Result>, val pins: List<Pin>, val any: Boolean) { val more: Boolean get() = pins.size > rows.size }

/** How many places the list shows at first, and how many more each time someone asks. */
const val ROWS = 120

/**
 * What the map and its list show. Whoever types looks through everything, also what is switched off. [kinds] is null on
 * one of the reader's own lists: what they put there always shows.
 */
fun lookAround(places: List<Listing>, typed: String, kinds: Set<MapKind>?, openOnly: Boolean, moment: LocalDateTime, origin: GeoPoint, rows: Int = ROWS): Findings {
    val words = words(typed)
    val found = places.filter { if (words.isNotEmpty()) it.matches(words) else kinds == null || it.kind in kinds }
    // On a list, a place with unknown hours is not dropped in silence: it stands at the end and says so.
    fun unknown(it: Listing) = kinds == null && statusAt(it.hours, moment) == null
    val open = if (!openOnly) found else found.filter { statusAt(it.hours, moment)?.open == true || unknown(it) }
    val sorted = open.map { it to it.place.point?.let { p -> Geo.km(origin, p) } }
        .sortedWith(compareBy<Pair<Listing, Double?>> { openOnly && unknown(it.first) }.thenBy(nullsLast()) { it.second })
    return Findings(
        sorted.take(rows).map { (it, km) -> Result(it.place, km, statusAt(it.hours, moment)) },
        // Our own notes and supermarkets are few and wanted, so they win the space on a crowded map.
        sorted.mapNotNull { (it, _) -> it.place.point?.let { p -> Pin(it.place.id, it.place.name, it.kind, p) } }
            .sortedBy { if (it.kind in MapKind.FIRST) (if (it.kind == MapKind.Restaurants) 1 else 0) else 2 },
        found.isNotEmpty(),
    )
}

/** Leaves out pins that would lie on top of others, earlier ones first. The nearer the map, the smaller [gapKm], the more of them show. */
fun thinned(pins: List<Pin>, gapKm: Double): List<Pin> {
    if (gapKm <= 0) return pins
    val taken = HashMap<Long, MutableList<Pin>>()
    val squeeze = cos(49.2 * PI / 180) * KM_PER_DEGREE
    fun column(p: GeoPoint) = floor(p.lon * squeeze / gapKm).toLong()
    fun row(p: GeoPoint) = floor(p.lat * KM_PER_DEGREE / gapKm).toLong()
    fun cell(x: Long, y: Long) = x * 10_000_000 + y
    return pins.filter { pin ->
        val (x, y) = column(pin.point) to row(pin.point)
        for (i in -1..1) for (j in -1..1) if (taken[cell(x + i, y + j)]?.any { Geo.km(it.point, pin.point) < gapKm } == true) return@filter false
        taken.getOrPut(cell(x, y)) { mutableListOf() } += pin
        true
    }
}

private const val KM_PER_DEGREE = 111.2

/** [mayDiffer] is true around holidays, when posted weekly hours are often wrong. */
data class PlaceStatus(val open: Boolean, val changes: LocalDateTime?, val mayDiffer: Boolean)

/** Null when the hours are missing or not fully understood. */
fun statusAt(hours: OpeningHours?, now: LocalDateTime): PlaceStatus? {
    if (hours == null) return null
    val open = hours.isOpen(now)
    val changes = if (open) hours.closesAt(now) else hours.opensAt(now)
    val days = listOfNotNull(now.date, changes?.date)
    // Christmas week is full of short days that are not public holidays.
    val always = open && changes == null
    return PlaceStatus(open, changes, mayDiffer = days.any(hours::mayDiffer) || (!always && days.any(::inChristmasWeek)))
}

private fun inChristmasWeek(date: LocalDate) = (date.month.number == 12 && date.day >= 24) || (date.month.number == 1 && date.day <= 2)

/** The app has nearly everything itself. The server only hears what someone typed, for places newer than the app. */
fun wantsLive(query: String): Boolean = query.length >= 2

/** Map data holds "www.shop.ca", empty text and worse. Only web addresses become links. */
fun webAddress(raw: String?): String? {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty() || text.any { it.isWhitespace() }) return null
    return when {
        text.startsWith("https://", ignoreCase = true) || text.startsWith("http://", ignoreCase = true) -> text
        ':' in text || '.' !in text -> null
        else -> "https://$text"
    }
}

/** "604-555-0100;604-555-0199 ext 2" gives the first number, ready to show and to dial. */
fun phoneNumber(raw: String?): Pair<String, String>? {
    val shown = raw?.split(';', ',')?.first()?.trim().orEmpty()
    val number = shown.lowercase().substringBefore("ext").substringBefore('x')
    val digits = number.filter { it in '0'..'9' }
    if (digits.length !in 7..15) return null
    val dial = if (number.trimStart().startsWith("+")) "+$digits" else if (digits.length == 10) "+1$digits" else digits
    return shown to "tel:$dial"
}

/** Where the place is, or null when the data has no coordinates. */
val Place.point: GeoPoint? get() {
    val lat = lat ?: return null
    val lon = lon ?: return null
    return GeoPoint(lat, lon)
}

/** Nearest to [origin] first, with the distance in km. Places without coordinates keep their order at the end. */
fun nearestFirst(places: List<Place>, origin: GeoPoint): List<Pair<Place, Double?>> =
    places.map { it to it.point?.let { p -> Geo.km(origin, p) } }.sortedWith(compareBy(nullsLast()) { it.second })

/** The figure for a distance in km: "0.8" up close, "12" further out. Never "0.0", so nothing looks like it is here. */
fun kmFigure(km: Double): String {
    val tenths = kotlin.math.round(km * 10).toLong().coerceAtLeast(1)
    return if (tenths >= 100) "${kotlin.math.round(km).toLong()}" else "${tenths / 10}.${tenths % 10}"
}

/** Minutes on foot, or null past [WALK_LIMIT] minutes, where a walking time stops being useful. */
fun walkMinutesUpTo(km: Double): Int? = Geo.walkMinutes(km).takeIf { it <= WALK_LIMIT }

const val WALK_LIMIT = 45

/** The short status at the end of a row. [soon] is true when it closes within the hour. */
sealed interface Trail {
    data object Open : Trail
    data class Until(val time: LocalTime, val soon: Boolean) : Trail
    data class Opens(val time: LocalTime) : Trail
    data object Closed : Trail
}

/** Null when the hours are unknown. "Until" only for closing tonight (or in the small hours), "Opens" only for later today. */
fun trailOf(status: PlaceStatus?, now: LocalDateTime): Trail? {
    status ?: return null
    val at = status.changes ?: return if (status.open) Trail.Open else Trail.Closed
    val tomorrow = now.date.plus(1, DateTimeUnit.DAY)
    return when {
        status.open && (at.date == now.date || (at.date == tomorrow && at.hour < 6)) -> {
            val minutes = (at.time.toSecondOfDay() - now.time.toSecondOfDay()) / 60 + if (at.date == tomorrow) 24 * 60 else 0
            Trail.Until(at.time, soon = minutes <= 60)
        }
        status.open -> Trail.Open
        at.date == now.date -> Trail.Opens(at.time)
        else -> Trail.Closed
    }
}

/** The way to [to] in the phone's own map app, or in Google Maps in a browser. */
fun directionsTo(to: GeoPoint, apple: Boolean = appleMaps): String =
    if (apple) "https://maps.apple.com/?daddr=${to.lat},${to.lon}" else "https://www.google.com/maps/dir/?api=1&destination=${to.lat},${to.lon}"
