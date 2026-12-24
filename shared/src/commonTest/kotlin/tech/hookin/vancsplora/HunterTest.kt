package tech.hookin.vancsplora

import kotlin.test.*
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.test.runTest
import tech.hookin.vancsplora.data.Hunter
import tech.hookin.vancsplora.model.Hunt

class HunterTest {
    private val server = FakeServer()
    private val clock = TestClock()
    private val now = clock.now()

    @Test
    fun aSearchIsFollowedToItsEnd() = runTest {
        val phone = TestPhone(server, clock::now).also { it.join() }
        val hunter = Hunter(phone.crew) { now }
        hunter.follow(start = false)
        assertEquals(0, server.huntsAsked)
        assertNull(hunter.news)
        server.hunts = mutableListOf(Hunt(true, 0, 3), Hunt(true, 2, 3), Hunt(false, 3, 3, 1, now, listOf("a", "b"), wait = 1800))
        hunter.follow(start = true)
        assertEquals(1, server.huntsAsked)
        assertEquals(now to setOf("a", "b"), hunter.news to hunter.fresh)
        assertEquals(now + 30.minutes, hunter.again)
        // Nothing found: no list has to load again.
        server.hunts = mutableListOf(Hunt(false, 3, 3, finished = now))
        hunter.follow(start = false)
        assertNull(hunter.news)
    }

    @Test
    fun withoutAConnectionItSaysSoOnlyToWhoeverAsked() = runTest {
        val phone = TestPhone(server, clock::now).also { it.join() }
        val hunter = Hunter(phone.crew) { now }
        server.up = false
        hunter.follow(start = false)
        assertNull(hunter.trouble)
        hunter.follow(start = true)
        assertNotNull(hunter.trouble)
        server.up = true
        hunter.follow(start = false)
        assertNull(hunter.trouble)
    }
}
