package tech.hookin.vancsplora

import io.ktor.http.HttpStatusCode
import kotlin.test.*
import kotlin.time.Duration.Companion.days
import kotlinx.coroutines.test.runTest
import tech.hookin.vancsplora.data.Bell
import tech.hookin.vancsplora.data.Reply
import tech.hookin.vancsplora.model.*

class CrewTest {
    private val server = FakeServer()
    private val clock = TestClock()
    private fun phone() = TestPhone(server, clock::now)
    private val urls get() = server.asked.map { it.url }

    @Test
    fun joiningLastsUntilTheNextStart() = runTest {
        val phone = phone()
        assertFalse(phone.crew.joined)
        assertIs<Reply.Yes<Account>>(phone.join())
        assertTrue(phone.crew.joined)
        phone.restart()
        assertTrue(phone.crew.joined)
        assertEquals("Kim", phone.crew.account?.me?.name)
        assertNull(server.asked.first().auth)
    }

    @Test
    fun aWrongCodeSaysWhatTheServerSays() = runTest {
        val phone = phone()
        assertEquals(Reply.Refused("This code does not work."), phone.crew.join(CODE.reversed(), "Kim", Platform.Ios, "iPhone"))
        assertFalse(phone.crew.joined)
        assertNull(phone.vault.token)
    }

    @Test
    fun aPhoneWithoutASafePlaceDoesNotUseUpTheCode() = runTest {
        val phone = TestPhone(server, clock::now, vault = MemoryVault(broken = true))
        assertEquals(Reply.NoVault, phone.join())
        assertEquals(emptyList(), server.asked)
    }

    @Test
    fun everyKindOfFailureIsToldApart() = runTest {
        val phone = phone()
        phone.join()
        server.up = false
        assertEquals(Reply.Offline, phone.crew.refresh())
        server.up = true
        val expected = listOf(
            HttpStatusCode.BadGateway to Reply.Offline, HttpStatusCode.TooManyRequests to Reply.TooMany, HttpStatusCode.Found to Reply.Offline,
            HttpStatusCode.Forbidden to Reply.Refused(null), HttpStatusCode.OK to Reply.Offline,
        )
        expected.forEach { (status, reply) ->
            server.instead = status to "<html>"
            assertEquals<Any>(reply, phone.crew.refresh(), "$status")
        }
        // Only a real "done" may say that everything was deleted.
        server.instead = HttpStatusCode.OK to ""
        assertEquals<Any>(Reply.Offline, phone.crew.deleteAccount())
        assertTrue(phone.crew.joined)
    }

    @Test
    fun beingSignedOutForgetsTheTokenAndNothingElse() = runTest {
        val phone = phone()
        phone.saved.toggleTrip("tofino")
        phone.join()
        server.signOutAll()
        assertEquals(Reply.SignedOut, phone.crew.refresh())
        assertFalse(phone.crew.joined)
        assertTrue(phone.crew.thrownOut)
        assertNull(phone.vault.token)
        phone.restart()
        assertTrue(phone.crew.thrownOut)
        assertEquals(setOf("tofino"), phone.saved.trips)
        val before = server.asked.size
        assertEquals(Reply.SignedOut, phone.crew.refresh())
        assertEquals(before, server.asked.size)
    }

    @Test
    fun aFreshInstallDoesNotSignInByItself() {
        // The Keychain still holds the token of the app that was deleted.
        val vault = MemoryVault("old-token")
        assertFalse(TestPhone(server, clock::now, vault = vault).crew.joined)
        assertNull(vault.token)
    }

    @Test
    fun aVaultThatIsLockedForAWhileDoesNotSignOut() = runTest {
        val phone = phone()
        phone.joinAndSync()
        phone.vault.broken = true
        phone.restart()
        assertTrue(phone.crew.joined)
        assertEquals("Kim", phone.crew.account?.me?.name)
        phone.saved.toggleTrip("tofino")
        val before = server.asked.size
        assertEquals(Reply.Offline, phone.keeper.sync())
        assertEquals(before, server.asked.size)
        phone.vault.broken = false
        assertIs<Reply.Yes<Unit>>(phone.keeper.sync())
        assertEquals(listOf("tofino"), server.live.map { it.id })
        // Someone whose phone never gives it out again can still leave.
        phone.vault.broken = true
        phone.restart()
        assertIs<Reply.Yes<Unit>>(phone.crew.signOut())
        assertFalse(phone.crew.joined)
    }

    @Test
    fun aPhoneThatIsNotUnlockedYetKeepsTheToken() = runTest {
        val phone = phone()
        phone.join()
        val token = phone.vault.token
        // Started in the background after a restart: the vault is shut, and the settings look as if there were none.
        phone.vault.broken = true
        val empty = MemorySettings()
        val early = TestPhone(server, clock::now, empty, phone.vault)
        early.beacon.awake(Geo.DOWNTOWN)
        assertEquals(token, phone.vault.token)
        assertEquals(emptySet(), empty.keys)
        // Unlocked, but the same start still sees no settings.
        phone.vault.broken = false
        TestPhone(server, clock::now, empty, phone.vault)
        assertEquals(token, phone.vault.token)
        phone.restart()
        assertTrue(phone.crew.joined)
        assertEquals("Kim", phone.crew.account?.me?.name)
        // The same on a phone that has no mark, because an older version of the app put the token there.
        val old = MemoryVault(token, broken = true)
        TestPhone(server, clock::now, MemorySettings(), old)
        assertEquals(token, old.token)
    }

    @Test
    fun aTokenThatIsLostMeansSignedOut() = runTest {
        val phone = phone()
        phone.join()
        phone.vault.token = null
        phone.restart()
        assertFalse(phone.crew.joined)
        assertNull(phone.crew.account)
    }

    @Test
    fun signingOutAndDeletingKeepWhatIsOnThePhone() = runTest {
        for (leave in listOf<suspend TestPhone.() -> Reply<Unit>>({ crew.signOut() }, { crew.deleteAccount() })) {
            val phone = phone()
            phone.saved.toggleIdea("museum")
            phone.joinAndSync()
            assertIs<Reply.Yes<Unit>>(phone.leave())
            assertFalse(phone.crew.joined)
            assertFalse(phone.crew.thrownOut)
            assertEquals(Reply.SignedOut, phone.keeper.sync())
            phone.restart()
            assertEquals(setOf("museum"), phone.saved.ideas)
            assertFalse(phone.settings.hasKey("sync"))
        }
        assertEquals(emptyList(), server.live)
    }

    @Test
    fun theTokenIsOnlyInItsHeader() = runTest {
        val phone = phone()
        phone.joinAndSync()
        val token = phone.vault.token!!
        phone.crew.signOut(Device("a/b?c#d", "Old", Platform.Ios, false))
        // Even a server that repeats it does not get it onto the screen.
        server.instead = HttpStatusCode.BadRequest to """{"message":"Bad token $token"}"""
        assertEquals(Reply.Refused(null), phone.crew.refresh())
        assertTrue(server.asked.drop(1).all { it.auth == "Bearer $token" })
        assertTrue(server.asked.none { token in it.url || token in it.body })
        assertTrue(urls.all { it.startsWith("http://test/v1/") })
        assertTrue(urls.any { it.endsWith("/devices/a%2Fb%3Fc%23d") }, "$urls")
        assertTrue(phone.settings.keys.none { token in phone.settings.getStringOrNull(it).orEmpty() })
    }

    @Test
    fun invitationsOnlyFillInTheCode() {
        fun open(url: String): Errand? { Arrivals.errand.value = null; Arrivals.link(url); return Arrivals.errand.value }
        assertEquals(Errand.Join(CODE), open("vancsplora://join/$CODE"))
        assertEquals(Errand.Join(CODE), open("VANCSPLORA://join/abcd-efgh-jklm-npqr-stuv"))
        assertEquals(Errand.Join(""), open("vancsplora://join/nonsense"))
        listOf("vancsplora://wishes", "https://example.com/#$CODE", "").forEach { assertNull(open(it), it) }
        assertEquals(CODE, InviteCode.read(AppConfig.invitation(CODE)))
        Arrivals.errand.value = null
        Arrivals.notification("something else")
        assertNull(Arrivals.errand.value)
        Arrivals.notification(PushOpen.WISHES)
        assertEquals(Errand.Wishes, Arrivals.errand.value)
        Arrivals.notification(PushOpen.CREW)
        assertEquals(Errand.Crew, Arrivals.errand.value)
        Arrivals.errand.value = null
        assertEquals(emptyList(), server.asked)
    }

    // ---- Notifications ----

    private class Ringing(var allows: Boolean, override val canNotify: Boolean = true) : Phone {
        var asked = 0
        override val platform = Platform.Android
        override val device = "Pixel"
        override val compass = FakeCompass()
        override suspend fun allowsNotifications() = allows
        override suspend fun askForNotifications(): Boolean { asked++; return allows }
        override fun listen() { Arrivals.pushAddress("address") }
        override fun stopListening() {}
        override fun openNotificationSettings() {}
        override fun copy(text: String) {}
        override fun share(text: String) {}
        override fun save(name: String, text: String) {}
    }

    @Test
    fun nobodyIsAskedWithoutAnAccountOrTwice() = runTest {
        val phone = phone()
        val bell = Bell(phone.crew, Ringing(allows = true), phone.settings)
        bell.offer()
        assertFalse(bell.asking)
        phone.join()
        assertFalse(Bell(phone.crew, Ringing(true, canNotify = false), phone.settings).also { it.offer() }.asking)
        bell.offer()
        assertTrue(bell.asking)
        bell.turnOff()
        bell.offer()
        assertFalse(bell.asking)
        assertFalse(Bell(phone.crew, Ringing(allows = true), phone.settings).also { it.offer() }.asking)
        assertNull(server.push)
    }

    @Test
    fun theServerKnowsTheAddressOnlyWhileSomeoneWantsIt() = runTest {
        Arrivals.address.value = null
        val phone = phone()
        phone.join()
        val ringing = Ringing(allows = true)
        val bell = Bell(phone.crew, ringing, phone.settings)
        bell.settle()
        assertNull(Arrivals.address.value)
        bell.turnOn()
        assertEquals("address", server.push)
        val before = server.asked.size
        bell.settle()
        assertEquals(before, server.asked.size)
        // Turned off without a connection: it is taken back as soon as there is one.
        server.up = false
        bell.turnOff()
        assertEquals("address", server.push)
        server.up = true
        Bell(phone.crew, ringing, phone.settings).settle()
        assertNull(server.push)
        ringing.allows = false
        bell.turnOn()
        assertEquals(Bell.State.Blocked, bell.state)
        assertNull(server.push)
        Arrivals.address.value = null
    }

    @Test
    fun anAddressTheServerDroppedIsToldAgain() = runTest {
        Arrivals.address.value = null
        val phone = phone()
        phone.join()
        var now = clock.now()
        fun bell() = Bell(phone.crew, Ringing(allows = true), phone.settings) { now }
        val bell = bell()
        bell.turnOn()
        // As after Apple turned it down.
        server.push = null
        bell.settle()
        assertNull(server.push)
        now += 1.days
        bell.settle()
        assertEquals("address", server.push)
        server.push = null
        bell().settle()
        assertEquals("address", server.push)
        Arrivals.address.value = null
    }

    @Test
    fun aRequestSentWhileTheListLoadsStaysInIt() = runTest {
        val phone = phone()
        phone.join()
        phone.crew.request("Whale alarm")
        server.whileReading = { phone.crew.request("Raccoon map") }
        phone.crew.loadRequests()
        assertEquals(listOf("Raccoon map", "Whale alarm"), phone.crew.requests?.map { it.text })
    }
}
