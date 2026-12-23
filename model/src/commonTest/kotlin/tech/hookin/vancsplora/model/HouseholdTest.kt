package tech.hookin.vancsplora.model

import kotlin.random.Random
import kotlin.test.*
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class HouseholdTest {
    private val noon = Instant.parse("2027-01-13T20:00:00Z")
    private val milk = Entry("milk", "l", text = "Milk", made = noon)

    @Test
    fun aTickAndACorrectionBothStay() {
        val ticked = milk.copy(done = true, ticked = noon + 1.minutes, by = "kim")
        val corrected = milk.copy(text = "Oat milk", written = noon + 2.minutes)
        val both = Checklists.merged(ticked, corrected)
        assertEquals("Oat milk", both.text)
        assertTrue(both.done)
        assertEquals("kim", both.by)
        // Ticked and unticked: the later one counts.
        assertFalse(Checklists.merged(both, both.copy(done = false, ticked = noon + 3.minutes)).done)
        // Removed is removed, or a list would come back without its lines.
        assertTrue(Checklists.merged(milk.copy(text = "", gone = true, written = noon + 1.minutes), corrected).gone)
    }

    @Test
    fun theOrderNeverMatters() {
        val dice = Random(7)
        fun any() = Entry(
            "a", listOf("l", "m", null).random(dice), ChecklistKind.entries.random(dice), listOf("x", "y").random(dice), noon + dice.nextInt(3).minutes,
            noon + dice.nextInt(3).minutes, dice.nextBoolean(), dice.nextBoolean(), noon + dice.nextInt(3).minutes, listOf("p", "q", null).random(dice),
        )
        repeat(5_000) {
            val (a, b, c) = List(3) { any() }
            assertEquals(Checklists.merged(a, b), Checklists.merged(b, a))
            assertEquals(Checklists.merged(Checklists.merged(a, b), c), Checklists.merged(a, Checklists.merged(b, c)))
            assertEquals(a, Checklists.merged(a, a))
        }
    }

    @Test
    fun whatIsDoneSinksToTheEnd() {
        val all = listOf(
            Entry("l", kind = ChecklistKind.Shopping, text = "Shopping", made = noon), Entry("old", text = "Old", made = noon, gone = true),
            milk.copy(done = true, ticked = noon + 5.minutes), Entry("eggs", "l", text = "Eggs", made = noon, done = true, ticked = noon + 9.minutes),
            Entry("tea", "l", text = "Tea", made = noon + 2.minutes), Entry("rice", "l", text = "Rice", made = noon + 1.minutes),
            Entry("nuts", "l", text = "Nuts", made = noon, gone = true), Entry("tap", "m", text = "Fix the tap", made = noon),
        )
        assertEquals(listOf("l"), Checklists.lists(all).map { it.id })
        assertEquals(listOf("rice", "tea", "eggs", "milk"), Checklists.lines(all, "l").map { it.id })
    }
}
