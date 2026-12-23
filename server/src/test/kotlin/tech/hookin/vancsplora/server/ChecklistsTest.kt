package tech.hookin.vancsplora.server

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.testing.ApplicationTestBuilder
import java.net.Socket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import tech.hookin.vancsplora.model.*

class ChecklistsTest : MemberApiTest() {
    private fun list(id: String = "l", text: String = "Groceries", made: Instant = clock.now) = Entry(id, kind = ChecklistKind.Shopping, text = text, made = made)
    private fun line(id: String, text: String = id, list: String = "l", made: Instant = clock.now) = Entry(id, list, text = text, made = made)

    private suspend fun ApplicationTestBuilder.sync(who: Session, after: Long, vararg entries: Entry): ChecklistAnswer =
        ask("POST", MemberApi.LISTS, who.token, json(ChecklistRequest(after, entries.toList()))).read()

    private suspend fun ApplicationTestBuilder.all(who: Session): Map<String, Entry> {
        val found = mutableMapOf<String, Entry>()
        var at = 0L
        do { val page = sync(who, at); page.entries.forEach { found[it.id] = it }; at = page.at } while (page.more)
        return found
    }

    @Test
    fun aHouseholdSharesItsListsAndNobodyElseSeesThem() = api {
        val ada = owner()
        val ben = ada.invites("Ben", household = true)
        val cleo = ada.invites("Cleo")
        // Lines may come before their list.
        val first = sync(ada, 0, line("milk", " Milk "))
        assertEquals(listOf(line("milk", "Milk")), first.entries)
        assertEquals(listOf("milk", "l"), sync(ada, 0, list()).entries.map { it.id })
        val there = sync(ben, 0)
        assertEquals(listOf(line("milk", "Milk"), list()), there.entries)
        assertEquals(ChecklistAnswer(there.at, emptyList()), sync(ben, there.at))

        // The same ids in another household are something else.
        assertEquals(ChecklistAnswer(0, emptyList()), sync(cleo, 0))
        val own = sync(cleo, 0, line("milk", "Oat milk").copy(written = clock.now + 1.hours, gone = true), list("l", "Mine"))
        assertEquals(2, own.entries.size)
        assertEquals("Milk", all(ben).getValue("milk").text)
        assertEquals(listOf("Mine"), ask("GET", MemberApi.EXPORT, cleo.token).read<Export>().lists.filter { !it.gone }.map { it.text })
        assertEquals(setOf("milk", "l"), ask("GET", MemberApi.EXPORT, ben.token).read<Export>().lists.map { it.id }.toSet())
    }

    @Test
    fun tickingAndRenamingAtOnceBothStay() = api {
        val ada = owner()
        val ben = ada.invites("Ben", household = true)
        val milk = line("milk")
        val a = sync(ada, 0, list(), milk).at
        val b = sync(ben, 0).at
        clock.now += 5.minutes
        val ticked = milk.copy(done = true, ticked = clock.now - 2.minutes)
        val renamed = milk.copy(text = "Oat milk", written = clock.now - 1.minutes)
        assertEquals(listOf(renamed), sync(ben, b, renamed).entries)
        val both = renamed.copy(done = true, ticked = ticked.ticked, by = ada.id)
        assertEquals(listOf(both), sync(ada, a, ticked).entries)
        assertEquals(both, all(ben).getValue("milk"))
        // An older tick and an older text change nothing, and the phone hears what holds, also when it had seen it.
        val at = sync(ben, 0).at
        val again = sync(ben, at, milk.copy(text = "Soy milk", written = clock.now - 3.minutes))
        assertEquals(listOf(both), again.entries)
        // The very same again is nothing.
        assertEquals(ChecklistAnswer(again.at, emptyList()), sync(ben, again.at, both))
        // Two from the same moment end the same, whichever comes first.
        val x = milk.copy(id = "x", text = "A")
        val y = x.copy(text = "B")
        sync(ada, 0, x, y)
        sync(ada, 0, y.copy(id = "y"), x.copy(id = "y"))
        assertEquals("B" to "B", all(ben).let { it.getValue("x").text to it.getValue("y").text })
    }

    @Test
    fun whoTickedItIsForTheServerToSay() = api {
        val ada = owner()
        val ben = ada.invites("Ben", household = true)
        val milk = line("milk")
        // Not even for something new.
        val first = sync(ada, 0, list().copy(by = ben.id), milk.copy(by = ben.id), line("eggs").copy(done = true, by = ben.id))
        assertEquals(listOf(null, null, ada.id), first.entries.map { it.by })
        clock.now += 1.minutes
        val ticked = milk.copy(done = true, ticked = clock.now, by = ada.id)
        assertEquals(ben.id, sync(ben, 0, ticked).entries.last().by)
        // The same tick from someone else does not become theirs, nor does it with a new text.
        assertEquals(ben.id, sync(ada, 0, ticked.copy(by = ada.id)).entries.last().by)
        assertEquals(ben.id, sync(ada, 0, ticked.copy(text = "Milk", written = clock.now, by = ada.id)).entries.last().by)
        clock.now += 1.minutes
        assertEquals(ada.id, sync(ada, 0, ticked.copy(done = false, ticked = clock.now, by = ben.id)).entries.first { it.id == "milk" }.by)
        // Whoever has left is not named any more.
        assertEquals(HttpStatusCode.NoContent, ask("DELETE", MemberApi.ME, ada.token).status)
        assertEquals(setOf(null), all(ben).values.map { it.by }.toSet())
        assertEquals(3, all(ben).size)
    }

    @Test
    fun aClockThatIsAheadDoesNotWinForever() = api {
        val ada = owner()
        val ahead = clock.now + 900.days
        val wild = Entry("milk", "l", text = "Ahead", made = ahead, written = ahead, done = true, ticked = ahead)
        val first = sync(ada, 0, wild)
        assertEquals(Entry("milk", "l", text = "Ahead", made = clock.now, done = true, by = ada.id), first.entries.single())
        clock.now += 1.minutes
        // Sending it once more changes nothing.
        assertEquals(first.at, sync(ada, first.at, wild).at)
        val now = sync(ada, first.at, line("milk", "Now").copy(ticked = clock.now)).entries.single()
        assertEquals(Triple("Now", false, clock.now), Triple(now.text, now.done, now.written))
        // To the last digit, or the phones would see another change.
        val exact = list("x", made = Instant.parse("2026-12-19T01:02:03.123456789Z"))
        assertEquals(exact, sync(ada, 0, exact).entries.last())
    }

    @Test
    fun whatIsNoListAndNoLineIsRefused() = api {
        val ada = owner()
        val bad = listOf(
            list(""), list(" "), list("x".repeat(101)), list("a\u0007"), line("a", list = ""), line("b", list = "x".repeat(101)), line("c", list = "c"), line("d", list = "a\u202Eb"),
            Entry("e", text = "neither", made = clock.now), Entry("f", "l", ChecklistKind.ToDo, "both", clock.now), line("g", " "), line("h", "x".repeat(MemberApi.MAX_ENTRY + 1)),
            line("i", "two\nlines"), line("j", "a\u001B[2Jb"),
        )
        val good = line("milk", "  " + "é".repeat(MemberApi.MAX_ENTRY) + "  ")
        val answer = sync(ada, 0, *(bad + good + list()).toTypedArray())
        assertEquals(bad.map { it.id }, answer.refused)
        assertEquals(listOf("milk", "l"), answer.entries.map { it.id })
        assertEquals(MemberApi.MAX_ENTRY, answer.entries.first().text.length)
        // A list stays a list.
        clock.now += 1.minutes
        assertEquals(listOf("l"), sync(ada, 0, line("l", list = "other")).refused)
        // What nobody can read, and what is too much.
        val mixed = """{"entries":[{"id":"x","kind":"Wishes","text":"a","made":"2026-12-20T10:00:00Z"},5,null,{"id":"y","text":"soon"},{"id":"eggs","list":"l","text":"Eggs","made":"2026-12-20T10:00:00Z"}]}"""
        assertEquals(listOf("milk", "l", "eggs"), ask("POST", MemberApi.LISTS, ada.token, mixed).read<ChecklistAnswer>().entries.map { it.id })
        for (body in listOf("""{"after":-1}""", """{"after":"x"}""", """{"entries":{}}""", "[]", json(ChecklistRequest(entries = (0..200).map { line("$it") })))) {
            assertEquals(HttpStatusCode.BadRequest, ask("POST", MemberApi.LISTS, ada.token, body).status, body.take(40))
        }
    }

    @Test
    fun aFullHouseholdHasToMakeRoom() = api {
        val ada = owner()
        val ben = ada.invites("Ben", household = true)
        val caller = ada.caller()
        val lines = (2..MemberApi.MAX_ENTRIES).map { line("$it") }
        (listOf(list()) + lines).chunked(MemberApi.SYNC_ITEMS).forEach { assertEquals(emptyList(), members.lists.sync(caller, 0, it).refused) }
        assertEquals(listOf("more"), sync(ben, 0, line("more")).refused)
        assertEquals(MemberApi.MAX_ENTRIES, all(ben).size)
        // What is there can still change.
        clock.now += 1.minutes
        assertEquals(emptyList(), sync(ben, 0, line("5").copy(done = true, ticked = clock.now)).refused)
        // Room for one, not for two. Whoever comes from another household has their own.
        assertEquals(listOf("two"), sync(ben, 0, line("7").copy(gone = true, written = clock.now), line("one"), line("two")).refused)
        assertEquals(emptyList(), sync(ada.invites("Cleo"), 0, line("two")).refused)
        // Without the list there is room for everything.
        sync(ada, 0, list().copy(gone = true, written = clock.now))
        assertTrue(all(ben).values.all { it.gone && it.text == "" })
        val next = (1 until MemberApi.MAX_ENTRIES).map { line("new $it", list = "m") }
        (next + list("m")).chunked(MemberApi.SYNC_ITEMS).forEach { assertEquals(emptyList(), members.lists.sync(caller, 0, it).refused) }
    }

    @Test
    fun theLinesOfARemovedListAreGone() = api {
        val ada = owner()
        val ben = ada.invites("Ben", household = true)
        sync(ada, 0, list(), line("milk", "Mystery milk"), line("other", list = "elsewhere"))
        val b = sync(ben, 0).at
        clock.now += 5.minutes
        val gone = list().copy(gone = true, written = clock.now - 2.minutes)
        sync(ada, 0, gone)
        val heard = sync(ben, b)
        assertEquals(setOf("l", "milk"), heard.entries.filter { it.gone }.map { it.id }.toSet())
        // Nobody's phone brings it back: the line is as old as the removal, and that wins.
        val milk = heard.entries.single { it.id == "milk" }
        assertEquals(milk, Checklists.merged(line("milk", "Mystery milk", made = milk.made), milk))
        // Written on the way, before that phone had heard.
        val late = line("eggs", made = clock.now)
        assertEquals(true, sync(ben, heard.at, late).entries.single().gone)
        assertFalse(all(ada).getValue("other").gone)
        database.forget()
        assertTrue(files().none { "Mystery" in it })
        // After half a year nobody needs to hear of it. Counted from when we heard.
        clock.now += 179.days
        Backups(database, folder, clock).makeOne()
        assertEquals(4, database.count("entry"))
        clock.now += 2.days
        Backups(database, folder, clock).makeOne()
        assertEquals(listOf("other"), all(ada).keys.toList())
    }

    @Test
    fun whatIsRemovedDoesNotComeBackFromAPhoneThatSleptForLong() = api {
        val ada = owner()
        val tablet = ada.anotherPhone()
        val list = list()
        sync(ada, 0, list, line("milk", "Mystery milk"))
        val there = sync(tablet, 0).at
        clock.now += 1.days
        // The words are gone from the disk with the same step.
        sync(ada, there, line("milk", made = list.made).copy(text = "", gone = true, written = clock.now))
        assertTrue(files().none { "Mystery" in it })
        clock.now += 300.days
        Backups(database, folder, clock).makeOne()
        // The tablet has not heard of it, so it is still told, and what it believes does not count.
        assertEquals(listOf("milk" to true), sync(tablet, there, line("milk", "Mystery milk", made = list.made).copy(done = true, ticked = clock.now)).entries.map { it.id to it.gone })
        sync(ada, all(ada).values.let { database.read { one("SELECT MAX(seq) FROM entry") { it.long(0) }!! } })
        clock.now += 181.days
        Backups(database, folder, clock).makeOne()
        assertEquals(setOf("l"), all(ada).keys)
    }

    @Test
    fun longListsComeInPages() = api {
        val ada = owner()
        val entries = (1..450).map { line("line $it") }
        val answers = entries.chunked(MemberApi.SYNC_ITEMS).map { sync(ada, 0, *it.toTypedArray()) }
        assertEquals(listOf(false, true, true), answers.map { it.more })
        assertEquals(entries.map { it.id }, all(ada).keys.toList())
        assertEquals(450, ask("GET", MemberApi.EXPORT, ada.token).read<Export>().lists.size)
        // The numbers stand above the clock's, or phones would miss something after a copy was put back.
        assertTrue(answers.first().at >= clock.now.toEpochMilliseconds())
    }

    @Test
    fun afterAnOlderCopyWasPutBackPhonesStartOver() = api {
        val ada = owner()
        val ben = ada.invites("Ben", household = true)
        val before = sync(ada, 0, list(), line("milk")).at
        val there = sync(ben, 0).at
        val copy = database.read { all("SELECT id, lists_synced FROM device") { it.text(0) to it.long(1) } }
        clock.now += 1.hours
        val lost = sync(ada, before, line("eggs")).at
        database.write {
            run("DELETE FROM entry WHERE id = 'eggs'")
            copy.forEach { (id, synced) -> run("UPDATE device SET lists_synced = ? WHERE id = ?", synced, id) }
        }
        clock.now += 1.hours
        assertEquals(listOf("bread"), sync(ben, there, line("bread")).entries.map { it.id })
        repeat(2) { assertEquals(ChecklistAnswer(0, emptyList()), sync(ada, lost, line("tea"))) }
        val all = sync(ada, 0)
        assertEquals(listOf("l", "milk", "bread"), all.entries.map { it.id })
        assertEquals(listOf("eggs"), sync(ada, all.at, line("eggs")).entries.map { it.id })
    }

    // ---- Listening ----

    @Test
    fun theOtherPhonesOfTheHouseholdHearIt() = api {
        val ada = owner()
        val tablet = ada.anotherPhone()
        val ben = ada.invites("Ben", household = true)
        val cleo = ada.invites("Cleo")
        coroutineScope {
            val own = listen(this, ada)
            val others = listOf(tablet, ben).map { listen(this, it) }
            val friend = listen(this, cleo)
            val answer = own.status.await()
            assertEquals("text/event-stream", answer.headers[HttpHeaders.ContentType])
            assertEquals("no-store", answer.headers[HttpHeaders.CacheControl])
            assertNull(answer.headers[HttpHeaders.ContentEncoding])
            sync(ada, 0, list(), line("milk"))
            others.forEach { assertEquals(LiveEvent.LISTS, it.next()) }
            // Asking, and what changes nothing, is no news.
            sync(ada, 0, list(), line("milk"))
            sync(ada, 0)
            (others + own + friend).forEach { it.quiet() }

            // Signing out ends the line at once, and only that one.
            assertEquals(HttpStatusCode.NoContent, ask("DELETE", "${MemberApi.DEVICES}/${tablet.phone}", ada.token).status)
            others[0].ends()
            sync(ada, 0, line("eggs"))
            assertEquals(LiveEvent.LISTS, others[1].next())
            assertEquals(3, live.open)
            live.stop()
            (others[1]).ends()
            assertEquals(HttpStatusCode.ServiceUnavailable, ask("GET", MemberApi.LIVE, ada.token).status)
        }
        assertEquals(0, live.open)
    }

    @Test
    fun onePhoneHasTwoLinesAtMost() = api {
        val ada = owner()
        val ben = ada.invites("Ben")
        coroutineScope {
            val other = listen(this, ben)
            val first = listen(this, ada)
            val second = listen(this, ada)
            val third = listen(this, ada)
            first.ends()
            assertEquals(3, live.open)
            live.tell(LiveEvent.LISTS, listOf(ada.id, ben.id))
            listOf(other, second, third).forEach { assertEquals(LiveEvent.LISTS, it.next()) }
            live.stop()
        }
    }

    @Test
    fun linesAreLimitedInNumberAndTime() = runBlocking {
        val live = Live(pulse = 50.milliseconds, longest = 300.milliseconds, most = 3)
        assertNotNull(live.open("a", "1"))
        assertNotNull(live.open("a", "1"))
        val line = assertNotNull(live.open("b", "2"))
        assertNull(live.open("c", "3"))
        // Even then a phone that comes back takes the place of its own line.
        assertNotNull(live.open("a", "1"))
        val written = mutableListOf<String>()
        withTimeout(5.seconds) { live.talk(line) { written += it } }
        assertTrue(written.size in 3..8, "$written")
        assertEquals(setOf(":\n\n"), written.toSet())
    }

    @Test
    fun aPhoneThatDoesNotReadHoldsNobodyUp() = runBlocking {
        val live = Live()
        val line = live.open("a", "1")!!
        val talking = launch { live.talk(line) { awaitCancellation() } }
        delay(50.milliseconds)
        val start = TimeSource.Monotonic.markNow()
        repeat(100_000) { live.tell(LiveEvent.LISTS, listOf("a")) }
        assertTrue(start.elapsedNow() < 2.seconds)
        live.end(listOf("1"))
        withTimeout(1.seconds) { talking.join() }
        assertEquals(0, live.open)
    }

    /** With the real thing, because it has time limits that the test server does not know. */
    @Test
    fun aQuietLineOutlivesTheTimeLimitsOfNetty() = runBlocking {
        val ada = owner()
        val server = embeddedServer(Netty, configure = { small("127.0.0.1", 0); requestReadTimeoutSeconds = 1 }) { api(Config(), SomeEvents(), clock = clock, members = members) }
        server.start(wait = false)
        try {
            val port = server.engine.resolvedConnectors().single().port
            fun connect() = Socket("127.0.0.1", port).apply {
                soTimeout = 5_000
                getOutputStream().write("GET ${MemberApi.LIVE} HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer ${ada.token}\r\nAccept-Encoding: gzip\r\n\r\n".encodeToByteArray())
            }
            connect().use { socket ->
                val lines = socket.getInputStream().bufferedReader()
                assertEquals("HTTP/1.1 200 OK", lines.readLine())
                val start = TimeSource.Monotonic.markNow()
                val seen = mutableListOf<String>()
                while (start.elapsedNow() < 2500.milliseconds) seen += assertNotNull(lines.readLine(), "$seen")
                live.tell(LiveEvent.LISTS, listOf(ada.id))
                do { seen += assertNotNull(lines.readLine()) } while (seen.last() != "event: lists")
                assertTrue(seen.none { "HTTP/1.1" in it || it.startsWith("Content-Encoding", ignoreCase = true) }, "$seen")
                assertEquals("data: {}", lines.readLine())
            }
            // It hung up, which shows at the next signs of life.
            withTimeout(5.seconds) { while (live.open > 0) delay(20.milliseconds) }

            connect().use { socket ->
                val lines = socket.getInputStream().bufferedReader()
                while (assertNotNull(lines.readLine()) != ":") { /* the headers */ }
                val start = TimeSource.Monotonic.markNow()
                server.stop(gracePeriodMillis = 500, timeoutMillis = 3_000)
                assertTrue(start.elapsedNow() < 2_900.milliseconds, "${start.elapsedNow()}")
                while (lines.readLine() != null) { /* until the end, which has to come */ }
            }
            assertEquals(0, live.open)
        } finally {
            server.stop(0, 100)
        }
    }
}
