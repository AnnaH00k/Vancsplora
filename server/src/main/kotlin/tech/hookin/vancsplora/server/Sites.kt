package tech.hookin.vancsplora.server

import tech.hookin.vancsplora.model.GeoPoint
import tech.hookin.vancsplora.model.Topic

/**
 * A website whose events we read. Every one was checked by hand: it offers the data for machines and its robots.txt
 * allows it, which is checked again before every reading.
 *
 * To add one, add a line to [SITES]. Its host is then allowed out, and /v1/health shows whether it delivers.
 */
class Site(
    val id: String,
    /** Shown beside the event. */
    val name: String,
    val host: String,
    val path: String,
    val kind: Kind,
    val query: Map<String, String> = emptyMap(),
    /** For events at the site's own house, or when an event names no place. */
    val area: String? = null,
    val point: GeoPoint? = null,
    /** True of everything this site lists. */
    val topics: Set<Topic> = emptySet(),
    /** How many pages of a feed to read. */
    val pages: Int = 1,
    /** For a [Kind.Page] that only links to its events: what those links look like. */
    val details: Regex? = null,
    /** When set, only events with one of these words in their categories. */
    val only: Set<String> = emptySet(),
) {
    enum class Kind { Calendar, Library, Page }
}

private val ICAL = mapOf("ical" to "1")
private const val LIBRARIES = "gateway.bibliocommons.com"

val SITES = listOf(
    Site("vpl", "Vancouver Public Library", LIBRARIES, "/v2/libraries/vpl/rss/events", Site.Kind.Library, pages = 8),
    Site("richmond-library", "Richmond Public Library", LIBRARIES, "/v2/libraries/yourlibrary/rss/events", Site.Kind.Library, pages = 3),
    Site("roundhouse", "Roundhouse", "www.roundhouse.ca", "/events/list/", Site.Kind.Calendar, ICAL, "Yaletown", GeoPoint(49.2733, -123.1218)),
    Site("ubc", "UBC Events", "events.ubc.ca", "/events/", Site.Kind.Calendar, ICAL, "UBC", GeoPoint(49.2664, -123.2498), only = setOf("Audience - All", "Audience – Community")),
    Site("pne", "PNE", "pne.ca", "/events/", Site.Kind.Calendar, ICAL, "Hastings-Sunrise", GeoPoint(49.2825, -123.0425)),
    Site("stanley-park", "Stanley Park Ecology", "stanleyparkecology.ca", "/events/", Site.Kind.Calendar, ICAL, "Stanley Park", GeoPoint(49.2959, -123.1382), setOf(Topic.Outdoors)),
    Site("dance-centre", "The Dance Centre", "thedancecentre.ca", "/performances-events/", Site.Kind.Calendar, ICAL, "Downtown", GeoPoint(49.2791, -123.1262), setOf(Topic.Arts)),
    Site("west-end", "West End BIA", "westendbia.com", "/events/", Site.Kind.Calendar, ICAL, "West End", GeoPoint(49.2866, -123.1370)),
    Site("dunbar", "Dunbar Community Centre", "www.dunbarcentre.org", "/events/", Site.Kind.Calendar, ICAL, "Dunbar-Southlands", GeoPoint(49.2430, -123.1866)),
    Site("nature-vancouver", "Nature Vancouver", "naturevancouver.ca", "/events/", Site.Kind.Calendar, ICAL, topics = setOf(Topic.Outdoors)),
    Site("coquitlam", "Visit Coquitlam", "visitcoquitlam.ca", "/events/", Site.Kind.Calendar, ICAL, "Coquitlam"),
    Site("richmond-arts", "Richmond Arts Coalition", "richmondartscoalition.com", "/events/", Site.Kind.Calendar, ICAL, "Richmond", topics = setOf(Topic.Arts)),
    Site("bach-choir", "Vancouver Bach Choir", "vancouverbachchoir.com", "/events/", Site.Kind.Calendar, ICAL, topics = setOf(Topic.Music)),
    Site("farm-folk", "FarmFolk CityFolk", "farmfolkcityfolk.ca", "/events/", Site.Kind.Calendar, ICAL, topics = setOf(Topic.Food)),
    Site("burnaby", "Tourism Burnaby", "tourismburnaby.com", "/events/", Site.Kind.Page, area = "Burnaby"),
    Site("visit-richmond", "Visit Richmond", "www.visitrichmondbc.com", "/events/", Site.Kind.Page, area = "Richmond"),
    Site(
        "viff", "VIFF Centre", "viff.org", "/whats-on/", Site.Kind.Page, area = "Downtown", point = GeoPoint(49.2786, -123.1246), topics = setOf(Topic.Arts),
        details = Regex("/whats-on/[a-z0-9-]+/"),
    ),
)
