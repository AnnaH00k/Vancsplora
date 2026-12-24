package tech.hookin.vancsplora.server

import java.net.URI
import java.nio.file.Path
import kotlin.io.path.Path
import kotlinx.datetime.LocalTime

/** Everything that can be set from outside. Read once at start, from environment variables. */
class Config(
    val host: String = "127.0.0.1",
    val port: Int = 8080,
    /** The public domain. Only this one and its `www.` may call the API from a browser. */
    val domain: String = "vancsplora.fyi",
    /** Also lets web pages on this computer call the API. Never set on a public server. */
    val development: Boolean = false,
    val dataDir: Path = Path("data"),
    /** More websites that may call the API from a browser, as host names; always https. For example annah00k.github.io. */
    val allowedOrigins: Set<String> = emptySet(),
    /** Addresses whose [clientHeader] we believe. Loopback is where cloudflared and tailscaled connect from. */
    val trustedProxies: Set<String> = setOf("127.0.0.1", "0:0:0:0:0:0:0:1"),
    /** Where the proxy writes the visitor's address: Cloudflare uses its own header, Tailscale Funnel X-Forwarded-For. */
    val clientHeader: String = CLOUDFLARE,
    val ticketmasterKey: String? = null,
    /** The free key of The Movie Database. Null switches the search for movies and series off. */
    val tmdbKey: String? = null,
    /** When events are fetched, on Vancouver's clock, wherever the server stands. */
    val eventTimes: List<LocalTime> = listOf(LocalTime(6, 0), LocalTime(12, 0), LocalTime(19, 0)),
    /** Event ids, or the start of their web addresses, to leave out, for when an organiser asks for a removal. */
    val hiddenEvents: Set<String> = emptySet(),
    /** Where address search goes. Null switches it off, for when OpenStreetMap asks us to stop. */
    val geocoder: Endpoint? = Endpoint(Outbound.BC_GEOCODER, ""),
    /** Sent to the address service so it knows which app is asking. */
    val geocoderAgent: String = "Vancsplora/1.0 (+https://vancsplora.fyi)",
    /** Notifications to iPhones. Null switches them off. */
    val apns: ApnsSettings? = null,
    /** Google's file with the key for notifications to Android phones. Null switches them off. */
    val fcmFile: Path? = null,
) {
    /** Leaves the key out, so printing this by accident is harmless. */
    override fun toString() = "Config(host=$host, port=$port, domain=$domain, development=$development)"

    /** True when the header is a list that each proxy adds to. Only the last entry was written by our own proxy. */
    val clientHeaderIsList: Boolean get() = clientHeader == FORWARDED_FOR

    companion object {
        const val CLOUDFLARE = "CF-Connecting-IP"
        const val FORWARDED_FOR = "X-Forwarded-For"

        fun from(env: Map<String, String>): Config {
            fun value(name: String) = env[name]?.trim()?.takeIf { it.isNotEmpty() }
            fun list(name: String) = value(name)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
            val default = Config()
            return Config(
                host = value("HOST") ?: default.host,
                port = value("PORT")?.let { text ->
                    requireNotNull(text.toIntOrNull()?.takeIf { it in 1..65535 }) { "PORT must be a number from 1 to 65535" }
                } ?: default.port,
                domain = value("DOMAIN")?.also {
                    require(Regex("[a-z0-9-]+(\\.[a-z0-9-]+)+").matches(it)) { "DOMAIN must look like example.com" }
                } ?: default.domain,
                development = value("DEVELOPMENT") == "true",
                allowedOrigins = list("ALLOWED_ORIGINS")?.map { origin(it) }?.toSet() ?: default.allowedOrigins,
                dataDir = value("DATA_DIR")?.let { Path(it) } ?: default.dataDir,
                trustedProxies = list("TRUSTED_PROXIES")?.map {
                    requireNotNull(canonicalAddress(it)) { "TRUSTED_PROXIES must be IP addresses separated by commas" }
                }?.toSet() ?: default.trustedProxies,
                clientHeader = value("CLIENT_IP_HEADER")?.let { name ->
                    requireNotNull(listOf(CLOUDFLARE, FORWARDED_FOR).firstOrNull { it.equals(name, ignoreCase = true) }) {
                        "CLIENT_IP_HEADER must be $CLOUDFLARE or $FORWARDED_FOR"
                    }
                } ?: default.clientHeader,
                ticketmasterKey = value("TICKETMASTER_API_KEY"),
                tmdbKey = value("TMDB_API_KEY")?.also {
                    require(TMDB_KEY.matches(it)) { "TMDB_API_KEY must be the short API key, 32 letters and numbers, not the read access token" }
                },
                eventTimes = list("EVENT_TIMES")?.map { text ->
                    requireNotNull(runCatching { LocalTime.parse(text) }.getOrNull()?.takeIf { text.length == 5 }) { "EVENT_TIMES must look like 06:00,12:00,19:00" }
                }?.sorted() ?: default.eventTimes,
                hiddenEvents = list("HIDDEN_EVENTS") ?: emptySet(),
                geocoder = when (val url = value("GEOCODER_URL")) {
                    null -> default.geocoder
                    "off" -> null
                    else -> endpoint(url, "GEOCODER_URL")
                },
                geocoderAgent = value("GEOCODER_USER_AGENT")?.also {
                    require(it.length <= 200 && it.all { c -> c in ' '..'~' }) { "GEOCODER_USER_AGENT must be plain text" }
                } ?: default.geocoderAgent,
                apns = apns(::value),
                fcmFile = value("FCM_SERVICE_ACCOUNT_FILE")?.let { Path(it) },
            )
        }

        private fun apns(value: (String) -> String?): ApnsSettings? {
            val names = listOf("APNS_KEY_FILE", "APNS_KEY_ID", "APNS_TEAM_ID", "APNS_TOPIC")
            val given = names.mapNotNull(value)
            if (given.isEmpty()) return null
            require(given.size == names.size) { "Set all of ${names.joinToString()}, or none of them" }
            val (file, key, team, topic) = given
            require(APPLE_ID.matches(key) && APPLE_ID.matches(team)) { "APNS_KEY_ID and APNS_TEAM_ID must be 10 capital letters and numbers" }
            require(HOST.matches(topic.lowercase())) { "APNS_TOPIC must be the app's bundle id" }
            val sandbox = value("APNS_SANDBOX") ?: "false"
            require(sandbox == "true" || sandbox == "false") { "APNS_SANDBOX must be true or false" }
            return ApnsSettings(Path(file), key, team, topic, sandbox == "true")
        }

        /** Only https, a plain host and a plain path: no port, no user name, no query. */
        private fun endpoint(text: String, name: String): Endpoint {
            val uri = runCatching { URI(text) }.getOrNull()
            val path = uri?.rawPath.orEmpty().trimEnd('/')
            val fine = uri != null && uri.scheme == "https" && uri.rawUserInfo == null && uri.port == -1 &&
                uri.rawQuery == null && uri.rawFragment == null && uri.host?.let(HOST::matches) == true && PATH.matches(path)
            require(fine) { "$name must look like https://example.com or be off" }
            return Endpoint(uri.host, path)
        }

        /** "https://annah00k.github.io" becomes "annah00k.github.io". Only https, a plain host and nothing after it. */
        private fun origin(text: String): String {
            val uri = runCatching { URI(text.trimEnd('/')) }.getOrNull()
            val fine = uri != null && uri.scheme == "https" && uri.rawUserInfo == null && uri.port == -1 &&
                uri.rawPath.isNullOrEmpty() && uri.rawQuery == null && uri.rawFragment == null && uri.host?.let(HOST::matches) == true
            require(fine) { "ALLOWED_ORIGINS must look like https://example.com, several with commas" }
            return uri.host
        }

        /** A name, never a bare IP address: the last part has to start with a letter. */
        private val HOST = Regex("([a-z0-9-]+\\.)+[a-z][a-z0-9-]*")
        private val APPLE_ID = Regex("[A-Z0-9]{10}")
        private val TMDB_KEY = Regex("[0-9a-f]{32}")
        private val PATH = Regex("(/[A-Za-z0-9_-]+)*")
    }
}

/** A place on the internet that is always reached over https: a host and a path that starts with "/" or is empty. */
class Endpoint(val host: String, val path: String)

/** How to reach iPhones: the key [file] from Apple with its id, the team, and the app's bundle id as [topic]. */
class ApnsSettings(val file: Path, val keyId: String, val teamId: String, val topic: String, /** For apps started from Xcode. */ val sandbox: Boolean)
