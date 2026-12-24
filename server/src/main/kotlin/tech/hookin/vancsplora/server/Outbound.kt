package tech.hookin.vancsplora.server

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.Parameters
import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.encodedPath
import io.ktor.utils.io.readBuffer
import java.io.InputStream
import java.util.zip.GZIPInputStream
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.io.asInputStream

/** A failed download. [message] is shown in /v1/health, so it must never hold an address, a key or an answer's text. */
class FetchProblem(override val message: String, val status: Int = 0) : Exception(message)

/**
 * The only way out to the internet: https, to [hosts] (normally [HOSTS]), with a size cap and a time limit, and no redirects.
 * A broken or hostile source therefore cannot send us to another machine, such as one on the home network.
 */
class Outbound(engine: HttpClientEngine? = null, private val hosts: Set<String> = HOSTS) : AutoCloseable {
    private val setup: HttpClientConfig<*>.() -> Unit = {
        followRedirects = false
        expectSuccess = false
        install(HttpTimeout)
    }
    private val http = if (engine == null) HttpClient(CIO) { setup() } else HttpClient(engine) { setup() }

    /** Sends [query] in the address, or [form] as a POST, and hands the answer to [read]. */
    suspend fun <T> fetch(
        host: String,
        path: String,
        query: Map<String, String> = emptyMap(),
        form: Map<String, String>? = null,
        maxBytes: Long,
        limit: Duration = 30.seconds,
        /** Some sources ask for a User-Agent that names the app rather than the server. */
        agent: String = USER_AGENT,
        read: (InputStream) -> T,
    ): T {
        if (host !in hosts) throw FetchProblem("Host not allowed")
        val address = URLBuilder(URLProtocol.HTTPS, host).apply {
            encodedPath = path
            query.forEach { (key, value) -> parameters.append(key, value) }
        }.build()
        val request = http.prepareRequest(address) {
            method = if (form == null) HttpMethod.Get else HttpMethod.Post
            header(HttpHeaders.UserAgent, agent)
            header(HttpHeaders.AcceptEncoding, "gzip")
            if (form != null) {
                setBody(FormDataContent(Parameters.build { form.forEach { (key, value) -> append(key, value) } }))
            }
            timeout {
                requestTimeoutMillis = limit.inWholeMilliseconds
                connectTimeoutMillis = 15_000
            }
        }
        return request.execute { response ->
            if (response.status.value != 200) throw FetchProblem("The source answered ${response.status.value}", response.status.value)
            response.bodyAsChannel().readBuffer(maxBytes + 1).use { body ->
                if (!body.request(1)) throw FetchProblem("The source sent nothing", 200)
                val raw = body.asInputStream()
                val zipped = response.headers[HttpHeaders.ContentEncoding].equals("gzip", ignoreCase = true)
                read(CappedStream(if (zipped) GZIPInputStream(raw) else raw, maxBytes))
            }
        }
    }

    override fun close() = http.close()

    companion object {
        const val OVERPASS = "overpass.private.coffee"
        const val OPEN_METEO = "api.open-meteo.com"
        const val OPEN_METEO_MARINE = "marine-api.open-meteo.com"
        const val TICKETMASTER = "app.ticketmaster.com"
        /** The Movie Database. */
        const val TMDB = "api.themoviedb.org"
        const val TMDB_IMAGES = "image.tmdb.org"
        /** The Province of British Columbia's address service. */
        const val BC_GEOCODER = "geocoder.api.gov.bc.ca"
        val HOSTS = setOf(OVERPASS, OPEN_METEO, OPEN_METEO_MARINE, TICKETMASTER, BC_GEOCODER, TMDB, TMDB_IMAGES) + SITES.map { it.host }
        const val USER_AGENT = "VancsploraServer/1.0 (+https://vancsplora.fyi)"
    }
}

/** Stops a small zipped answer from unpacking into something huge. */
private class CappedStream(private val from: InputStream, private var left: Long) : InputStream() {
    override fun read(): Int = from.read().also { if (it >= 0) count(1) }
    override fun read(b: ByteArray, off: Int, len: Int): Int = from.read(b, off, len).also { if (it > 0) count(it) }
    override fun close() = from.close()

    private fun count(read: Int) {
        left -= read
        if (left < 0) throw FetchProblem("The source sent too much")
    }
}
