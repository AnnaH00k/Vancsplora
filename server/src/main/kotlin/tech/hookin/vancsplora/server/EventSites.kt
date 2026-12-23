package tech.hookin.vancsplora.server

import java.io.InputStream
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import tech.hookin.vancsplora.model.Api
import tech.hookin.vancsplora.model.CityEvent
import tech.hookin.vancsplora.model.Geo
import tech.hookin.vancsplora.model.GeoPoint
import tech.hookin.vancsplora.model.Topic
import tech.hookin.vancsplora.model.eventKey

/** An event as a site wrote it, before we decide whether and how to show it. */
internal class Found(
    val name: String?,
    val text: String?,
    val start: String?,
    val end: String?,
    val url: String?,
    val place: String? = null,
    val address: String? = null,
    val point: GeoPoint? = null,
    val categories: List<String> = emptyList(),
    val price: String? = null,
    val off: Boolean = false,
    /** Calendars write the day after the last one when they give only dates. */
    val endIsNextDay: Boolean = false,
)

/** Reads [SITES], two at a time and gently. Everything that comes in is untrusted text. */
class EventSites(private val out: Outbound, private val clock: Clock = Clock.System) {
    private val turns = Semaphore(2)
    private val robots = ConcurrentHashMap<String, Pair<Instant, Robots>>()

    suspend fun events(site: Site): List<CityEvent> = turns.withPermit {
        val found = when (site.kind) {
            Site.Kind.Calendar -> fetch(site, site.path, site.query) { readCalendar(it.reader().readText()) }
            Site.Kind.Library -> (1..site.pages).flatMap { page ->
                if (page > 1) delay(PAUSE)
                try {
                    fetch(site, site.path, mapOf("page" to "$page"), ::readLibrary)
                } catch (e: FetchProblem) {
                    // Fewer pages than we thought. Anything else would quietly lose events, so the last good list stays.
                    if (page > 1 && e.status in 400..499) emptyList() else throw e
                }
            }
            Site.Kind.Page -> {
                val page = fetch(site, site.path, site.query) { it.reader().readText() }
                val details = site.details
                if (details == null) readPage(page) else {
                    val paths = Regex("href=\"(?:https://${Regex.escape(site.host)})?([^\"#?]+)\"").findAll(page).map { it.groupValues[1] }
                        .filter(details::matches).distinct().take(MAX_DETAILS).toList()
                    if (paths.isEmpty()) throw FetchProblem("The page no longer links to its events")
                    var problem: FetchProblem? = null
                    val pages = paths.mapNotNull { path ->
                        delay(PAUSE)
                        try {
                            fetch(site, path) { readPage(it.reader().readText()) }
                        } catch (e: FetchProblem) {
                            problem = e
                            null
                        }
                    }
                    // A page or two about something else is normal. When most fail, the site has changed.
                    problem?.let { if (pages.size * 2 < paths.size) throw it }
                    pages.flatten()
                }
            }
        }
        val today = clock.today()
        found.mapNotNull { cityEvent(it, site, today) }.distinctBy { it.id }
    }

    private suspend fun <T> fetch(site: Site, path: String, query: Map<String, String> = emptyMap(), read: (InputStream) -> T): T {
        val asked = path + query.entries.joinToString("&", if (query.isEmpty()) "" else "?") { "${it.key}=${it.value}" }
        if (!rules(site.host).allows(asked)) throw FetchProblem("The site does not want to be read by programs")
        return out.fetch(site.host, path, query, maxBytes = MAX_BYTES, read = read)
    }

    /** Asked again every day. No robots.txt, or an empty one, means no rules, but a site that cannot answer is left alone. */
    private suspend fun rules(host: String): Robots {
        robots[host]?.takeIf { clock.now() - it.first < 1.days }?.let { return it.second }
        val fresh = try {
            out.fetch(host, "/robots.txt", maxBytes = 500_000) { Robots.parse(it.reader().readText()) }
        } catch (e: FetchProblem) {
            if (e.status in 400..499 || e.status == 200) Robots.EVERYTHING else throw e
        }
        robots[host] = clock.now() to fresh
        return fresh
    }

    private companion object {
        val PAUSE = 700.milliseconds
        const val MAX_BYTES = 6_000_000L
        const val MAX_DETAILS = 20
    }
}

// ---- Calendar files (RFC 5545) ----

internal fun readCalendar(text: String): List<Found> {
    if (!text.trimStart('\uFEFF', ' ', '\r', '\n').startsWith("BEGIN:VCALENDAR")) throw FetchProblem("The site sent no calendar")
    // A line that starts with a space continues the one before.
    val lines = text.replace("\r\n", "\n").replace("\n ", "").replace("\n\t", "").lineSequence()
    val found = mutableListOf<Found>()
    var fields: MutableMap<String, Pair<String, String>>? = null
    var inner = 0
    for (line in lines) when {
        line == "BEGIN:VEVENT" -> { fields = mutableMapOf(); inner = 0 }
        line == "END:VEVENT" -> { fields?.let { found += calendarEvent(it) }; fields = null }
        fields == null -> Unit
        // Alarms and the like have their own descriptions.
        line.startsWith("BEGIN:") -> inner++
        line.startsWith("END:") -> inner--
        inner == 0 -> {
            val colon = valueStart(line)
            if (colon > 0) fields.putIfAbsent(line.take(colon).substringBefore(';').uppercase(), line.take(colon).substringAfter(';', "") to line.substring(colon + 1))
        }
    }
    return found
}

/** The first colon outside quotes: parameters may hold quoted ones. */
private fun valueStart(line: String): Int {
    var quoted = false
    line.forEachIndexed { i, c -> if (c == '"') quoted = !quoted else if (c == ':' && !quoted) return i }
    return -1
}

private fun calendarEvent(fields: Map<String, Pair<String, String>>): Found {
    fun raw(name: String) = fields[name]?.second
    fun text(name: String) = raw(name)?.let { Regex("\\\\(.)").replace(it) { m -> if (m.groupValues[1].lowercase() == "n") " " else m.groupValues[1] } }
    val place = text("LOCATION")
    val geo = raw("GEO")?.split(';')?.mapNotNull { it.trim().toDoubleOrNull() }
    val description = text("DESCRIPTION")
    return Found(
        name = text("SUMMARY"), text = description, start = raw("DTSTART")?.let(::isoTime), end = raw("DTEND")?.let(::isoTime), url = raw("URL"),
        place = place?.substringBefore(','), address = place, point = geo?.takeIf { it.size == 2 }?.let { GeoPoint(it[0], it[1]) },
        categories = raw("CATEGORIES")?.split(Regex("(?<!\\\\),")).orEmpty(), off = raw("STATUS") == "CANCELLED",
        price = description?.let(::priceWords), endIsNextDay = "T" !in raw("DTEND").orEmpty(),
    )
}

/** "20261229T183000Z" as "2026-12-29T18:30:00Z", so every source ends up with the same kind of text. */
private fun isoTime(text: String): String? = Regex("(\\d{4})(\\d{2})(\\d{2})(?:T(\\d{2})(\\d{2})(\\d{2})(Z?))?").matchEntire(text.trim())?.destructured
    ?.let { (y, m, d, h, min, s, z) -> "$y-$m-$d" + if (h.isEmpty()) "" else "T$h:$min:$s$z" }

// ---- Library feeds (RSS by BiblioCommons) ----

private val XML: XMLInputFactory = XMLInputFactory.newInstance().apply {
    // No outside files and no made-up entities: the usual ways to attack an XML reader.
    setProperty(XMLInputFactory.SUPPORT_DTD, false)
    setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
    setProperty(XMLInputFactory.IS_COALESCING, true)
}

internal fun readLibrary(from: InputStream): List<Found> {
    val found = mutableListOf<Found>()
    val path = ArrayDeque<String>()
    var item: MutableMap<String, MutableList<String>>? = null
    val xml = synchronized(XML) { XML.createXMLStreamReader(from) }
    try {
        while (xml.hasNext()) when (xml.next()) {
            XMLStreamConstants.START_ELEMENT -> {
                path += xml.localName
                if (xml.localName == "item") item = mutableMapOf()
            }
            XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> item?.getOrPut(path.dropWhile { it != "item" }.drop(1).joinToString("/")) { mutableListOf() }?.add(xml.text)
            XMLStreamConstants.END_ELEMENT -> {
                path.removeLast()
                if (xml.localName == "item") { item?.let { found += libraryEvent(it) }; item = null }
            }
        }
    } catch (_: javax.xml.stream.XMLStreamException) {
        throw FetchProblem("The source sent something unreadable")
    } finally {
        xml.close()
    }
    return found
}

private fun libraryEvent(item: Map<String, List<String>>): Found {
    fun one(name: String) = item[name]?.joinToString("")
    val lat = one("location/latitude")?.toDoubleOrNull()
    val lon = one("location/longitude")?.toDoubleOrNull()
    return Found(
        name = one("title"), text = one("description"), start = one("start_date_local"), end = one("end_date_local"), url = one("link"),
        place = one("location/name"), address = one("location/city"), point = if (lat != null && lon != null) GeoPoint(lat, lon) else null,
        categories = item["category"].orEmpty(), price = "Free", off = listOf("is_cancelled", "is_virtual", "registration_info/is_full").any { one(it) == "true" },
    )
}

// ---- Web pages with schema.org data ----

private val SCRIPT = Regex("<script[^>]*application/ld\\+json[^>]*>(.*?)</script>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

internal fun readPage(html: String): List<Found> {
    val found = mutableListOf<Found>()
    fun walk(node: JsonElement, depth: Int) {
        if (depth > 6) return
        when (node) {
            is JsonArray -> node.forEach { walk(it, depth + 1) }
            is JsonObject -> if (types(node).any { it.endsWith("Event") }) found += pageEvent(node) else node["@graph"]?.let { walk(it, depth + 1) }
            else -> Unit
        }
    }
    SCRIPT.findAll(html).forEach { script ->
        // One broken block must not cost us the others.
        runCatching { Api.json.parseToJsonElement(script.groupValues[1].replace(Regex("[\\u0000-\\u001f]"), " ")) }.getOrNull()?.let { walk(it, 0) }
    }
    if (found.isEmpty()) throw FetchProblem("The page has no event data")
    return found
}

private fun types(node: JsonObject): List<String> = when (val type = node["@type"]) {
    is JsonArray -> type.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    is JsonPrimitive -> listOfNotNull(type.contentOrNull)
    else -> emptyList()
}

private fun pageEvent(node: JsonObject): Found {
    fun JsonElement?.first(): JsonElement? = if (this is JsonArray) firstOrNull() else this
    fun JsonObject?.text(name: String) = (this?.get(name).first() as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    val place = node["location"].first() as? JsonObject
    val offer = node["offers"].first() as? JsonObject
    val address = place.text("address") ?: (place?.get("address") as? JsonObject)?.let { a -> listOfNotNull(a.text("streetAddress"), a.text("addressLocality")).joinToString(", ") }
    val geo = place?.get("geo") as? JsonObject
    val lat = geo.text("latitude")?.toDoubleOrNull()
    val lon = geo.text("longitude")?.toDoubleOrNull()
    val description = node.text("description")
    // Many calendars write 0 when nobody filled in a price, so 0 alone is not "Free".
    val price = (offer.text("price") ?: offer.text("lowPrice"))?.toDoubleOrNull()?.takeIf { it > 0 && offer.text("priceCurrency") == "CAD" }
    val status = node.text("eventStatus").orEmpty()
    return Found(
        name = node.text("name"), text = description, start = node.text("startDate"), end = node.text("endDate"), url = node.text("url") ?: offer.text("url"),
        place = place.text("name"), address = address, point = if (lat != null && lon != null) GeoPoint(lat, lon) else null,
        price = price?.let { "$" + if (it % 1.0 == 0.0) "${it.toInt()}" else String.format(java.util.Locale.ROOT, "%.2f", it) } ?: description?.let(::priceWords),
        off = status.endsWith("Cancelled") || status.endsWith("Postponed") || node.text("eventAttendanceMode").orEmpty().endsWith("OnlineEventAttendanceMode"),
    )
}

// ---- From what a site wrote to what we show ----

private val DATE = Regex("(\\d{4}-\\d{2}-\\d{2})(?:[T ](\\d{2}:\\d{2})(?::\\d{2})?(?:\\.\\d+)?(Z)?.*)?")

/** Date and "19:30". Times with a zone are local ones already, except those that end in Z. */
internal fun dayAndTime(text: String?): Pair<LocalDate, String?>? {
    val (day, time, utc) = DATE.matchEntire(text?.trim() ?: return null)?.destructured ?: return null
    val date = LocalDate.Formats.ISO.parseOrNull(day) ?: return null
    if (time.isEmpty()) return date to null
    if (utc.isEmpty()) return date to time.takeIf { CLOCK.matches(it) }
    val local = Instant.parseOrNull("${day}T$time:00Z")?.toLocalDateTime(VANCOUVER) ?: return null
    return local.date to "%02d:%02d".format(local.hour, local.minute)
}

private val CLOCK = Regex("([01]\\d|2[0-3]):[0-5]\\d")
private val CLOSED = Regex("\\b(closure|closed|cancell?ed|postponed|sold out)\\b", RegexOption.IGNORE_CASE)
private val FULL = Regex("\\bregistration[^.!?]{0,40} is (now )?full\\b|\\bis now full\\b", RegexOption.IGNORE_CASE)
private val EXHIBITION = Regex("^exhibition\\s*[:-]\\s*", RegexOption.IGNORE_CASE)
private val ONLINE = Regex("\\b(online|virtual|zoom|webinar)\\b", RegexOption.IGNORE_CASE)

/** Null for anything over, far away in time, cancelled, online, or without a link. */
internal fun cityEvent(from: Found, site: Site, today: LocalDate): CityEvent? {
    val name = from.name?.let(::plainText)?.let(::calmed)?.replace(EXHIBITION, "")?.let { clean(it, 500) }?.let { shortened(it, 140) } ?: return null
    if (from.off || CLOSED.containsMatchIn(name) || ONLINE.containsMatchIn(name + " " + from.place.orEmpty())) return null
    if (site.only.isNotEmpty() && from.categories.none { it.trim() in site.only }) return null
    val (start, startTime) = dayAndTime(from.start) ?: return null
    val (lastDay, endTime) = dayAndTime(from.end) ?: (start to null)
    var end = if (from.endIsNextDay && lastDay > start) lastDay.minus(1, DateTimeUnit.DAY) else lastDay
    // A party until one in the morning is still one evening.
    if (startTime != null && endTime != null && end == start.plus(1, DateTimeUnit.DAY) && endTime <= "05:00") end = start
    if (end < start || end < today || start > today.plus(MAX_AHEAD, DateTimeUnit.DAY)) return null
    val url = webAddress(from.url?.let(::plainText)) ?: return null
    val whole = from.text?.let(::plainText).orEmpty().replace(LINK, " ").replace(STUCK, " ")
    if (FULL.containsMatchIn(whole)) return null
    val venue = clean(from.place?.let(::plainText), 100)?.takeIf { it.length > 2 && it.lowercase() !in NOWHERE }
    val text = whole.replace(CREDIT, "").after(name).let { if (venue == null) it else it.after(venue, within = 0) }
    val atSite = from.place == null || from.point == null && site.point != null && plain(from.place).contains(plain(site.name.removePrefix("The ")))
    val allDay = startTime == "00:00"
    return CityEvent(
        id = "${site.id}-${Integer.toHexString((url + start + startTime).hashCode())}",
        name = name,
        summary = opening(text) ?: site.name,
        topics = site.topics + topicsIn(name, text, from.categories) + if (priceIsFree(from.price)) setOf(Topic.Free) else emptySet(),
        start = start, end = end,
        startTime = startTime.takeIf { !allDay },
        endTime = endTime.takeIf { !allDay && it != startTime },
        venue = venue,
        // A site with a point is a house, and its neighbourhood says nothing about events elsewhere. The others speak for a whole city.
        area = site.area.takeIf { atSite || site.point == null },
        point = (from.point ?: site.point.takeIf { atSite })?.takeIf { it.lat in 49.0..49.5 && it.lon in -123.4..-122.3 },
        price = from.price, url = url, source = site.name,
    )
}

/** Many texts repeat dates, title and place before they begin. Cuts that, but never the start of a sentence such as "Ian Asher has ...". */
private fun String.after(words: String, within: Int = 120): String {
    val at = indexOf(words).takeIf { it in 0..within } ?: return this
    val rest = substring(at + words.length)
    val next = rest.trimStart(' ', '.', ':', ',', '-', '!')
    return if (next.firstOrNull()?.let { it.isUpperCase() || it.isDigit() } == true) next else this
}

private const val MAX_AHEAD = 200

private val LINK = Regex("https?://\\S+")

/** Some sites lose their line breaks: "Main HallSat Jan 23", "8:30pmTickets: $17". */
private val STUCK = Regex("(?<=[a-z0-9])(?=(?:Sat|Sun|Mon|Tue|Wed|Thu|Fri) [A-Z][a-z]{2} \\d|TICKETS|Tickets?:|REGISTRATION|Register|INFO|Join |Drop )")

/** What calendars put where a place should be. */
private val NOWHERE = setOf("see description", "british columbia", "vancouver", "canada", "tba", "tbd", "online")

/** "Photo: Yvonne Chew A Roundhouse partnership with ..." starts with who took the picture. */
private val CREDIT = Regex("^(photo|image)( by|:| of)[^.!?]{0,80}?(?=\\ba roundhouse )", RegexOption.IGNORE_CASE)

private val TAGS = Regex("<(script|style)[^>]*>.*?</\\1>|<[^>]{0,2000}>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
private val ENTITY = Regex("&(#x[0-9a-fA-F]{1,6}|#\\d{1,7}|[a-zA-Z]{2,8});")
private val NAMED = mapOf(
    "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "ndash" to "-", "mdash" to "-", "hellip" to "...",
    "rsquo" to "'", "lsquo" to "'", "rdquo" to "\"", "ldquo" to "\"", "eacute" to "é", "egrave" to "è", "agrave" to "à", "ccedil" to "ç", "uuml" to "ü", "ouml" to "ö", "auml" to "ä",
)

/** Without tags and entities, and only with characters the app's fonts have: no emoji, no curly quotes. */
internal fun plainText(html: String): String {
    fun decoded(text: String) = ENTITY.replace(text) { m ->
        val code = m.groupValues[1]
        val number = when {
            code.startsWith("#x") -> code.drop(2).toIntOrNull(16)
            code.startsWith("#") -> code.drop(1).toIntOrNull()
            else -> return@replace NAMED[code] ?: m.value
        }
        number?.takeIf { it in 32..0xFFFF && it !in 0xD800..0xDFFF }?.toChar()?.toString().orEmpty()
    }
    // Twice, because some sites encode what was encoded already. Tags that appear by decoding go as well.
    val text = TAGS.replace(decoded(TAGS.replace(decoded(html), " ")), " ")
    // Letters with marks the fonts lack keep the letter: many place names here are written in Salish languages.
    val simple = text.map { c -> if (c.code > 0x17F && c.isLetter()) Normalizer.normalize("$c", Normalizer.Form.NFD).first() else c }.joinToString("").replace(Regex("[\\u0300-\\u036F]+"), "")
    return simple.map { c ->
        when (c) {
            '’', '‘', '`', '´' -> '\''
            '“', '”', '„' -> '"'
            '–', '—', '−', '‐', '‑' -> '-'
            '…' -> '.'
            'ə' -> 'e'
            'ʔ' -> '\''
            else -> if (c.code <= 0xFF) c else if (c.isLetter() && c.code <= 0x17F) c else ' '
        }
    }.joinToString("").replace(Regex("\\s+"), " ").trim()
}

/** "SMALL FISH, BIG IMPACT" as "Small Fish, Big Impact". */
private fun calmed(name: String): String {
    val letters = name.filter { it.isLetter() }
    if (letters.length < 12 || letters.count { it.isUpperCase() } < letters.length * 0.8) return name
    return Regex("[\\p{L}']+").replace(name) { it.value.lowercase().replaceFirstChar(Char::uppercase) }
}

/** The first sentence, or as many words as fit. We quote no more than that and link to the page. */
private fun opening(text: String): String? {
    val words = clean(text, 1_000) ?: return null
    val sentence = Regex("^.{15,170}?(?<!\\b(?:St|Mr|Mrs|Ms|Dr|No|vs|feat|ft|Jr|Sr|Mt|Ave|[A-Z]))[.!?](?=\\s|$)").find(words)?.value
    return sentence ?: shortened(words, 150)
}

private val FREE = Regex("\\b(free admission|admission is free|free event|free entry|free to attend|free of charge|no cost)\\b", RegexOption.IGNORE_CASE)
private val DOLLARS = Regex("\\$\\s?\\d{1,4}(?:\\.\\d{2})?")
private val PRICE_WORDS = Regex("\\b(tickets?|admission|entry|cost|costs|prices?|fee|fees|per person|person|each|adults?|members?|general|students?|door|advance|child)\\b", RegexOption.IGNORE_CASE)

private fun priceIsFree(price: String?) = price == "Free"

/** Only what the text clearly says: "Free admission", or amounts with a word such as "tickets" close by, lowest to highest. */
internal fun priceWords(raw: String): String? {
    val text = raw.replace(STUCK, " ")
    val prices = DOLLARS.findAll(text)
        .filter { PRICE_WORDS.containsMatchIn(text.substring(maxOf(0, it.range.first - 45), minOf(text.length, it.range.last + 25))) }
        .map { it.value.replace(" ", "") }.distinctBy { it.drop(1).toDouble() }.sortedBy { it.drop(1).toDouble() }.toList()
    return when {
        prices.isEmpty() -> "Free".takeIf { FREE.containsMatchIn(text) }
        prices.last().drop(1).toDouble() == 0.0 -> "Free"
        prices.size == 1 -> prices.single()
        else -> "${prices.first()} to ${prices.last()}"
    }
}

private val TOPIC_WORDS = mapOf(
    Topic.Music to "concerts?|music|jazz|choir|orchestra|band|dj|singers?|songs?|symphony|opera|chamber",
    Topic.Arts to "arts?|artists?|theatre|films?|dance|exhibitions?|gallery|museum|books?|authors?|poetry|comedy|crafts?|culture|cultural",
    Topic.Food to "food|dinner|brunch|lunch|tasting|wine|beer|cooking|market|culinary|farmers",
    Topic.Outdoors to "walk|walks|hike|hikes|hiking|birding|birds?|outdoors?|swim|ski|snowshoe|cycling|trail",
    Topic.Family to "kids|child|children|famil(?:y|ies)|toddlers?|babies|baby|preschool|tweens|teens|storytime|school age|santa",
    Topic.Sports to "sports?|hockey|basketball|soccer|run|marathon|yoga|fitness",
    Topic.Seasonal to "christmas|holiday|holidays|santa|new year'?s?|lunar|halloween|easter|valentine'?s?",
).mapValues { Regex("\\b(${it.value})\\b", RegexOption.IGNORE_CASE) }

private val CHILDREN = Regex("child|babies|toddlers|tweens|teens|famil", RegexOption.IGNORE_CASE)

/** From the title and the site's own categories. The text only counts for families, where a miss matters more. */
private fun topicsIn(name: String, text: String, categories: List<String>): Set<Topic> {
    val short = "$name ${categories.joinToString(" ")}"
    // Libraries name their audience, so "family" in the text says nothing when a programme is for adults.
    val adults = categories.any { it.trim() in setOf("Adults", "Newcomers", "Seniors") } && categories.none { CHILDREN.containsMatchIn(it) }
    return TOPIC_WORDS.filter { (topic, words) -> words.containsMatchIn(short) || topic == Topic.Family && Regex("ages? \\d{1,2} ?(-|to) ?(\\d|1[0-7])\\b").containsMatchIn(text) }.keys - if (adults) setOf(Topic.Family) else emptySet()
}

/** One list from many sources: over events are left out, and the same event from a second site is dropped. Earlier sources win. */
internal fun combined(sources: List<List<CityEvent>>, today: LocalDate): List<CityEvent> {
    val seen = mutableMapOf<Pair<String, LocalDate?>, List<CityEvent>>()
    return sources.flatMap { events ->
        val fresh = events.map { (eventKey(it.name) to it.start) to it }
            .filter { (key, event) -> (event.end ?: event.start)?.let { last -> last >= today } != false && seen[key].orEmpty().none { sameEvent(it, event) } }
        fresh.forEach { (key, event) -> seen[key] = seen[key].orEmpty() + event }
        fresh.map { it.second }
    }
}

/** For events with the same name and day: story time in two libraries is not the same event. What a source leaves out does not count against it. */
private fun sameEvent(a: CityEvent, b: CityEvent): Boolean {
    if (a.source == b.source) return false
    if (a.startTime != null && b.startTime != null && a.startTime != b.startTime) return false
    val (p, q) = a.point to b.point
    if (p != null && q != null) return Geo.km(p, q) < 0.7
    // "VanDusen Garden" and "VanDusen Botanical Garden" are one place.
    fun words(event: CityEvent) = event.venue?.let(::eventKey)?.split(' ')?.toSet()
    val (v, w) = (words(a) ?: return true) to (words(b) ?: return true)
    return v.containsAll(w) || w.containsAll(v)
}

/** Cut between two words, and visibly. */
private fun shortened(text: String, max: Int): String =
    if (text.length <= max) text else text.take(max).substringBeforeLast(' ').trimEnd(',', ';', ':', '-', ' ') + "..."
