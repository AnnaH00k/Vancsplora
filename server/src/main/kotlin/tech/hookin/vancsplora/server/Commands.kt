package tech.hookin.vancsplora.server

import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.exists
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.toLocalDateTime
import tech.hookin.vancsplora.model.InviteCode
import tech.hookin.vancsplora.model.MemberApi
import tech.hookin.vancsplora.model.RequestStatus

private val USAGE = """
    server                         runs the server
    server owner "Name"            makes the owner and a code for their first phone
    server device "Name"           makes a code that signs another phone in as that member
    server requests                lists the feature requests
    server request <id> <status>   changes one: ${RequestStatus.entries.joinToString()}
""".trimIndent()

/**
 * What can be done on the laptop itself. Works next to the running server, on the same database. Returns the exit code.
 * Codes are shown here and nowhere else, so nothing of this goes to the log.
 */
internal suspend fun command(args: List<String>, env: Map<String, String>, out: PrintStream, clock: Clock = Clock.System): Int {
    val known = when (args.firstOrNull()) {
        "owner", "device" -> args.size == 2
        "requests" -> args.size == 1
        "request" -> args.size == 3
        else -> false
    }
    if (!known) return 2.also { out.println(USAGE) }
    // Without it a new, empty database would appear in whatever folder someone is in.
    val folder = env["DATA_DIR"]?.trim()?.takeIf { it.isNotEmpty() }?.let { Path(it) } ?: return 2.also { out.println("Set DATA_DIR to the folder of the server, see deploy/README.md.") }
    otherOwner(folder)?.let { return 2.also { _ -> out.println("$folder belongs to the user $it. Run this as that user, see deploy/README.md.") } }
    val database = try {
        Database.open(folder)
    } catch (e: Exception) {
        return 1.also { out.println(if (e is NewerDatabase) e.message else "The database in $folder cannot be opened (${e.javaClass.simpleName}).") }
    }
    return database.use { run(args, Accounts(it, clock), out) }
}

private suspend fun run(args: List<String>, accounts: Accounts, out: PrintStream): Int {
    when (args[0]) {
        "owner" -> {
            val name = args[1].trim()
            if (name.isEmpty() || name.length > MemberApi.MAX_NAME || !isPlain(name)) return 2.also { out.println("A name needs 1 to ${MemberApi.MAX_NAME} characters.") }
            val (code, until) = accounts.makeOwner(name) ?: return 1.also { out.println("There is an owner already. For another phone: server device \"Name\"") }
            out.println("Code for the first phone, once, until ${day(until)}: ${InviteCode.show(code)}")
        }
        "device" -> {
            val found = accounts.named(args[1].trim())
            if (found.isEmpty()) return 1.also { out.println("Nobody is called that.") }
            if (found.size > 1) {
                out.println("Several members are called that. Use the id instead of the name:")
                found.forEach { out.println("${it.id}  ${it.kind}") }
                return 1
            }
            val (code, until) = accounts.newDevice(found.single())
            out.println("Code for another phone, once, until ${day(until)}: ${InviteCode.show(code)}")
        }
        "requests" -> accounts.allRequests().let { all ->
            if (all.isEmpty()) out.println("No feature requests.")
            all.forEach { out.println("${it.id}  ${it.status}  ${day(it.at)}  ${forTerminal(it.text)}") }
        }
        "request" -> {
            val status = RequestStatus.entries.firstOrNull { it.name.equals(args[2], ignoreCase = true) }
                ?: return 2.also { out.println("The status must be one of ${RequestStatus.entries.joinToString()}.") }
            accounts.decide(args[1], status) ?: return 1.also { out.println("There is no request with this id.") }
            out.println("${args[1]}  $status")
        }
    }
    return 0
}

private fun day(at: Instant) = at.toLocalDateTime(VANCOUVER).date

/** Files made by root or by oneself would lock the server out of its own database. Null when all is well. */
private fun otherOwner(folder: Path): String? =
    if (folder.exists()) runCatching { Files.getOwner(folder).name }.getOrNull()?.takeIf { it != System.getProperty("user.name") } else null
