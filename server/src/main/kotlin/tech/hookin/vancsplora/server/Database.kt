package tech.hookin.vancsplora.server

import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.listDirectoryEntries
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.sqlite.SQLiteConfig

/** The file was written by a newer server. Going on could destroy what that one saved. */
class NewerDatabase(found: Int, known: Int) : Exception("The database has version $found, this server knows only up to $known. Install the newer server again.")

/**
 * Everything the server knows about members, in one SQLite file. One connection, used by one piece of work at a time:
 * plenty for a family, and it needs little memory. The commands in [command] open the same file from a second process;
 * write-ahead logging and a waiting time keep the two apart.
 */
class Database private constructor(private val file: Path, private val connection: Connection) : AutoCloseable {
    private val turn = Mutex()

    /** Everything in [work] happens, or nothing. It may not suspend, so nobody waits for the network while holding the file. */
    suspend fun <T> write(work: Tx.() -> T): T = inTurn("BEGIN IMMEDIATE", work)

    /** Sees one state of the file from beginning to end. */
    suspend fun <T> read(work: Tx.() -> T): T = inTurn("BEGIN", work)

    private suspend fun <T> inTurn(begin: String, work: Tx.() -> T): T =
        withContext(Dispatchers.IO) { turn.withLock { connection.transaction(begin, work) } }

    /** Empties the log file, so that what was deleted is really gone from the disk. */
    suspend fun forget() = withContext(Dispatchers.IO) { turn.withLock { connection.simple("PRAGMA wal_checkpoint(TRUNCATE)") } }

    /** A whole, tidy copy, on which [without] has run. Has its own connection, so requests go on meanwhile. [target] must not exist. */
    suspend fun copyTo(target: Path, without: List<String> = emptyList()) = withContext(Dispatchers.IO) {
        connect(file).use { own -> own.prepareStatement("VACUUM INTO ?").use { it.setString(1, "${target.toAbsolutePath()}"); it.execute() } }
        if (without.isNotEmpty()) SQLiteConfig().createConnection("jdbc:sqlite:${target.toAbsolutePath()}").use { copy ->
            // Written over in place, without a second file that would hold it once more.
            listOf("journal_mode = MEMORY", "secure_delete = ON").forEach { copy.simple("PRAGMA $it") }
            copy.transaction("BEGIN IMMEDIATE") { without.forEach { run(it) } }
        }
    }

    override fun close() = runBlocking { turn.withLock { connection.close() } }

    companion object {
        const val FILE = "vancsplora.db"

        /** Opens [FILE] in [folder], and makes or updates it first when needed. */
        fun open(folder: Path, migrations: List<List<String>> = MIGRATIONS): Database {
            folder.createDirectories()
            // The driver unpacks a native library. In the temporary folder that fails when it does not allow programs.
            if (System.getProperty(UNPACK) == null) {
                val native = folder.resolve("native").createDirectories()
                // Left behind by a server that was killed. One that still runs has long loaded its own.
                runCatching { native.listDirectoryEntries().filter { it.getLastModifiedTime().toMillis() < System.currentTimeMillis() - 86_400_000 }.forEach { it.deleteIfExists() } }
                System.setProperty(UNPACK, "${native.toAbsolutePath()}")
            }
            val file = folder.resolve(FILE)
            // SQLite gives its other files the same rights as this one.
            if (!file.exists()) runCatching { file.createFile(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))) }
            val connection = connect(file)
            try {
                connection.migrate(migrations)
            } catch (e: Throwable) {
                connection.close()
                throw e
            }
            return Database(file, connection)
        }

        private const val UNPACK = "org.sqlite.tmpdir"

        private fun connect(file: Path): Connection {
            val connection = SQLiteConfig().apply { setBusyTimeout(10_000) }.createConnection("jdbc:sqlite:${file.toAbsolutePath()}")
            try {
                for (setting in SETTINGS) connection.simple("PRAGMA $setting")
            } catch (e: Throwable) {
                connection.close()
                throw e
            }
            return connection
        }

        private val SETTINGS = listOf(
            "journal_mode = WAL", "synchronous = NORMAL", "foreign_keys = ON",
            // Overwrites what is deleted instead of only marking it as free.
            "secure_delete = ON",
            // 1 MB, and nothing in temporary files. The whole service has 420 MB.
            "cache_size = -1024", "temp_store = MEMORY", "journal_size_limit = 4194304",
        )

        private fun Connection.migrate(migrations: List<List<String>>) {
            while (true) {
                // Looked up inside the transaction: a command may be doing the same at this moment.
                val done = transaction("BEGIN IMMEDIATE") {
                    val version = one("PRAGMA user_version") { it.int(0) }!!
                    if (version > migrations.size) throw NewerDatabase(version, migrations.size)
                    if (version == migrations.size) return@transaction true
                    migrations[version].forEach { run(it) }
                    run("PRAGMA user_version = ${version + 1}")
                    false
                }
                if (done) return
            }
        }
    }
}

/** What can be done inside a transaction. Values are always bound and never part of the SQL. */
class Tx internal constructor(private val connection: Connection) {
    /** How many rows changed. */
    fun run(sql: String, vararg values: Any?): Int = prepared(sql, values) { it.executeUpdate() }

    /** Rows until [read] has seen all of them. */
    fun <T> all(sql: String, vararg values: Any?, read: (Row) -> T): List<T> = prepared(sql, values) { statement ->
        statement.executeQuery().use { set -> buildList { val row = Row(set); while (set.next()) add(read(row)) } }
    }

    /** The first row, or null when there is none. */
    fun <T> one(sql: String, vararg values: Any?, read: (Row) -> T): T? = all(sql, *values, read = read).firstOrNull()

    /** Row by row until [read] says that it has enough. */
    fun each(sql: String, vararg values: Any?, read: (Row) -> Boolean) = prepared(sql, values) { statement ->
        statement.executeQuery().use { set -> val row = Row(set); while (set.next() && read(row)) { /* read does the work */ } }
    }

    private inline fun <T> prepared(sql: String, values: Array<out Any?>, use: (PreparedStatement) -> T): T = connection.prepareStatement(sql).use { statement ->
        values.forEachIndexed { i, value ->
            when (value) {
                is Boolean -> statement.setInt(i + 1, if (value) 1 else 0)
                is Enum<*> -> statement.setString(i + 1, value.name)
                null, is String, is Int, is Long, is Double -> statement.setObject(i + 1, value)
                else -> error("Cannot store a ${value.javaClass.simpleName}")
            }
        }
        use(statement)
    }
}

/** One row of an answer. Columns count from 0. */
class Row internal constructor(private val set: ResultSet) {
    fun text(column: Int): String = set.getString(column + 1)
    fun textOrNull(column: Int): String? = set.getString(column + 1)
    fun int(column: Int): Int = set.getInt(column + 1)
    fun long(column: Int): Long = set.getLong(column + 1)
    fun longOrNull(column: Int): Long? = set.getLong(column + 1).takeIf { !set.wasNull() }
    fun flag(column: Int): Boolean = set.getInt(column + 1) != 0
    fun double(column: Int): Double = set.getDouble(column + 1)
    fun doubleOrNull(column: Int): Double? = set.getDouble(column + 1).takeIf { !set.wasNull() }
}

private fun Connection.simple(sql: String) = createStatement().use { it.execute(sql); Unit }

private inline fun <T> Connection.transaction(begin: String, work: Tx.() -> T): T {
    simple(begin)
    try {
        val result = Tx(this).work()
        simple("COMMIT")
        return result
    } catch (e: Throwable) {
        // SQLite has already undone everything after some errors, and then says so here.
        runCatching { simple("ROLLBACK") }
        throw e
    }
}

/** Moments are milliseconds since 1970, and names of enums are text. Only ever add to the end of this list. */
internal val MIGRATIONS: List<List<String>> = listOf(
    listOf(
        "CREATE TABLE household (id TEXT PRIMARY KEY) STRICT",
        """CREATE TABLE member (
            id TEXT PRIMARY KEY, household TEXT NOT NULL REFERENCES household(id) ON DELETE CASCADE, name TEXT NOT NULL, kind TEXT NOT NULL,
            owner INTEGER NOT NULL DEFAULT 0, start_lat REAL, start_lon REAL, made INTEGER NOT NULL) STRICT""",
        "CREATE INDEX member_household ON member(household)",
        "CREATE UNIQUE INDEX one_owner ON member(owner) WHERE owner = 1",
        """CREATE TRIGGER empty_household AFTER DELETE ON member WHEN NOT EXISTS (SELECT 1 FROM member WHERE household = OLD.household)
            BEGIN DELETE FROM household WHERE id = OLD.household; END""",
        // "seen" is a day, counted from 1970. "token" is the hash, "push" what Apple or Google call this phone.
        // "synced" is the highest number of "kept" that this phone was told.
        """CREATE TABLE device (
            id TEXT PRIMARY KEY, member TEXT NOT NULL REFERENCES member(id) ON DELETE CASCADE, name TEXT NOT NULL, platform TEXT NOT NULL,
            token TEXT NOT NULL UNIQUE, push TEXT UNIQUE, seen INTEGER NOT NULL, made INTEGER NOT NULL, synced INTEGER NOT NULL DEFAULT 0) STRICT""",
        "CREATE INDEX device_member ON device(member)",
        // "existing" is set when the code signs another phone in as that member instead of making a new one.
        """CREATE TABLE invite (
            code TEXT PRIMARY KEY, inviter TEXT NOT NULL REFERENCES member(id) ON DELETE CASCADE,
            existing TEXT REFERENCES member(id) ON DELETE CASCADE, kind TEXT NOT NULL, household INTEGER NOT NULL, expires INTEGER NOT NULL) STRICT""",
        "CREATE INDEX invite_inviter ON invite(inviter)",
        "CREATE INDEX invite_existing ON invite(existing)",
        // Once per pair, the smaller id first.
        """CREATE TABLE connection (
            a TEXT NOT NULL REFERENCES member(id) ON DELETE CASCADE, b TEXT NOT NULL REFERENCES member(id) ON DELETE CASCADE,
            PRIMARY KEY (a, b), CHECK (a < b)) STRICT, WITHOUT ROWID""",
        "CREATE INDEX connection_b ON connection(b)",
        // "changed" is the phone's own time as text, because it has to come back exactly as it was. "stored" is ours.
        """CREATE TABLE kept (
            member TEXT NOT NULL REFERENCES member(id) ON DELETE CASCADE, kind TEXT NOT NULL, id TEXT NOT NULL, value TEXT,
            changed TEXT NOT NULL, stored INTEGER NOT NULL, seq INTEGER NOT NULL, PRIMARY KEY (member, kind, id)) STRICT""",
        "CREATE UNIQUE INDEX kept_seq ON kept(member, seq)",
        // A saved search that has run, with the query and the start it ran with. No row: the next run is only the baseline.
        """CREATE TABLE search_wish (
            member TEXT NOT NULL REFERENCES member(id) ON DELETE CASCADE, wish TEXT NOT NULL, query TEXT NOT NULL, start TEXT NOT NULL,
            PRIMARY KEY (member, wish)) STRICT, WITHOUT ROWID""",
        """CREATE TABLE search_hit (
            member TEXT NOT NULL, wish TEXT NOT NULL, hit TEXT NOT NULL, PRIMARY KEY (member, wish, hit),
            FOREIGN KEY (member, wish) REFERENCES search_wish(member, wish) ON DELETE CASCADE) STRICT, WITHOUT ROWID""",
        """CREATE TABLE feature_request (
            id TEXT PRIMARY KEY, member TEXT NOT NULL REFERENCES member(id) ON DELETE CASCADE, text TEXT NOT NULL, status TEXT NOT NULL,
            made INTEGER NOT NULL, changed INTEGER NOT NULL) STRICT""",
        "CREATE INDEX feature_request_member ON feature_request(member)",
        """CREATE TABLE push_outbox (
            id TEXT PRIMARY KEY, device TEXT NOT NULL REFERENCES device(id) ON DELETE CASCADE, text TEXT NOT NULL, open TEXT NOT NULL,
            made INTEGER NOT NULL, tries INTEGER NOT NULL DEFAULT 0, next INTEGER NOT NULL) STRICT""",
        "CREATE INDEX push_outbox_device ON push_outbox(device)",
        "CREATE INDEX push_outbox_next ON push_outbox(next)",
        // "seq" numbers changes across all of "kept", "searched" is the round of saved searches that was done last.
        "CREATE TABLE state (name TEXT PRIMARY KEY, value INTEGER NOT NULL) STRICT",
        "INSERT INTO state (name, value) VALUES ('seq', 0), ('searched', 0)",
    ),
    listOf(
        // The highest number of "entry" that this phone was told.
        "ALTER TABLE device ADD COLUMN lists_synced INTEGER NOT NULL DEFAULT 0",
        // "showing" is null until they were asked. "device" is the one phone that tells where they are.
        """CREATE TABLE sharing (
            member TEXT PRIMARY KEY REFERENCES member(id) ON DELETE CASCADE, showing TEXT, device TEXT REFERENCES device(id) ON DELETE SET NULL) STRICT""",
        "CREATE INDEX sharing_device ON sharing(device)",
        """CREATE TABLE hidden (
            member TEXT NOT NULL REFERENCES member(id) ON DELETE CASCADE, other TEXT NOT NULL REFERENCES member(id) ON DELETE CASCADE,
            PRIMARY KEY (member, other)) STRICT, WITHOUT ROWID""",
        "CREATE INDEX hidden_other ON hidden(other)",
        // The latest only. "showing" says what this point is, which a moment after a change can differ from "sharing".
        """CREATE TABLE position (
            member TEXT PRIMARY KEY REFERENCES member(id) ON DELETE CASCADE, lat REAL NOT NULL, lon REAL NOT NULL, showing TEXT NOT NULL, at INTEGER NOT NULL) STRICT""",
        // "outside" is since when an alien is known to be outside Metro Vancouver, null when inside or unknown. "told" is
        // when the others last heard of a landing. It outlives switching off, or that would be a way to ring everyone's phone.
        "CREATE TABLE landing (member TEXT PRIMARY KEY REFERENCES member(id) ON DELETE CASCADE, outside INTEGER, told INTEGER) STRICT",
        // Without the phone that told, a place would only get older and nobody could correct it.
        """CREATE TRIGGER teller_gone BEFORE DELETE ON device WHEN EXISTS (SELECT 1 FROM sharing WHERE device = OLD.id)
            BEGIN
                DELETE FROM position WHERE member = OLD.member;
                UPDATE landing SET outside = NULL WHERE member = OLD.member;
                UPDATE sharing SET showing = 'Off', device = NULL WHERE device = OLD.id;
            END""",
        // The lists of a household and their lines. The three times are the phones' own as text, "stored" is ours, "ticker" is [Entry.by].
        """CREATE TABLE entry (
            household TEXT NOT NULL REFERENCES household(id) ON DELETE CASCADE, id TEXT NOT NULL, list TEXT, kind TEXT, text TEXT NOT NULL, made TEXT NOT NULL,
            written TEXT NOT NULL, gone INTEGER NOT NULL, done INTEGER NOT NULL, ticked TEXT NOT NULL, ticker TEXT REFERENCES member(id) ON DELETE SET NULL,
            stored INTEGER NOT NULL, seq INTEGER NOT NULL, PRIMARY KEY (household, id)) STRICT""",
        "CREATE UNIQUE INDEX entry_seq ON entry(household, seq)",
        "CREATE INDEX entry_list ON entry(household, list)",
        "CREATE INDEX entry_ticker ON entry(ticker)",
    ),
    listOf(
        // Made on the laptop for someone who has not come yet. "home" is gone as soon as they have.
        // [name] is the one in the owner's file, whatever they call themselves later. [device] and [attempt] are there from the
        // moment someone takes the account until their phone first uses its token. Then the home goes too.
        """CREATE TABLE prepared (
            member TEXT PRIMARY KEY REFERENCES member(id) ON DELETE CASCADE, name TEXT NOT NULL, came INTEGER NOT NULL DEFAULT 0,
            home TEXT, device TEXT, attempt TEXT) STRICT""",
        // One code for all of them, as a hash.
        "CREATE TABLE family (code TEXT PRIMARY KEY, expires INTEGER NOT NULL) STRICT, WITHOUT ROWID",
    ),
    listOf(
        // What only that person was told, see [Secrets.hashPin]. "wrong" counts the wrong ones, and before "again" no other is looked at.
        "ALTER TABLE prepared ADD COLUMN pin TEXT",
        "ALTER TABLE prepared ADD COLUMN wrong INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE prepared ADD COLUMN again INTEGER NOT NULL DEFAULT 0",
    ),
    listOf(
        // What the others see on this member's page, see [PageChoice].
        "ALTER TABLE member ADD COLUMN page_figures INTEGER NOT NULL DEFAULT 1",
        "ALTER TABLE member ADD COLUMN page_saved INTEGER NOT NULL DEFAULT 0",
    ),
)
