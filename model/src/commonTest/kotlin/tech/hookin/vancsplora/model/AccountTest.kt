package tech.hookin.vancsplora.model

import kotlin.test.*
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

class AccountTest {
    private val noon = Instant.parse("2027-01-13T20:00:00Z")
    private val yes: JsonElement = JsonPrimitive(true)
    private fun key(id: String) = KeptKey(KeptKind.Trip, id)

    @Test
    fun codesAreReadTheWayPeopleTypeThem() {
        val code = "ABCDEFGHJKLMNPQRSTUV"
        assertEquals("ABCD-EFGH-JKLM-NPQR-STUV", InviteCode.show(code))
        listOf(code, " abcd-efgh-jklm-npqr-stuv ", "ABCD EFGH JKLM NPQR STUV", "https://example.com/join.html#$code", "vancsplora://join/$code").forEach {
            assertEquals(code, InviteCode.read(it), it)
        }
        listOf("", "ABCD", code + "A", code.replace('A', '0'), "https://example.com/").forEach { assertNull(InviteCode.read(it), it) }
        assertEquals(32, InviteCode.LETTERS.toSet().size)
    }

    @Test
    fun theLaterChangeStaysWhateverTheOrder() {
        val old = Kept(KeptKind.Trip, "a", yes, noon)
        val gone = Kept(KeptKind.Trip, "a", null, noon + 1.minutes)
        assertEquals(gone, Sync.later(old, gone))
        assertEquals(gone, Sync.later(gone, old))
        val same = gone.copy(changed = noon)
        assertEquals(Sync.later(old, same), Sync.later(same, old))
    }

    @Test
    fun changesAreWhatWasAddedChangedOrRemoved() {
        val before = mapOf(key("a") to yes, key("b") to yes, key("c") to JsonPrimitive(1))
        val now = mapOf(key("a") to yes, key("c") to JsonPrimitive(2), key("d") to yes)
        val found = Sync.changes(before, now, noon).associate { it.id to it.value }
        assertEquals(mapOf("b" to null, "c" to JsonPrimitive(2), "d" to yes), found)
        assertEquals(emptyList(), Sync.changes(now, now, noon))
    }

    @Test
    fun anAnswerDoesNotUndoWhatIsStillWaiting() {
        val mine = mapOf(key("a") to yes, key("b") to yes)
        val waiting = listOf(Kept(KeptKind.Trip, "a", yes, noon + 1.minutes), Kept(KeptKind.Trip, "x", null, noon + 1.minutes))
        val incoming = listOf(
            Kept(KeptKind.Trip, "a", null, noon), Kept(KeptKind.Trip, "b", null, noon),
            Kept(KeptKind.Trip, "c", yes, noon), Kept(KeptKind.Trip, "x", yes, noon),
        )
        assertEquals(setOf(key("a"), key("c")), Sync.merged(mine, waiting, incoming).keys)
    }

    @Test
    fun aRemovalSurvivesTheWayOverTheNetwork() {
        val gone = Kept(KeptKind.Done, "a", null, noon)
        assertEquals(gone, Api.json.decodeFromString(Api.json.encodeToString(gone)))
        val kept = gone.copy(value = yes)
        assertEquals(kept, Api.json.decodeFromString(Api.json.encodeToString(kept)))
    }
}
