package tech.hookin.vancsplora.server

import java.io.InputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.decodeFromStream
import tech.hookin.vancsplora.model.Api
import tech.hookin.vancsplora.model.Place
import tech.hookin.vancsplora.model.PlaceKind

/**
 * Places from OpenStreetMap, © OpenStreetMap contributors, ODbL 1.0.
 *
 * One question a day to the Overpass server of Private.coffee, whose terms welcome use in any project. The main
 * Overpass server asks apps to stay away, and the files of Geofabrik (1.2 GB for British Columbia) are far more than we need.
 * Nothing from another source is ever mixed into these records, so the licence's share-alike rule stays simple.
 */
class OsmPlaces(private val out: Outbound, private val metro: Metro = Metro.load()) {
    suspend fun places(old: List<Place>?): List<Place> {
        val fresh = ask(tries = 4)
        // Half the city does not close in a day. A sudden drop means the source is broken or was vandalised.
        val least = maxOf(MIN_PLACES, (old?.size ?: 0) * 7 / 10)
        if (fresh.size < least) throw FetchProblem("The source sent too few places")
        return fresh
    }

    /**
     * Some of their machines answer at once with a short error page. Asking again soon usually reaches a good one,
     * and costs them little.
     */
    private suspend fun ask(tries: Int): List<Place> {
        repeat(tries - 1) {
            try {
                return fetch()
            } catch (e: FetchProblem) {
                if (e.message != BUSY) throw e
                delay(30.seconds)
            }
        }
        return fetch()
    }

    private suspend fun fetch(): List<Place> = out.fetch(
        Outbound.OVERPASS, "/api/interpreter",
        form = mapOf("data" to QUERY),
        maxBytes = 60_000_000, limit = 4.minutes,
    ) { readPlaces(it, metro) }

    internal companion object {
        const val MIN_PLACES = 5_000
        private const val AREA = "49.00,-123.45,49.50,-122.40"
        val QUERY = """
            [out:json][timeout:180][maxsize:536870912];
            (
              nwr[shop][name]($AREA);
              nwr[amenity~"^(pharmacy|marketplace|cafe|restaurant|fast_food|bar|pub|biergarten|ice_cream|food_court|library|community_centre)$"][name]($AREA);
              nwr[leisure~"^(swimming_pool|water_park|ice_rink)$"][name]($AREA);
              nwr[leisure=sports_centre][sport~"swimming|ice_skating|ice_hockey"][name]($AREA);
            );
            out center tags qt;
        """.trimIndent()
    }
}

@Serializable
private data class Answer(val elements: List<Element>, val remark: String? = null)

@Serializable
internal data class Element(
    val type: String,
    val id: Long,
    val lat: Double? = null,
    val lon: Double? = null,
    val center: Center? = null,
    val tags: Map<String, String> = emptyMap(),
) {
    @Serializable data class Center(val lat: Double, val lon: Double)
}

@OptIn(ExperimentalSerializationApi::class)
internal fun readPlaces(from: InputStream, metro: Metro): List<Place> {
    val stream = from.buffered().apply { mark(1) }
    // A web page instead of data: one of their machines is broken.
    if (stream.read() == '<'.code) throw FetchProblem(BUSY)
    stream.reset()
    val answer = Api.json.decodeFromStream(Answer.serializer(), stream)
    // Overpass reports its own failures here, with status 200 and half the data.
    if (answer.remark != null) throw FetchProblem("The source could not finish")
    return withoutDoubles(answer.elements.mapNotNull { place(it, metro) })
}

/** Null for anything closed for good, private, unnamed, or outside Metro Vancouver. */
internal fun place(from: Element, metro: Metro): Place? {
    val tags = from.tags
    val name = clean(tags["name:en"] ?: tags["name"], 120) ?: return null
    if (CLOSED.any { tags[it] == "yes" } || tags["opening_hours"]?.trim()?.lowercase() in setOf("closed", "off")) return null
    if (tags["access"] in setOf("private", "no", "permit", "residents")) return null
    val (kind, category) = sort(tags) ?: return null
    val lat = from.center?.lat ?: from.lat ?: return null
    val lon = from.center?.lon ?: from.lon ?: return null
    val city = metro.city(lat, lon, tags["addr:city"]) ?: return null
    return Place(
        id = "osm-${from.type.first()}${from.id}",
        name = name,
        kind = kind,
        category = category,
        address = address(tags),
        area = clean(tags["addr:neighbourhood"] ?: tags["addr:suburb"], 60) ?: metro.area(lat, lon),
        city = city,
        lat = lat,
        lon = lon,
        openingHours = clean(tags["opening_hours"], 255),
        phone = phone(tags["phone"] ?: tags["contact:phone"]),
        url = webAddress((tags["website"] ?: tags["contact:website"])?.substringBefore(';')),
        source = "OpenStreetMap",
    )
}

internal const val BUSY = "The source is busy"

private val CLOSED = listOf("disused", "abandoned", "demolished", "removed")

private fun address(tags: Map<String, String>): String? {
    val street = clean(tags["addr:street"], 80) ?: return null
    val number = clean(tags["addr:housenumber"], 20) ?: return street
    val unit = clean(tags["addr:unit"], 12)
    return if (unit == null) "$number $street" else "$unit-$number $street"
}

private val PHONE = Regex("[+0-9 ().x/-]{7,30}")
private fun phone(text: String?): String? = clean(text?.substringBefore(';'), 30)?.takeIf { PHONE.matches(it) }

/** What a place is, in plain words. Pools and rinks come first because arenas often also hold a shop or a café. */
internal fun sort(tags: Map<String, String>): Pair<PlaceKind, String>? {
    val leisure = tags["leisure"]
    val sports = tags["sport"].orEmpty()
    val amenity = tags["amenity"]
    val shop = tags["shop"]?.substringBefore(';')?.trim()?.lowercase()
    return when {
        leisure == "ice_rink" || (leisure == "sports_centre" && ("ice_skating" in sports || "ice_hockey" in sports)) ->
            PlaceKind.Rink to "Ice rink"
        leisure == "water_park" -> PlaceKind.Pool to "Water park"
        leisure == "swimming_pool" || (leisure == "sports_centre" && "swimming" in sports) -> PlaceKind.Pool to "Swimming pool"
        amenity == "library" -> PlaceKind.Library to "Library"
        amenity == "community_centre" -> PlaceKind.Community to "Community centre"
        amenity == "pharmacy" -> PlaceKind.Shop to "Pharmacy"
        amenity in FOOD -> PlaceKind.Food to food(amenity!!, tags["cuisine"])
        amenity == "marketplace" -> PlaceKind.Shop to "Market"
        shop != null && shop !in NOT_SHOPS -> PlaceKind.Shop to (SHOPS[shop] ?: otherShop(shop))
        else -> null
    }
}

private val NOT_SHOPS = setOf("", "no", "vacant", "closed", "disused", "storage_rental", "outpost")

private val FOOD = mapOf(
    "cafe" to "Café", "restaurant" to "Restaurant", "fast_food" to "Takeaway", "bar" to "Bar", "pub" to "Pub",
    "biergarten" to "Beer garden", "ice_cream" to "Ice cream shop", "food_court" to "Food court",
)

private fun food(amenity: String, cuisine: String?): String {
    val plain = FOOD.getValue(amenity)
    val kind = cuisine?.substringBefore(';')?.trim()?.lowercase()?.replace('_', ' ')?.takeIf { Regex("[a-z ]{3,24}").matches(it) }
    return when {
        kind == null || amenity !in setOf("restaurant", "fast_food") -> plain
        kind in setOf("regional", "international", "local", "other", "coffee shop") -> plain
        kind in COUNTRIES -> kind.replaceFirstChar(Char::uppercase) + if (amenity == "restaurant") " restaurant" else " takeaway"
        else -> "$plain: $kind"
    }
}

private val COUNTRIES = setOf(
    "afghan", "african", "american", "asian", "brazilian", "british", "cajun", "canadian", "cantonese", "caribbean", "chinese", "ethiopian",
    "filipino", "french", "german", "greek", "hawaiian", "indian", "indonesian", "iranian", "irish", "italian", "jamaican", "japanese",
    "korean", "lebanese", "malaysian", "mediterranean", "mexican", "middle eastern", "pakistani", "persian", "peruvian", "polish",
    "portuguese", "russian", "salvadoran", "shanghainese", "sichuan", "singaporean", "spanish", "sri lankan", "szechuan", "taiwanese",
    "thai", "tibetan", "turkish", "ukrainian", "vegan", "vegetarian", "vietnamese",
)

/** Common shop tags. The rest become "Garden furniture shop" and the like. */
private val SHOPS = mapOf(
    "yes" to "Shop", "supermarket" to "Supermarket", "convenience" to "Corner store", "greengrocer" to "Fruit and vegetable shop",
    "grocery" to "Grocery store", "health_food" to "Health food shop", "deli" to "Deli", "butcher" to "Butcher", "seafood" to "Fish shop",
    "bakery" to "Bakery", "pastry" to "Pastry shop", "confectionery" to "Sweet shop", "chocolate" to "Chocolate shop",
    "cheese" to "Cheese shop", "coffee" to "Coffee shop", "tea" to "Tea shop", "alcohol" to "Liquor store", "wine" to "Wine shop",
    "beverages" to "Drinks shop", "department_store" to "Department store", "general" to "General store", "mall" to "Shopping centre",
    "variety_store" to "Dollar store", "charity" to "Thrift store", "second_hand" to "Second-hand shop", "clothes" to "Clothing shop",
    "shoes" to "Shoe shop", "jewelry" to "Jeweller", "bag" to "Bag shop", "boutique" to "Boutique", "tailor" to "Tailor",
    "fabric" to "Fabric shop", "bicycle" to "Bicycle shop", "sports" to "Sports shop", "outdoor" to "Outdoor equipment shop",
    "ski" to "Ski shop", "surf" to "Surf shop", "scuba_diving" to "Diving shop", "fishing" to "Fishing shop", "car" to "Car dealer",
    "car_repair" to "Car repair", "car_parts" to "Car parts shop", "tyres" to "Tire shop", "motorcycle" to "Motorcycle shop",
    "electronics" to "Electronics shop", "computer" to "Computer shop", "mobile_phone" to "Mobile phone shop", "hifi" to "Audio shop",
    "furniture" to "Furniture shop", "bed" to "Mattress shop", "kitchen" to "Kitchen shop", "houseware" to "Housewares shop",
    "interior_decoration" to "Home decor shop", "doityourself" to "Hardware and building store", "hardware" to "Hardware store",
    "paint" to "Paint shop", "garden_centre" to "Garden centre", "florist" to "Florist", "pet" to "Pet shop", "pet_grooming" to "Pet groomer",
    "books" to "Bookshop", "stationery" to "Stationery shop", "gift" to "Gift shop", "toys" to "Toy shop", "games" to "Games shop",
    "video_games" to "Video game shop", "music" to "Music shop", "musical_instrument" to "Musical instrument shop", "art" to "Art shop",
    "craft" to "Craft supplies shop", "photo" to "Photo shop", "copyshop" to "Copy shop", "newsagent" to "Newsagent", "kiosk" to "Kiosk",
    "chemist" to "Drugstore", "cosmetics" to "Cosmetics shop", "beauty" to "Beauty salon", "hairdresser" to "Hairdresser",
    "massage" to "Massage", "tattoo" to "Tattoo studio", "optician" to "Optician", "hearing_aids" to "Hearing aid shop",
    "medical_supply" to "Medical supply shop", "laundry" to "Laundry", "dry_cleaning" to "Dry cleaner", "travel_agency" to "Travel agency",
    "ticket" to "Ticket shop", "locksmith" to "Locksmith", "cannabis" to "Cannabis store", "tobacco" to "Tobacco shop",
    "e-cigarette" to "Vape shop", "baby_goods" to "Baby shop", "antiques" to "Antique shop", "frame" to "Picture framer",
    "funeral_directors" to "Funeral home", "pawnbroker" to "Pawnbroker", "party" to "Party supplies shop", "rental" to "Rental shop",
    "shoe_repair" to "Shoe repair", "watches" to "Watch shop", "wholesale" to "Wholesale store", "money_lender" to "Money lender",
    "nutrition_supplements" to "Supplements shop", "lottery" to "Lottery kiosk", "appliance" to "Appliance shop",
)

private fun otherShop(tag: String): String {
    val words = tag.replace('_', ' ').takeIf { Regex("[a-z -]{3,30}").matches(it) } ?: return "Shop"
    return words.replaceFirstChar(Char::uppercase) + " shop"
}

/** A shop is often on the map twice, as a point and as its building. Keeps the one that says more. */
internal fun withoutDoubles(places: List<Place>): List<Place> {
    val kept = mutableListOf<Place>()
    places.groupBy { plain(it.name) to it.kind }.values.forEach { same ->
        val chosen = mutableListOf<Place>()
        same.sortedWith(compareByDescending<Place>(::details).thenBy { it.id }).forEach { one ->
            if (chosen.none { metres(it, one) < 60 }) chosen += one
        }
        kept += chosen
    }
    return kept
}

private fun details(place: Place): Int = listOfNotNull(place.openingHours, place.address, place.url, place.phone).size

private fun metres(a: Place, b: Place): Double {
    val north = abs(a.lat!! - b.lat!!) * 111_000
    val east = abs(a.lon!! - b.lon!!) * 111_000 * cos(Math.toRadians(a.lat!!))
    return hypot(north, east)
}
