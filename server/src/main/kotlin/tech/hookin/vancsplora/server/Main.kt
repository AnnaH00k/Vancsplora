package tech.hookin.vancsplora.server

import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream
import kotlin.system.exitProcess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory

/** Without arguments this is the server, otherwise one of the commands in [command]. */
fun main(args: Array<String>) {
    // Over ssh and sudo there is often no language set, and then Java would turn every umlaut into a question mark.
    if (args.isNotEmpty()) exitProcess(runBlocking { command(args.toList(), System.getenv(), PrintStream(FileOutputStream(FileDescriptor.out), true, Charsets.UTF_8)) })
    val log = LoggerFactory.getLogger("vancsplora")
    val (config, senders) = try {
        Config.from(System.getenv()).let { it to senders(it) }
    } catch (e: IllegalArgumentException) {
        log.error("Check the settings: {}", e.message)
        exitProcess(2)
    }
    val database = try {
        Database.open(config.dataDir)
    } catch (e: Exception) {
        log.error("The database cannot be opened: {}", if (e is NewerDatabase) e.message else e.javaClass.simpleName)
        exitProcess(2)
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // An address service other than the default one has to be allowed out as well.
    val outbound = Outbound(hosts = Outbound.HOSTS + listOfNotNull(config.geocoder?.host))
    val feeds = Feeds(config, outbound).also { it.start(scope) }
    val geocoder = config.geocoder?.let { Geocoder(outbound, config) }
    val titles = config.tmdbKey?.let { Titles(outbound, it) }
    val posters = titles?.let { Posters(outbound, config.dataDir.resolve("posters")) }

    val accounts = Accounts(database)
    val searches = Searches(database, feeds)
    val members = Members(accounts, Keeping(accounts), searches, Crew(accounts), HouseholdLists(accounts), Hunting(feeds.eventSources(), { feeds.events().mapTo(HashSet()) { it.id } }, scope))
    scope.launch { searches.run(config.eventTimes, feeds::eventsSettled) }
    scope.launch { Outbox(database, senders).run() }
    scope.launch { Backups(database, config.dataDir).run() }

    val server = embeddedServer(Netty, configure = { small(config.host, config.port) }) { api(config, feeds, geocoder = geocoder, titles = titles, posters = posters, members = members) }

    Runtime.getRuntime().addShutdownHook(Thread {
        server.stop(gracePeriodMillis = 500, timeoutMillis = 3_000)
        scope.cancel()
        outbound.close()
        database.close()
    })
    log.info("Listening on {}:{}, push to {}", config.host, config.port, senders.keys.joinToString(" and ").ifEmpty { "nobody" })
    server.start(wait = true)
}

/** Small numbers: one laptop, little memory, short requests. Bodies have their own limits, and so have the lines of [Live], see Members.kt. */
internal fun NettyApplicationEngine.Configuration.small(host: String, port: Int) {
    connector {
        this.host = host
        this.port = port
    }
    connectionGroupSize = 1
    workerGroupSize = 2
    callGroupSize = 4
    requestReadTimeoutSeconds = 30
    responseWriteTimeoutSeconds = 15
    maxInitialLineLength = 2048
    maxHeaderSize = 8192
    maxChunkSize = 8192
}
