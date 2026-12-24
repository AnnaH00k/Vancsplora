package tech.hookin.vancsplora.server

import io.ktor.http.HttpStatusCode
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import kotlin.io.path.writeText
import kotlin.test.*
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.builtins.ListSerializer
import tech.hookin.vancsplora.model.*

/** Accounts made on the laptop before anyone has a phone. */
class FamilyTest : MemberApiTest() {
    private val house = Home(Home.Kind.Exact, "1 Example Street", GeoPoint(49.2827, -123.1207))
    private val family = listOf(
        Prepared("Ada", MemberKind.Alien, owner = true),
        Prepared("Ben", MemberKind.Vancouverite, "harbour", home = house),
        Prepared("Cleo", MemberKind.Vancouverite, "harbour", home = house),
        Prepared("Dora", MemberKind.Alien),
    )

    private val pins = HashMap<String, String>()

    private suspend fun run(vararg args: String): Pair<Int, String> {
        val out = ByteArrayOutputStream()
        val code = command(args.toList(), mapOf("DATA_DIR" to "$folder"), PrintStream(out, true, Charsets.UTF_8), clock)
        return code to out.toString(Charsets.UTF_8)
    }

    private suspend fun made(people: List<Prepared>): Pair<Int, String> {
        val file = folder.resolve("people.json").also { it.writeText(Api.json.encodeToString(ListSerializer(Prepared.serializer()), people)) }
        return run("people", "$file").also { (_, text) -> file.toFile().delete(); PIN.findAll(text).forEach { pins[it.groupValues[1]] = it.groupValues[2] } }
    }

    private fun code(text: String) = Regex("[A-Z2-9]{4}(-[A-Z2-9]{4}){4}").find(text)!!.value

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.names(code: String): List<Member> = ask("POST", MemberApi.FAMILY, body = json(FamilyCode(code))).read()
    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.come(code: String, member: String, attempt: String? = null, pin: String? = null, from: String? = null) =
        ask("POST", MemberApi.JOIN, body = json(JoinRequest(code, "ignored", Platform.Ios, "Phone", member, attempt, pin ?: pins.getValue(accounts.named(member).single().name))), from = from)

    @Test
    fun everyoneComesOnceAndFindsTheOthers() = api {
        val (status, text) = made(family)
        assertEquals(0, status, text)
        assertEquals(setOf("Ada", "Ben", "Cleo", "Dora"), pins.keys)
        assertTrue("Example Street" !in text)
        val code = code(text)
        val people = names(code)
        assertEquals(listOf("Ada" to MemberKind.Alien, "Ben" to MemberKind.Vancouverite, "Cleo" to MemberKind.Vancouverite, "Dora" to MemberKind.Alien), people.map { it.name to it.kind })
        val ben = come(code, people[1].id).read<Session>()
        assertEquals(house, ben.home)
        assertEquals(listOf("Cleo") to listOf("Ada", "Dora"), ben.account.household.map { it.name } to ben.account.friends.map { it.name })
        assertEquals("Ben", ben.account.me.name)
        // Nobody can come as somebody who is there already.
        assertEquals(HttpStatusCode.Conflict, come(code, people[1].id).status)
        assertEquals(listOf("Ada", "Cleo", "Dora"), names(code).map { it.name })
        val ada = come(code, people[0].id).read<Session>()
        assertTrue(ada.account.owner)
        assertNull(ada.home)
        come(code, people[3].id).read<Session>()
        val cleo = come(code, people[2].id).read<Session>()
        assertEquals(emptyList(), names(code))
        assertEquals(HttpStatusCode.Conflict, come(code, people[2].id).status)
        // No address is left on the disk once the phones have used their tokens.
        assertTrue(files().any { "Example Street" in it })
        for (each in listOf(ben, cleo)) ask("GET", MemberApi.ME, each.token).read<Account>()
        assertTrue(files().none { "Example Street" in it })
        assertEquals(1 to "Nobody is missing.", run("family").let { (code, words) -> code to words.trim() })
    }

    @Test
    fun whoeverMissedTheAnswerMayAskAgain() = api {
        val code = code(made(family).second)
        val ben = names(code)[1].id
        val (mine, other) = "m".repeat(36) to "o".repeat(36)
        val lost = come(code, ben, mine).read<Session>()
        assertEquals(HttpStatusCode.Conflict, come(code, ben, other).status)
        assertEquals(HttpStatusCode.Conflict, come(code, ben).status)
        val again = come(code, ben, mine).read<Session>()
        assertEquals(house, again.home)
        // The phone that was never heard of is gone, and there is only the one.
        assertEquals(HttpStatusCode.Unauthorized, ask("GET", MemberApi.ME, lost.token).status)
        assertEquals(1, ask("GET", MemberApi.ME, again.token).read<Account>().devices.size)
        // It has arrived, so that was the last time.
        assertEquals(HttpStatusCode.Conflict, come(code, ben, mine).status)
    }

    @Test
    fun onlyTheRightPinOpensAnAccount() = api {
        val code = code(made(family).second)
        val (ada, ben) = names(code).map { it.id }
        val right = pins.getValue("Ben")
        fun wrong(it: Int) = "%06d".format((right.toInt() + it) % 1_000_000)
        assertEquals(HttpStatusCode.Forbidden, ask("POST", MemberApi.JOIN, body = json(JoinRequest(code, "x", Platform.Ios, "Phone", ben))).status)
        for (i in 1..4) assertEquals(HttpStatusCode.Forbidden, come(code, ben, pin = wrong(i)).status)
        // Now even the right one has to wait, but only here and only for this name.
        assertEquals(HttpStatusCode.TooManyRequests, come(code, ben).status)
        come(code, ada).read<Session>()
        // Guesses from many places are stopped too.
        for (address in 1..4) for (i in 1..5) assertEquals(HttpStatusCode.Forbidden, come(code, ben, pin = wrong(i), from = "203.0.113.$address").status)
        assertEquals(HttpStatusCode.TooManyRequests, come(code, ben, from = "203.0.113.9").status)
        clock.now += 16.minutes
        assertEquals("Ben", come(code, ben).read<Session>().account.me.name)
        // The database holds no PIN that could be read.
        assertTrue(files().none { file -> pins.values.any { ":$it" in file } })
    }

    @Test
    fun aLostPinIsReplaced() = api {
        val code = code(made(family).second)
        val ben = names(code)[1].id
        val old = pins.getValue("Ben")
        val (status, text) = run("pin", "Ben")
        assertEquals(0, status)
        val new = Regex("[0-9]{6}").find(text)!!.value
        if (new != old) assertEquals(HttpStatusCode.Forbidden, come(code, ben, pin = old).status)
        come(code, ben, pin = new).read<Session>()
        assertEquals(1, run("pin", "Ben").first)
        assertEquals(1, run("pin", "Nobody").first)
    }

    @Test
    fun someoneCanStartOver() = api {
        val code = code(made(family).second)
        val (ada, ben, cleo) = names(code).map { it.id }
        val first = come(code, ben).read<Session>()
        ask("PUT", MemberApi.ME, first.token, json(MyDetails("Benny", MemberKind.Vancouverite))).read<Account>()
        val kept = SyncRequest(0, listOf(Kept(KeptKind.Trip, "tofino", kotlinx.serialization.json.JsonPrimitive(true), clock.now())))
        ask("POST", MemberApi.SYNC, first.token, json(kept)).read<SyncAnswer>()
        share(first, Showing.Exact)
        move(first, house.point)
        ask("PUT", MemberApi.PAGE, first.token, json(PageChoice(figures = false, saved = true))).read<Account>()
        ask("POST", MemberApi.REQUESTS, first.token, json(NewFeatureRequest("Dark mode"))).read<FeatureRequest>()
        val owner = come(code, ada).read<Session>()

        val (status, text) = run("again", "Ben")
        assertEquals(0, status, text)
        val pin = Regex("[0-9]{6}").find(text)!!.value
        assertEquals(HttpStatusCode.Unauthorized, ask("GET", MemberApi.ME, first.token).status)
        assertEquals(listOf("Ben", "Cleo", "Dora"), names(code).map { it.name })
        assertEquals(emptyList(), crew(owner))
        // The file brings the home back, and nobody gets a second account.
        val (_, words) = made(family)
        assertTrue("already" in words, words)
        val second = come(code, ben, pin = pin).read<Session>()
        assertEquals(house, second.home)
        assertEquals(first.account.me.id to "Ben", second.account.me.id to second.account.me.name)
        assertEquals(PageChoice(), second.account.page)
        assertEquals(listOf(cleo), second.account.household.map { it.id })
        assertEquals(emptyList(), ask("POST", MemberApi.SYNC, second.token, json(SyncRequest())).read<SyncAnswer>().items)
        // What they asked for is still there for the owner.
        assertEquals(listOf("Dark mode"), ask("GET", MemberApi.REQUESTS, owner.token).read<List<FeatureRequest>>().map { it.text })
        assertEquals(HttpStatusCode.OK, ask("GET", MemberApi.ME, owner.token).status)
        // Those who are here do not get their home back into the database.
        ask("GET", MemberApi.ME, second.token).read<Account>()
        made(listOf(family[0], family[1]))
        assertEquals(0, database.read { one("SELECT COUNT(*) FROM prepared WHERE home IS NOT NULL AND member = ?", ben) { it.int(0) } })
        assertEquals(1, run("again", "Nobody").first)
    }

    @Test
    fun strangersWhoGuessDoNotKeepTheFamilyOut() = api {
        val code = code(made(family).second)
        val answers = (1..20).flatMap { address -> (1..5).map { ask("POST", MemberApi.FAMILY, body = json(FamilyCode("ABCD-EFGH-JKLM-NPQR-STUV")), from = "203.0.113.$address").status } }
        assertTrue(HttpStatusCode.TooManyRequests in answers)
        assertEquals(4, names(code).size)
    }

    @Test
    fun ofTwoPhonesOneIsQuicker() = api {
        val code = code(made(family).second)
        val dora = names(code).last().id
        val answers = coroutineScope { (1..6).map { async { come(code, dora).status } }.awaitAll() }
        assertEquals(1 to 5, answers.count { it == HttpStatusCode.OK } to answers.count { it == HttpStatusCode.Conflict })
    }

    @Test
    fun withoutTheRightCodeThereIsNothingToSee() = api {
        val old = code(made(family).second)
        val dora = names(old).last().id
        val new = code(run("family").second)
        for (bad in listOf(old, "", "ABCD-EFGH-JKLM-NPQR-STUV")) {
            assertEquals(HttpStatusCode.NotFound, ask("POST", MemberApi.FAMILY, body = json(FamilyCode(bad))).status)
            assertEquals(HttpStatusCode.NotFound, come(bad, dora).status)
        }
        assertEquals(HttpStatusCode.Forbidden, ask("POST", MemberApi.FAMILY, body = json(FamilyCode(new)), origin = "https://elsewhere.example").status)
        // It is no invitation: nobody new gets in with it.
        assertEquals(HttpStatusCode.NotFound, ask("POST", MemberApi.JOIN, body = json(JoinRequest(new, "Eve", Platform.Ios, "Phone"))).status)
        clock.now += 61.days
        assertEquals(HttpStatusCode.NotFound, ask("POST", MemberApi.FAMILY, body = json(FamilyCode(new))).status)
    }

    @Test
    fun someoneNewMovesInLater() = api {
        val first = code(made(family).second)
        val ben = come(first, names(first)[1].id).read<Session>()
        // Another name in the app does not make another person of the one in the file.
        ask("PUT", MemberApi.ME, ben.token, json(MyDetails("Benny", MemberKind.Vancouverite)))
        val (status, text) = made(listOf(family[1], Prepared("Eli", MemberKind.Vancouverite, "harbour")))
        assertEquals(0, status, text)
        assertEquals(listOf("Eli"), PIN.findAll(text).map { it.groupValues[1] }.toList())
        // The code in everyone's app goes on working.
        assertEquals(listOf("Ada", "Cleo", "Dora", "Eli"), names(first).map { it.name })
        val household = ask("GET", MemberApi.ME, ben.token).read<Account>().household.map { it.name }
        assertEquals(listOf("Cleo", "Eli"), household)
        assertEquals(1, made(listOf(Prepared("Fay", MemberKind.Alien, owner = true))).first)
    }

    @Test
    fun aCodeForAPhoneAlsoCountsAsComing() = api {
        val code = code(made(family).second)
        val ben = accounts.join(accounts.newDevice(accounts.named("Ben").single()).first, "x", Platform.Ios, "Phone")!!
        assertEquals(house, ben.home)
        assertEquals(listOf("Ada", "Cleo", "Dora"), names(code).map { it.name })
        accounts.caller(ben.token)
        // The home is handed over once.
        assertNull(accounts.join(accounts.newDevice(ben.account.me).first, "x", Platform.Ios, "Tablet")!!.home)
    }

    @Test
    fun copiesHoldNoAddressAndBadFilesAreRefused() = api {
        for (bad in listOf(family + family[0], family.map { it.copy(owner = true) }, listOf(Prepared(" ", MemberKind.Alien)), listOf(Prepared("Ben", MemberKind.Alien, home = house.copy(point = GeoPoint(52.5, 13.4))))))
            assertEquals(2, made(bad).first)
        assertEquals(2, run("people", "$folder/nothing.json").first)
        made(family)
        Backups(database, folder, clock).makeOne()
        assertTrue(files().any { "Example Street" in it })
        val copies = folder.resolve("backups").toFile().listFiles()!!
        assertTrue(copies.isNotEmpty() && copies.none { "Example Street" in it.readBytes().toString(Charsets.ISO_8859_1) })
        // Whoever never comes does not leave their address here for good.
        clock.now += 61.days
        Backups(database, folder, clock).makeOne()
        assertTrue(files().none { "Example Street" in it })
        // The example in the project can be read.
        val example = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.map { java.io.File(it, "deploy/people.example.json") }.first { it.isFile }
        assertEquals(0, run("people", example.path).first)
    }

    private companion object { val PIN = Regex("  (\\w+): ([0-9]{6})") }
}
