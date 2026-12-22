package tech.hookin.vancsplora.server

import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import kotlin.system.exitProcess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.slf4j.LoggerFactory

fun main() {
    val log = LoggerFactory.getLogger("vancsplora")
    val config = try {
        Config.from(System.getenv())
    } catch (e: IllegalArgumentException) {
        log.error("Check the settings: {}", e.message)
        exitProcess(2)
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // An address service other than the default one has to be allowed out as well.
    val outbound = Outbound(hosts = Outbound.HOSTS + listOfNotNull(config.geocoder?.host))
    val feeds = Feeds(config, outbound).also { it.start(scope) }
    val geocoder = config.geocoder?.let { Geocoder(outbound, config) }

    val server = embeddedServer(Netty, configure = {
        connector {
            host = config.host
            port = config.port
        }
        // Small numbers: one laptop, little memory, nothing but short GET requests.
        connectionGroupSize = 1
        workerGroupSize = 2
        callGroupSize = 4
        requestReadTimeoutSeconds = 30
        responseWriteTimeoutSeconds = 15
        maxInitialLineLength = 2048
        maxHeaderSize = 8192
        maxChunkSize = 8192
    }) { api(config, feeds, geocoder = geocoder) }

    Runtime.getRuntime().addShutdownHook(Thread {
        server.stop(gracePeriodMillis = 500, timeoutMillis = 3_000)
        scope.cancel()
        outbound.close()
    })
    log.info("Listening on {}:{}", config.host, config.port)
    server.start(wait = true)
}
