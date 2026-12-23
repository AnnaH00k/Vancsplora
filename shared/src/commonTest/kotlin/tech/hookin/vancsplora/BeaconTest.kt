package tech.hookin.vancsplora

import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlin.test.*
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import tech.hookin.vancsplora.data.Beacon.State
import tech.hookin.vancsplora.data.Compass.Leave
import tech.hookin.vancsplora.data.Reply
import tech.hookin.vancsplora.model.*

class BeaconTest {
    private val server = FakeServer()
    private var now = Instant.parse("2027-01-13T20:00:00Z")
    private fun phone() = TestPhone(server, { now })
    private val home = GeoPoint(49.26543, -123.15678)
    private fun GeoPoint.north(km: Double) = GeoPoint(lat + km / 111.2, lon)
    private val told get() = server.asked.count { it.url.endsWith(MemberApi.POSITION) }

    @Test
    fun theQuestionIsAskedOnce() = runTest {
        val a = phone().also { it.join() }
        assertEquals(State.Unasked, a.beacon.state)
        // Nothing leaves the phone, and it asks for nothing, before there is an answer.
        a.beacon.report(home); a.beacon.settle(); a.beacon.awake(home)
        assertEquals(0 to 0, told to a.compass.asked)
        a.beacon.stop(); a.beacon.settle()
        assertEquals(Showing.Off, server.sharing.showing)
        assertEquals(State.Off, a.beacon.state)
        a.restart()
        assertEquals(State.Off, a.beacon.state)
        // Nor on a second phone.
        val b = phone().also { it.join() }
        assertEquals(State.Off, b.beacon.state)
        assertEquals(0, a.compass.asked + b.compass.asked)
    }

    @Test
    fun aNoWithoutAConnectionIsAnAnswerToo() = runTest {
        val a = phone().also { it.join() }
        server.up = false
        a.beacon.stop(); a.beacon.settle()
        assertEquals(State.Off, a.beacon.state)
        a.restart()
        assertEquals(State.Off, a.beacon.state)
        assertNull(server.sharing.showing)
        server.up = true
        a.beacon.settle()
        assertEquals(Showing.Off, server.sharing.showing)
        assertFalse(a.beacon.untold)
    }

    @Test
    fun aYesShowsRoughlyWhereSomeoneIs() = runTest {
        val a = phone().also { it.join() }
        assertIs<Reply.Yes<Account>>(a.beacon.start(Showing.About))
        assertEquals(State.Here to Showing.About, a.beacon.state to a.beacon.sending)
        a.beacon.report(home)
        assertEquals(listOf(Api.snap(home)), server.positions)
        assertNotEquals(home, server.positions.single())
        // The exact place is nowhere: not in a request, and not on the phone.
        val traces = server.asked.map { it.body } + a.settings.keys.map { a.settings.getStringOrNull(it).orEmpty() }
        assertTrue(traces.none { "49.26543" in it || "123.15678" in it })
        a.beacon.start(Showing.Exact)
        a.beacon.report(home)
        assertEquals(home, server.positions.last())
        // Back to roughly, also on the phone.
        a.beacon.start(Showing.About)
        a.beacon.report(home)
        assertEquals(Api.snap(home), server.positions.last())
        assertTrue(a.settings.keys.none { "49.26543" in a.settings.getStringOrNull(it).orEmpty() })
    }

    @Test
    fun aPhoneThatDoesNotAllowItCountsAsANo() = runTest {
        val a = phone().also { it.join() }
        a.compass.says = Leave.None
        assertEquals(Reply.NoLeave, a.beacon.start(Showing.About))
        assertNull(server.sharing.showing)
        a.beacon.settle()
        assertEquals(Showing.Off, server.sharing.showing)
        assertEquals(State.Off, a.beacon.state)
        a.beacon.report(home)
        assertEquals(0, told)
        // Allowed later in the phone's settings: nothing starts by itself, only with another yes.
        a.compass.leave = Leave.WhileOpen; a.compass.says = Leave.WhileOpen
        a.beacon.settle(); a.beacon.report(home)
        assertEquals(0, told)
        a.beacon.start(Showing.About); a.beacon.report(home)
        assertEquals(1, told)
        // Taken back there, it ends at once.
        a.compass.leave = Leave.None
        a.beacon.settle(); now += 5.hours; a.beacon.report(home)
        assertEquals(1, told)
        assertEquals(State.Here to Showing.Off, a.beacon.state to a.beacon.sending)
    }

    @Test
    fun nothingIsSentAfterAStop() = runTest {
        val a = phone().also { it.join() }
        a.compass.says = Leave.Always
        a.beacon.start(Showing.Exact); a.beacon.allowAlways(); a.beacon.report(home)
        assertEquals(Showing.Exact, a.compass.awake)
        server.up = false
        // One is still waiting for a connection when they stop.
        a.beacon.report(home.north(3.0))
        val before = told
        a.beacon.stop()
        assertEquals(State.Off to Showing.Off, a.beacon.state to a.compass.awake)
        assertTrue(a.beacon.untold)
        a.beacon.report(home.north(5.0)); a.beacon.settle(); a.beacon.awake(home.north(5.0))
        a.restart()
        a.beacon.report(home.north(5.0)); a.beacon.awake(home.north(5.0))
        assertEquals(before, told)
        assertFalse(a.settings.hasKey("where.last"))
        assertEquals(Showing.Exact, server.sharing.showing)
        server.up = true
        a.beacon.awake(home.north(5.0))
        assertEquals(Showing.Off, server.sharing.showing)
        a.beacon.report(home.north(9.0))
        assertEquals(before, told)
        assertFalse(a.beacon.untold)
    }

    @Test
    fun aStopWhileTheYesIsOnItsWayWins() = runTest {
        val a = phone().also { it.join() }
        server.meanwhile = { a.beacon.stop() }
        a.beacon.start(Showing.About)
        a.beacon.report(home)
        assertEquals(State.Off to 0, a.beacon.state to told)
        a.beacon.settle()
        assertEquals(Showing.Off, server.sharing.showing)
        // And one while a position is.
        a.beacon.start(Showing.About)
        server.meanwhile = { a.beacon.stop() }
        a.beacon.report(home)
        assertFalse(a.settings.hasKey("where.last"))
        a.beacon.settle(); now += 9.hours; a.beacon.report(home)
        assertEquals(Showing.Off to 1, server.sharing.showing to told)
    }

    @Test
    fun aLateStopDoesNotEndWhatAnotherPhoneBegan() = runTest {
        val (a, b) = phone().also { it.join() } to phone().also { it.join() }
        a.beacon.start(Showing.About)
        server.up = false
        a.beacon.stop()
        server.up = true
        b.beacon.start(Showing.Exact)
        a.beacon.settle()
        assertEquals(Showing.Exact, server.sharing.showing)
        assertEquals(State.Elsewhere, a.beacon.state)
        // But someone who taps stop here means all of it.
        server.up = false
        a.beacon.stop()
        server.up = true
        a.beacon.settle()
        assertEquals(Showing.Off, server.sharing.showing)
    }

    @Test
    fun onlyOnePhoneTells() = runTest {
        val (a, b) = phone().also { it.join() } to phone().also { it.join() }
        a.beacon.start(Showing.About); a.beacon.allowAlways(); a.beacon.report(home)
        assertEquals(Showing.About, a.compass.awake)
        b.beacon.start(Showing.About); b.beacon.report(home.north(8.0))
        a.beacon.report(home.north(2.0))
        assertEquals(State.Elsewhere to Showing.Off, a.beacon.state to a.compass.awake)
        assertEquals(2, server.positions.size)
        val before = told
        a.beacon.report(home.north(4.0)); a.restart(); a.beacon.report(home.north(6.0))
        assertEquals(before, told)
        // Taking over.
        a.beacon.start(Showing.About); a.beacon.report(home)
        assertEquals(State.Here, a.beacon.state)
        b.beacon.report(home.north(12.0))
        assertEquals(State.Elsewhere, b.beacon.state)
        assertEquals(3, server.positions.size)
    }

    @Test
    fun aConflictBecauseItWasTurnedOffMeansOff() = runTest {
        val a = phone().also { it.join() }
        a.beacon.start(Showing.About)
        server.sharing = Sharing(Showing.Off); server.teller = null
        a.beacon.report(home)
        assertEquals(State.Off, a.beacon.state)
    }

    @Test
    fun onlyARealMoveIsTold() = runTest {
        val a = phone().also { it.join() }
        a.beacon.start(Showing.Exact); a.beacon.report(home)
        a.beacon.report(home.north(0.08)); assertEquals(1, told)
        a.beacon.report(home.north(0.12)); assertEquals(2, told)
        a.beacon.start(Showing.About); a.beacon.report(home); assertEquals(3, told)
        val square = Api.snap(home)
        // To and fro over the edge of a square is no move.
        a.beacon.report(square.north(0.27)); a.beacon.report(square.north(0.29)); a.beacon.report(square.north(-0.29))
        assertEquals(3, told)
        a.beacon.report(square.north(0.6)); assertEquals(4, told)
        // The app may close in between.
        a.restart(); a.beacon.settle()
        a.beacon.report(square.north(0.6)); assertEquals(4, told)
        now += 5.hours
        a.beacon.report(square.north(0.6)); assertEquals(5, told)
    }

    @Test
    fun withoutAConnectionTheLatestIsToldLater() = runTest {
        val a = phone().also { it.join() }
        a.beacon.start(Showing.Exact)
        server.up = false
        a.beacon.report(home); a.beacon.report(home.north(1.0))
        // No list of places while offline, not even on the phone.
        assertFalse(a.settings.hasKey("where.last"))
        server.up = true
        a.beacon.settle(); a.beacon.settle()
        assertEquals(listOf(home.north(1.0)), server.positions)
    }

    @Test
    fun whileTheAppIsClosedOnlyWithASecondYes() = runTest {
        val a = phone().also { it.join() }
        // The phone allows it already, but nobody has answered our own question.
        a.compass.says = Leave.Always
        a.beacon.start(Showing.About)
        assertEquals(Showing.Off to null, a.compass.awake to a.beacon.always)
        a.beacon.awake(home)
        assertEquals(0, told)
        a.beacon.allowAlways()
        assertEquals(Showing.About, a.compass.awake)
        a.beacon.awake()
        assertEquals(listOf(Api.snap(Geo.DOWNTOWN)), server.positions)
        a.restart(); a.beacon.settle()
        assertTrue(a.beacon.awake)
        // Taken back in the app, whatever the phone allows.
        a.beacon.notAlways()
        now += 9.hours; a.beacon.awake(home)
        assertEquals(Showing.Off to 1, a.compass.awake to server.positions.size)
        a.beacon.allowAlways()
        a.crew.signOut(); a.beacon.settle()
        assertEquals(Showing.Off, a.compass.awake)
        // Whoever joins next on this phone is asked again.
        a.join(); a.beacon.start(Showing.About)
        assertEquals(Showing.Off to null, a.compass.awake to a.beacon.always)
        assertFalse(a.settings.hasKey("where.last"))
    }

    @Test
    fun anOldAnswerDoesNotTurnItOnAgain() = runTest {
        val a = phone().also { it.join() }
        a.beacon.start(Showing.About)
        // Asked for before the stop, answered after it.
        server.whileReadingMe = { a.beacon.stop(); a.crew.share(Sharing(Showing.Off)) }
        a.crew.refresh()
        assertEquals(Showing.Off, a.crew.account?.sharing?.showing)
    }

    @Test
    fun someCanBeLeftOut() = runTest {
        val a = phone().also { it.join() }
        a.beacon.start(Showing.About)
        a.beacon.hideFrom(setOf("m7"))
        assertEquals(setOf("m7"), server.sharing.hiddenFrom)
        a.beacon.start(Showing.Exact)
        assertEquals(setOf("m7"), a.beacon.sharing.hiddenFrom)
        a.beacon.stop(); a.beacon.settle()
        assertEquals(setOf("m7"), server.sharing.hiddenFrom)
    }

    @Test
    fun aSecondPhoneChangesTheRestWithoutTakingOver() = runTest {
        val (a, b) = phone().also { it.join() } to phone().also { it.join() }
        a.beacon.start(Showing.About); a.beacon.report(home)
        b.crew.refresh()
        assertEquals(State.Elsewhere, b.beacon.state)
        b.beacon.hideFrom(setOf("m7")); b.beacon.change(Showing.Exact)
        assertEquals(State.Elsewhere to 0, b.beacon.state to b.compass.asked)
        assertEquals(Showing.Exact to setOf("m7"), server.sharing.showing to server.sharing.hiddenFrom)
        a.crew.refresh()
        a.beacon.hideFrom(emptySet()); a.beacon.report(home)
        assertEquals(State.Here, a.beacon.state)
        assertEquals(home, server.positions.last())
    }

    @Test
    fun anOldPlaceIsNotPassedOffAsThisMoments() = runTest {
        val a = phone().also { it.join() }
        a.beacon.start(Showing.Exact)
        val greenland = GeoPoint(70.0, -40.0)
        server.up = false
        a.beacon.report(greenland)
        now += 4.hours
        server.up = true
        // Where the phone is now goes out instead.
        a.beacon.settle()
        assertEquals(listOf(Geo.DOWNTOWN), server.positions)
        // And when the phone says by itself where it is, only that.
        server.up = false
        a.beacon.report(greenland)
        now += 4.hours
        server.up = true
        a.beacon.allowAlways()
        server.positions.clear()
        a.beacon.awake(home)
        assertTrue(greenland !in server.positions)
    }

    @Test
    fun lessCanBeShownWithoutKnowingWhereThePhoneIs() = runTest {
        val a = phone().also { it.join() }
        a.beacon.start(Showing.Exact); a.beacon.report(home)
        val asked = a.compass.asked
        a.compass.leave = Leave.None; a.compass.says = Leave.None
        a.beacon.settle()
        assertIs<Reply.Yes<Account>>(a.beacon.change(Showing.About))
        assertEquals(Showing.About to asked, server.sharing.showing to a.compass.asked)
        // For more than that the phone has to take part.
        assertEquals(Reply.NoLeave, a.beacon.change(Showing.Exact))
        assertEquals(Showing.About, server.sharing.showing)
    }

    @Test
    fun whatAnotherPhoneDecidedMeanwhileStays() = runTest {
        val a = phone().also { it.join() }
        a.beacon.start(Showing.Exact); a.beacon.report(home)
        // Someone else was hidden on another phone, and this one has not heard of it.
        server.sharing = server.sharing.copy(hiddenFrom = setOf("m7"))
        a.beacon.hideFrom(setOf("m8"))
        assertEquals(setOf("m7", "m8"), server.sharing.hiddenFrom)
        server.sharing = server.sharing.copy(hiddenFrom = setOf("m7", "m8", "m9"))
        a.beacon.start(Showing.About)
        assertEquals(setOf("m7", "m8", "m9"), server.sharing.hiddenFrom)
        // Stopped there: neither choice turns it on again.
        a.beacon.start(Showing.Exact)
        server.sharing = server.sharing.copy(showing = Showing.Off); server.teller = null
        a.beacon.hideFrom(setOf("m7"))
        assertEquals(Showing.Off to setOf("m7"), server.sharing.showing to server.sharing.hiddenFrom)
        assertEquals(State.Off, a.beacon.state)
    }

    @Test
    fun otherTroublesDoNotSwitchItOff() = runTest {
        val a = phone().also { it.join() }
        a.beacon.start(Showing.About)
        listOf(HttpStatusCode.BadGateway, HttpStatusCode.TooManyRequests, HttpStatusCode.BadRequest).forEach { server.instead = it to ""; a.beacon.report(home) }
        assertEquals(State.Here, a.beacon.state)
        server.instead = null
        a.beacon.report(home)
        assertEquals(1, server.positions.size)
        assertTrue(server.asked.filter { it.url.endsWith(MemberApi.POSITION) }.all { it.method == HttpMethod.Put })
    }
}
