package tech.hookin.vancsplora.server

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import org.slf4j.LoggerFactory

/** One copy of the database per night, the last [KEEP] of them, and what has to be cleared away regularly. */
class Backups(private val database: Database, dataDir: Path, private val clock: Clock = Clock.System) {
    private val log = LoggerFactory.getLogger("vancsplora.backup")
    private val folder = dataDir.resolve("backups")

    /** Runs until cancelled. A night that was missed, because the laptop was off, is made up for soon after the start. */
    suspend fun run() {
        while (true) {
            delay(CHECK)
            if (!file(night()).exists()) makeOne()
        }
    }

    /** False when it failed. That is logged and never stops the server. */
    suspend fun makeOne(): Boolean = try {
        tidy()
        folder.createDirectories()
        val next = folder.resolve("next.db").also { it.deleteIfExists() }
        try {
            database.copyTo(next, without = Crew.NOT_IN_COPIES)
            Files.move(next, file(night()), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            next.deleteIfExists()
            // A change could not empty the log file while it was being copied.
            database.forget()
        }
        folder.listDirectoryEntries("vancsplora-*.db").sortedByDescending { it.name }.drop(KEEP).forEach { it.deleteIfExists() }
        log.info("Backup made")
        true
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        log.error("The backup failed ({})", e.javaClass.simpleName)
        false
    }

    /** Removals nobody needs to hear about any more, old places, and invitations that ran out. */
    private suspend fun tidy() = database.write {
        // Not before every phone that has something has heard of it, or that phone would bring back what was removed.
        run(
            """DELETE FROM kept WHERE value IS NULL AND stored < ? AND NOT EXISTS
                (SELECT 1 FROM device d WHERE d.member = kept.member AND d.synced > 0 AND d.synced < kept.seq)""",
            (clock.now() - REMEMBER).toEpochMilliseconds(),
        )
        run(
            """DELETE FROM entry WHERE gone = 1 AND stored < ? AND NOT EXISTS
                (SELECT 1 FROM device d JOIN member m ON m.id = d.member WHERE m.household = entry.household AND d.lists_synced > 0 AND d.lists_synced < entry.seq)""",
            (clock.now() - REMEMBER).toEpochMilliseconds(),
        )
        run("DELETE FROM position WHERE at <= ?", (clock.now() - Crew.KEEP).toEpochMilliseconds())
        run("DELETE FROM landing WHERE outside IS NULL AND (told IS NULL OR told <= ?)", (clock.now() - Crew.QUIET).toEpochMilliseconds())
        run("DELETE FROM invite WHERE expires <= ?", clock.now().toEpochMilliseconds())
        // Without a code nobody can come and fetch their home any more.
        run("DELETE FROM family WHERE expires <= ?", clock.now().toEpochMilliseconds())
        run("UPDATE prepared SET home = NULL, device = NULL, attempt = NULL WHERE NOT EXISTS (SELECT 1 FROM family)")
    }

    /** The day of the last quiet hour that has begun. */
    private fun night(): LocalDate = clock.now().toLocalDateTime(VANCOUVER).let { if (it.time >= QUIET) it.date else it.date.minus(1, DateTimeUnit.DAY) }
    private fun file(night: LocalDate) = folder.resolve("vancsplora-$night.db")

    companion object {
        const val KEEP = 7
        private val QUIET = LocalTime(3, 30)
        private val CHECK = 10.minutes
        /** How long a removal is kept at least. */
        private val REMEMBER = 180.days
    }
}
