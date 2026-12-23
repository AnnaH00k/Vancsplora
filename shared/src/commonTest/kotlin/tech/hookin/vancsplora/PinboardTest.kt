package tech.hookin.vancsplora

import io.ktor.http.HttpStatusCode
import kotlin.test.*
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import tech.hookin.vancsplora.data.Reply
import tech.hookin.vancsplora.model.*

class PinboardTest {
    private val server = FakeServer()
    private val clock = TestClock()
    private suspend fun phone(at: () -> Instant = clock::now) = TestPhone(server, at).also { it.join(); it.board.open() }
    private fun TestPhone.lines(list: String) = Checklists.lines(board.entries.values, list)
    private fun TestPhone.words(list: String) = lines(list).map { it.text }
    private val syncs get() = server.asked.count { it.url.endsWith(MemberApi.LISTS) }

    @Test
    fun aListReachesEveryoneAndComesBackTicked() = runTest {
        val (a, b) = phone() to phone()
        val list = a.board.addList("  Groceries\n", ChecklistKind.Shopping)!!.id
        listOf("Milk", "Bread", "  ", "Maple syrup").forEach { a.board.add(list, it) }
        assertEquals(listOf("Milk", "Bread", "Maple syrup"), a.words(list))
        a.board.sync(); b.board.sync()
        assertEquals(listOf("Groceries"), Checklists.lists(b.board.entries.values).map { it.text })
        assertEquals(a.words(list), b.words(list))
        b.board.tick(b.lines(list)[0].id, true)
        assertEquals("m1", b.lines(list).last().by)
        b.board.sync(); a.board.sync()
        assertEquals("Milk" to true, a.lines(list).last().let { it.text to it.done })
        a.board.clearDone(list)
        a.board.sync(); b.board.sync()
        assertEquals(listOf("Bread", "Maple syrup"), b.words(list))
        // What is gone keeps no words.
        assertTrue(server.entries.values.none { it.first.gone && it.first.text.isNotEmpty() })
        a.board.remove(list)
        a.board.sync(); b.board.sync()
        assertEquals(emptyList(), Checklists.lists(b.board.entries.values))
        assertFalse(a.board.due)
    }

    @Test
    fun ticksMadeOfflineAreJoinedWithWhatTheOthersDid() = runTest {
        val (a, b) = phone() to phone()
        val list = a.board.addList("Groceries", ChecklistKind.Shopping)!!.id
        val milk = a.board.add(list, "Milk")!!.id
        val bread = a.board.add(list, "Bread")!!.id
        a.board.sync(); b.board.sync()
        server.up = false
        a.board.tick(milk, true)
        assertEquals(Reply.Offline, a.board.sync())
        assertTrue(a.board.due)
        assertEquals(Reply.Offline, a.board.trouble)
        // It survives closing the app.
        a.restart()
        assertTrue(a.board.entries.getValue(milk).done)
        assertTrue(a.board.due)
        server.up = true
        b.board.rename(milk, "Oat milk"); b.board.tick(bread, true); b.board.sync()
        assertEquals(Reply.Yes(Unit)::class, a.board.sync()::class)
        b.board.sync()
        for (phone in listOf(a, b)) {
            assertEquals("Oat milk" to true, phone.board.entries.getValue(milk).let { it.text to it.done })
            assertTrue(phone.board.entries.getValue(bread).done)
        }
        assertEquals(a.board.entries, b.board.entries)
        assertNull(a.board.trouble)
    }

    @Test
    fun aChangeDuringARequestIsNotLost() = runTest {
        val a = phone()
        val list = a.board.addList("To do", ChecklistKind.ToDo)!!.id
        val fern = a.board.add(list, "Water the fern")!!.id
        server.meanwhile = { a.board.tick(fern, true); a.board.add(list, "Call Mum") }
        a.board.sync()
        assertFalse(a.board.due)
        assertTrue(server.entries.getValue(fern).first.done)
        assertEquals(3, server.entries.size)
        assertEquals(listOf("Call Mum", "Water the fern"), a.words(list))
    }

    @Test
    fun anOlderCopyOnTheServerIsFilledUpAgain() = runTest {
        val (a, b) = phone() to phone()
        val list = a.board.addList("Groceries", ChecklistKind.Shopping)!!.id
        val milk = a.board.add(list, "Milk")!!.id
        val eggs = a.board.add(list, "Eggs")!!.id
        a.board.sync(); b.board.sync()
        val restore = server.copy()
        a.board.tick(milk, true); a.board.remove(eggs)
        val bread = a.board.add(list, "Bread")!!.id
        a.board.sync()
        restore()
        assertFalse(bread in server.entries)
        // Changed since, and not sent yet.
        val jam = a.board.add(list, "Jam")!!.id
        b.board.add(list, "Tea"); b.board.sync()
        a.board.sync(); b.board.sync()
        assertEquals(setOf(list, milk, eggs, bread, jam), server.entries.keys.filter { server.entries.getValue(it).first.text != "Tea" }.toSet())
        assertEquals(listOf("Bread", "Jam", "Tea", "Milk"), b.words(list))
        assertEquals(b.words(list), a.words(list).also { a.board.sync() })
        assertFalse(a.board.due)
    }

    @Test
    fun aServerThatGoesBackAgainAndAgainDoesNotKeepUsBusy() = runTest {
        val a = phone()
        a.board.addList("Groceries", ChecklistKind.Shopping)
        a.board.sync()
        server.instead = HttpStatusCode.OK to """{"at":-1,"entries":[]}"""
        val before = syncs
        assertEquals(Reply.Offline, a.board.sync())
        assertTrue(syncs - before < 6)
    }

    @Test
    fun whatTheServerRefusesStaysHereAndIsTriedAgainWhenThereIsRoom() = runTest {
        val a = phone()
        val list = a.board.addList("Groceries", ChecklistKind.Shopping)!!.id
        val milk = a.board.add(list, "Milk")!!.id
        a.board.sync()
        server.entryRoom = 2
        a.board.add(list, "Bread")
        assertIs<Reply.Yes<Unit>>(a.board.sync())
        assertEquals(1, a.board.onlyHere)
        assertEquals(listOf("Milk", "Bread"), a.words(list))
        assertFalse(a.board.due)
        val before = syncs
        a.board.sync()
        assertEquals(before + 1, syncs)
        // What makes room goes first.
        a.board.remove(milk); a.board.sync()
        assertEquals(0, a.board.onlyHere)
        assertEquals(2, server.entries.values.count { !it.first.gone })
    }

    @Test
    fun signingOutTakesTheListsAlong() = runTest {
        for (leave in listOf<suspend TestPhone.() -> Unit>({ crew.signOut() }, { server.signOutAll(); crew.refresh() })) {
            val a = phone()
            a.saved.toggleTrip("tofino")
            val list = a.board.addList("Groceries", ChecklistKind.Shopping)!!.id
            a.board.add(list, "Secret present")
            a.board.sync()
            a.leave()
            a.board.open()
            assertEquals(emptyMap(), a.board.entries)
            assertTrue(a.settings.keys.none { "Secret present" in a.settings.getStringOrNull(it).orEmpty() })
            // Also when the app closed before it could tidy up.
            assertEquals(setOf("tofino"), a.saved.trips)
            assertNull(a.board.add(list, "Later").let { a.board.entries[it?.id] })
            assertEquals(Reply.SignedOut, a.board.sync())
        }
    }

    @Test
    fun aSlowOrFastClockDoesNoHarm() = runTest {
        val a = phone()
        val slow = phone { clock.now() - 5.hours }
        val list = a.board.addList("Groceries", ChecklistKind.Shopping)!!.id
        val milk = a.board.add(list, "Milk")!!.id
        a.board.sync(); slow.board.sync()
        slow.board.rename(milk, "Oat milk"); slow.board.tick(milk, true)
        slow.board.sync(); a.board.sync()
        assertEquals("Oat milk" to true, a.board.entries.getValue(milk).let { it.text to it.done })
        // The server sets right what a phone from the future says, and the phone believes it.
        val fast = phone { clock.now() + 24.hours }
        fast.board.sync(); fast.board.rename(milk, "Soy milk")
        fast.board.sync()
        val right = server.entries.getValue(milk).first.copy(written = clock.now())
        server.entries[milk] = right to 1_000_000
        fast.board.sync()
        assertEquals(right, fast.board.entries[milk])
        assertFalse(fast.board.due)
    }

    @Test
    fun whatIsGoneStaysGone() = runTest {
        val (a, b) = phone() to phone()
        val list = a.board.addList("Groceries", ChecklistKind.Shopping)!!.id
        val milk = a.board.add(list, "Milk")!!.id
        a.board.sync(); b.board.sync()
        a.board.remove(milk); a.board.sync()
        // Later, by someone who has not heard of it yet.
        b.board.rename(milk, "Oat milk"); b.board.tick(milk, true); b.board.sync(); a.board.sync()
        a.board.rename(milk, "Milk again"); b.board.tick(milk, false)
        assertFalse(a.board.due || b.board.due)
        assertEquals(listOf(emptyList(), emptyList()), listOf(a.words(list), b.words(list)))
        val again = b.board.add(list, "Milk")!!.id
        assertNotEquals(milk, again)
        b.board.sync(); a.board.sync()
        assertEquals(listOf("Milk"), a.words(list))
    }

    @Test
    fun longListsComeInPieces() = runTest {
        val a = phone()
        val list = a.board.addList("Everything", ChecklistKind.ToDo)!!.id
        repeat(450) { a.board.add(list, "Thing $it") }
        a.board.sync()
        assertEquals(451, server.entries.size)
        server.page = 40
        val b = phone()
        b.board.sync()
        assertEquals(a.words(list), b.words(list))
        assertEquals((0 until 450).map { "Thing $it" }, b.words(list))
    }

    @Test
    fun whatIsPastedIsMadeFit() = runTest {
        val a = phone()
        val list = a.board.addList("L", ChecklistKind.ToDo)!!.id
        val long = a.board.add(list, "x".repeat(199) + "\uD83E\uDD9D")!!
        assertEquals("x".repeat(199), long.text)
        assertEquals("a b", a.board.add(list, "a\tb\u202E")!!.text)
        assertNull(a.board.addList(" \n ", ChecklistKind.ToDo))
    }

    @Test
    fun aKindOfListFromTheFutureIsStillAList() = runTest {
        val a = phone()
        server.instead = HttpStatusCode.OK to """{"at":7,"entries":[{"id":"l","kind":"Packing","text":"Suitcase","made":"2027-01-13T20:00:00Z"}]}"""
        a.board.sync()
        assertEquals(listOf("Suitcase"), Checklists.lists(a.board.entries.values).map { it.text })
    }

    @Test
    fun oldRemovalsAreForgotten() = runTest {
        var now = Instant.parse("2027-01-13T20:00:00Z")
        val a = phone { now }
        val list = a.board.addList("Groceries", ChecklistKind.Shopping)!!.id
        val milk = a.board.add(list, "Milk")!!.id
        a.board.remove(milk); a.board.sync()
        now += 1.minutes
        a.restart()
        assertTrue(milk in a.board.entries)
        now += 24.hours * 200
        a.restart()
        assertEquals(setOf(list), a.board.entries.keys)
    }
}
