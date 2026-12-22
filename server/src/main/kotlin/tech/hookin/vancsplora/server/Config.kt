package tech.hookin.vancsplora.server

import java.net.URI
import java.nio.file.Path
import kotlin.io.path.Path

/** Everything that can be set from outside. Read once at start, from environment variables. */
class Config(
    val host: String = "127.0.0.1",
    val port: Int = 8080,
    /** The public domain. Only this one and its `www.` may call the API from a browser. */
    val domain: String = "vancsplora.fyi",
    /** Also lets web pages on this computer call the API. Never set on a public server. */
    val development: Boolean = false,
    val dataDir: Path = Path("data"),
    /** Addresses whose `CF-Connecting-IP` header we believe. Loopback is where cloudflared connects from. */
    val trustedProxies: Set<String> = setOf("127.0.0.1", "0:0:0:0:0:0:0:1"),
    val ticketmasterKey: String? = null,
    /** Ticketmaster event ids to leave out, for when an organiser asks for a removal. */
    val hiddenEvents: Set<String> = emptySet(),
    /** Where address search goes. Null switches it off, for when OpenStreetMap asks us to stop. */
    val geocoder: Endpoint? = Endpoint(Outbound.BC_GEOCODER, ""),
    /** Sent to the address service so it knows which app is asking. */
    val geocoderAgent: String = "Vancsplora/1.0 (+https://vancsplora.fyi)",
) {
    /** Leaves the key out, so printing this by accident is harmless. */
    override fun toString() = "Config(host=$host, port=$port, domain=$domain, development=$development)"

    companion object {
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
                dataDir = value("DATA_DIR")?.let { Path(it) } ?: default.dataDir,
                trustedProxies = list("TRUSTED_PROXIES")?.map {
                    requireNotNull(canonicalAddress(it)) { "TRUSTED_PROXIES must be IP addresses separated by commas" }
                }?.toSet() ?: default.trustedProxies,
                ticketmasterKey = value("TICKETMASTER_API_KEY"),
                hiddenEvents = list("HIDDEN_EVENTS") ?: emptySet(),
                geocoder = when (val url = value("GEOCODER_URL")) {
                    null -> default.geocoder
                    "off" -> null
                    else -> endpoint(url, "GEOCODER_URL")
                },
                geocoderAgent = value("GEOCODER_USER_AGENT")?.also {
                    require(it.length <= 200 && it.all { c -> c in ' '..'~' }) { "GEOCODER_USER_AGENT must be plain text" }
                } ?: default.geocoderAgent,
            )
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

        /** A name, never a bare IP address: the last part has to start with a letter. */
        private val HOST = Regex("([a-z0-9-]+\\.)+[a-z][a-z0-9-]*")
        private val PATH = Regex("(/[A-Za-z0-9_-]+)*")
    }
}

/** A place on the internet that is always reached over https: a host and a path that starts with "/" or is empty. */
class Endpoint(val host: String, val path: String)
