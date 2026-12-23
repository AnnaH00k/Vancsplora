package tech.hookin.vancsplora.server

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.getPosixFilePermissions
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlinx.coroutines.runBlocking
import tech.hookin.vancsplora.model.*

internal fun Database.tables(): List<String> = runBlocking {
    read { all("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'") { it.text(0) } }
}

internal fun Database.count(table: String): Int = runBlocking { read { one("SELECT COUNT(*) FROM $table") { it.int(0) } } }!!

class DatabaseTest {
    private val folder: Path = Files.createTempDirectory("database")
    private val clock = FixedClock()

    @AfterTest
    fun tidy() {
        folder.toFile().deleteRecursively()
    }

    private fun version(database: Database) = runBlocking { database.read { one("PRAGMA user_version") { it.int(0) } } }

    @Test
    fun anEmptyFolderBecomesADatabaseAndStaysOne() = runBlocking {
        Database.open(folder).use { database ->
            assertEquals(MIGRATIONS.size, version(database))
            assertTrue(database.tables().containsAll(listOf("household", "member", "device", "invite", "connection", "kept", "search_hit", "feature_request", "push_outbox")))
            assertEquals("rw-------", PosixFilePermissions.toString(folder.resolve(Database.FILE).getPosixFilePermissions()))
            val settings = listOf("journal_mode" to "wal", "foreign_keys" to "1", "synchronous" to "1", "secure_delete" to "1", "busy_timeout" to "10000", "cache_size" to "-1024")
            for ((name, value) in settings) assertEquals(value, database.read { one("PRAGMA $name") { it.text(0) } }, name)
            assertNotNull(Accounts(database, clock).makeOwner("Ada"))
        }
        Database.open(folder).use { assertEquals(1, it.count("member")) }
    }

    @Test
    fun migrationsRunOnceAndInOrderAndAFailedOneLeavesNothing() {
        val first = listOf("CREATE TABLE a (x INTEGER)", "INSERT INTO a VALUES (1)")
        Database.open(folder, listOf(first)).close()
        assertFailsWith<Exception> { Database.open(folder, listOf(first, listOf("INSERT INTO a VALUES (2)", "INSERT INTO nowhere VALUES (1)"))) }
        Database.open(folder, listOf(first)).use { assertEquals(1, it.count("a")) }
        Database.open(folder, listOf(first, listOf("INSERT INTO a VALUES (2)"))).use {
            assertEquals(2, it.count("a"))
            assertEquals(2, version(it))
        }
    }

    @Test
    fun aNewerDatabaseIsLeftAlone() {
        Database.open(folder, MIGRATIONS + listOf(listOf("CREATE TABLE later (x INTEGER)"))).close()
        assertFailsWith<NewerDatabase> { Database.open(folder) }
        Database.open(folder, MIGRATIONS + listOf(emptyList())).use { assertTrue("later" in it.tables()) }
    }

    @Test
    fun aFailureUndoesEverything() = runBlocking {
        Database.open(folder).use { database ->
            assertFailsWith<IllegalStateException> { database.write { run("INSERT INTO household (id) VALUES (?)", "h"); error("stop") } }
            assertEquals(0, database.count("household"))
            // The next one works as if nothing had happened, and values are never read as SQL.
            database.write { run("INSERT INTO household (id) VALUES (?)", "x'); DROP TABLE member; --") }
            assertEquals(1, database.count("household"))
            assertEquals(0, database.count("member"))
        }
    }

    @Test
    fun backupsAreWholeAndOnlySevenStay() = runBlocking {
        Database.open(folder).use { database ->
            Accounts(database, clock).makeOwner("Ada")
            val backups = Backups(database, folder, clock)
            repeat(9) {
                assertTrue(backups.makeOne())
                clock.now += 1.days
            }
            val files = folder.resolve("backups").listDirectoryEntries().map { it.name }.sorted()
            assertEquals(Backups.KEEP, files.size)
            // Noon on December 20 belongs to the night before it, and so on for eight more.
            assertEquals("vancsplora-2026-12-28.db", files.last())
            // One of them, put back.
            val other = folder.resolve("other").createDirectories()
            Files.copy(folder.resolve("backups").resolve(files.last()), other.resolve(Database.FILE))
            Database.open(other).use { assertEquals("Ada", Accounts(it, clock).named("Ada").single().name) }
        }
    }

    @Test
    fun aFailedBackupIsOnlyAFailedBackup() = runBlocking {
        Database.open(folder).use { database ->
            folder.resolve("backups").writeText("in the way")
            assertFalse(Backups(database, folder, clock).makeOne())
            assertNotNull(Accounts(database, clock).makeOwner("Ada"))
            Unit
        }
    }

    // ---- The command line ----

    private fun command(vararg args: String, env: Map<String, String> = mapOf("DATA_DIR" to "$folder")): Pair<Int, String> {
        val out = ByteArrayOutputStream()
        val code = runBlocking { command(args.toList(), env, PrintStream(out, true, Charsets.UTF_8), clock) }
        return code to out.toString(Charsets.UTF_8)
    }

    private fun code(text: String) = text.substringAfterLast(": ").trim()

    @Test
    fun theOwnerIsMadeOnceWhileTheServerRuns() = runBlocking {
        Database.open(folder).use { running ->
            val accounts = Accounts(running, clock)
            val (status, text) = command("owner", "Ada")
            assertEquals(0, status, text)
            assertEquals(1, command("owner", "Eve").first)
            val session = assertNotNull(accounts.join(code(text), "ignored", Platform.Ios, "Phone"))
            assertTrue(session.account.owner)
            assertEquals("Ada", session.account.me.name)

            // Another phone for the same person, once.
            val second = command("device", "Ada")
            assertEquals(0, second.first)
            val other = assertNotNull(accounts.join(code(second.second), "x", Platform.Android, "Tablet"))
            assertEquals(session.account.me, other.account.me)
            assertEquals(2, other.account.devices.size)
            assertNull(accounts.join(code(second.second), "x", Platform.Android, "Tablet"))
            assertEquals(1, command("device", "Nobody").first)
        }
    }

    @Test
    fun featureRequestsAreShownWithoutControlCharacters() = runBlocking {
        Database.open(folder).use { running ->
            val accounts = Accounts(running, clock)
            val session = accounts.join(code(command("owner", "Ada").second), "x", Platform.Ios, "Phone")!!
            val caller = accounts.caller(session.token)!!
            // As if a check on the way in had been missed.
            val request = accounts.ask(caller, "Dark\u001B[2J mode\nplease \u009B31m \u202Enow 👍🏽")!!
            val (_, text) = command("requests")
            assertEquals("${request.id}  Received  2026-12-20  Dark [2J mode please 31m now 👍🏽", text.trimEnd())
            assertEquals(0, command("request", request.id, "ready").first)
            assertEquals(RequestStatus.Ready, accounts.requests(caller).single().status)
            assertEquals(2, command("request", request.id, "Perhaps").first)
            assertEquals(1, command("request", "nope", "Ready").first)
        }
    }

    @Test
    fun severalPeopleWithOneNameAreToldApartById() = runBlocking {
        Database.open(folder).use { running ->
            val accounts = Accounts(running, clock)
            val owner = accounts.caller(accounts.join(code(command("owner", "Ada").second), "x", Platform.Ios, "Phone")!!.token)!!
            accounts.join(accounts.invite(owner, InviteRequest(MemberKind.Alien, false))!!.code, "Ada", Platform.Ios, "Phone")
            val (status, text) = command("device", "Ada")
            assertEquals(1, status)
            assertTrue(owner.member in text)
            assertEquals(0, command("device", owner.member).first)
        }
    }

    @Test
    fun wrongCommandsExplainThemselvesAndChangeNothing() {
        for (args in listOf(arrayOf("help"), arrayOf("owner"), arrayOf("owner", "a", "b"), arrayOf("request", "x"))) {
            val (status, text) = command(*args)
            assertEquals(2, status)
            assertTrue("server owner" in text)
        }
        assertEquals(2, command("requests", env = emptyMap()).first)
        assertFalse(folder.resolve(Database.FILE).exists())
        assertEquals(2, command("owner", "a\u001Bb").first)
    }
}
