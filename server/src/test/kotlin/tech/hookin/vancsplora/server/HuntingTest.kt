package tech.hookin.vancsplora.server

import io.ktor.http.HttpStatusCode
import kotlin.test.*
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import tech.hookin.vancsplora.model.*

/** Someone asks the server to look for events now. */
class HuntingTest : MemberApiTest() {
    private val scope = CoroutineScope(Dispatchers.Default)
    private val gate = CompletableDeferred<Unit>()
    @Volatile private var events = setOf("old")
    private val asked = java.util.concurrent.atomic.AtomicInteger()
    override val members by lazy {
        val sources = listOf<suspend () -> Boolean>(
            { asked.incrementAndGet(); true },
            { gate.await(); events = events + "new"; true },
            { gate.await(); false },
        )
        Members(accounts, Keeping(accounts, clock), Searches(database, SomeEvents(), emptyList(), emptyList(), clock), Crew(accounts, clock), HouseholdLists(accounts, clock), Hunting(sources, { events }, scope, clock))
    }

    @AfterTest fun stop() = scope.cancel()

    private suspend fun until(look: suspend () -> Hunt, right: (Hunt) -> Boolean): Hunt = withTimeout(5_000) { var now = look(); while (!right(now)) { delay(20); now = look() }; now }

    @Test
    fun oneSearchForEverybodyAndThenAPause() = api {
        val ada = owner()
        val ben = ada.invites("Ben")
        suspend fun look(who: Session) = ask("GET", MemberApi.HUNT, who.token).read<Hunt>()
        suspend fun start(who: Session) = ask("POST", MemberApi.HUNT, who.token).read<Hunt>()
        assertEquals(Hunt(false, total = 3), look(ada))
        assertTrue(start(ada).running)
        assertEquals(Hunt(true, 1, 3), until({ look(ben) }) { it.done == 1 })
        // Ben joins the same search.
        assertTrue(start(ben).running)
        assertEquals(1, asked.get())
        gate.complete(Unit)
        val end = until({ look(ben) }) { !it.running }
        assertEquals(Hunt(false, 3, 3, failed = 1, finished = clock.now, fresh = listOf("new"), wait = 1800), end)
        clock.now += 29.minutes
        assertEquals(60, start(ada).wait)
        assertEquals(1, asked.get())
        clock.now += 1.minutes
        assertTrue(start(ada).running)
        assertEquals(emptyList(), until({ look(ada) }) { !it.running }.fresh)
        assertEquals(2, asked.get())
        assertEquals(HttpStatusCode.Unauthorized, ask("POST", MemberApi.HUNT).status)
    }
}
