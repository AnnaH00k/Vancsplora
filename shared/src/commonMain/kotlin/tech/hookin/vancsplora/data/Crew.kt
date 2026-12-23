package tech.hookin.vancsplora.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.russhwolf.settings.Settings
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import kotlin.coroutines.cancellation.CancellationException
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import tech.hookin.vancsplora.AppConfig
import tech.hookin.vancsplora.model.*

/** What came of asking the server for something only members can do. Nothing is ever thrown at the screens. */
sealed interface Reply<out T> {
    class Yes<T>(val value: T) : Reply<T>
    sealed interface No : Reply<Nothing>
    /** Nobody answered, or not in a way that makes sense. */
    data object Offline : No
    /** This phone has no account, or not any more. */
    data object SignedOut : No
    /** [message] is the server's own, if it gave one. */
    data class Refused(val message: String?) : No
    data object TooMany : No
    /** This phone cannot keep a token safely, so it did not even try to join. */
    data object NoVault : No
}

/**
 * What members can do ([MemberApi]). The token goes into the Authorization header of requests to our server and
 * nowhere else: not into an address, a message or a log, and it never follows a redirect.
 */
class Crew(
    http: HttpClient = HttpClient { install(HttpTimeout) { requestTimeoutMillis = 20_000; connectTimeoutMillis = 6_000 } },
    private val settings: Settings = Settings(),
    private val vault: Vault = deviceVault(),
    private val base: String = AppConfig.apiUrl,
) {
    private val http = http.config { followRedirects = false }
    private var token: String? = null
    /** True while the phone keeps the token from us. Then this is a member without a connection, not someone who signed out. */
    private var locked = false
    /** Counts what changed in [requests] on this phone. */
    private var changes = 0

    /** Names this time of being joined, so that nothing left over from an earlier account is mistaken for this one's. */
    var session by mutableStateOf<String?>(null); private set
    val joined: Boolean get() = session != null
    /** As the server last described it. It is there offline too. */
    var account by mutableStateOf<Account?>(null); private set
    /** True after the server signed this phone out, until someone joins again. */
    var thrownOut by mutableStateOf(settings.getBoolean(OUT, false)); private set
    /** Null until they have been asked for. */
    var requests by mutableStateOf<List<FeatureRequest>?>(null); private set

    init {
        // The Keychain of an iPhone outlives the app. Someone who installs it anew has not signed in.
        if (!settings.getBoolean(KNOWN, false)) { vault.clear(); keep { settings.putBoolean(KNOWN, true) } }
        load()
    }

    private fun load() {
        val found = try {
            vault.read()?.takeIf { it.isNotBlank() }.also { locked = false }
        } catch (_: VaultLocked) {
            locked = true
            null
        }
        if (found == null && !locked) return forget()
        token = found
        account = settings.getStringOrNull(ACCOUNT)?.let { decode(Account.serializer(), it) }
        session = settings.getStringOrNull(SESSION) ?: newSession()
    }

    /** [code] as [InviteCode.read] gives it. Someone who leaves the page meanwhile has joined all the same: the code works only once. */
    suspend fun join(code: String, name: String, platform: Platform, device: String): Reply<Account> = withContext(NonCancellable) {
        if (token == null) load()
        account?.takeIf { joined }?.let { return@withContext Reply.Yes(it) }
        // Better to find out now than after the code is used up.
        val safe = vault.write(PROBE) && try { vault.read() == PROBE } catch (_: VaultLocked) { false }
        vault.clear()
        if (!safe) return@withContext Reply.NoVault
        val body = JoinRequest(code, name.trim().take(MemberApi.MAX_NAME), platform, device.take(MemberApi.MAX_NAME))
        when (val reply = ask(HttpMethod.Post, MemberApi.JOIN, Api.json.encodeToString(JoinRequest.serializer(), body)) { decode(Session.serializer(), it)?.takeIf { it.token.isNotBlank() } }) {
            is Reply.Yes -> {
                token = reply.value.token
                locked = false
                vault.write(reply.value.token)
                thrownOut = false
                settings.remove(OUT)
                learn(reply.value.account)
                session = newSession()
                Reply.Yes(reply.value.account)
            }
            is Reply.No -> reply
        }
    }

    suspend fun refresh(): Reply<Account> = ask(HttpMethod.Get, MemberApi.ME) { decode(Account.serializer(), it) }.also(::learnFrom)

    suspend fun change(details: MyDetails): Reply<Account> =
        ask(HttpMethod.Put, MemberApi.ME, Api.json.encodeToString(MyDetails.serializer(), details.copy(name = details.name.trim().take(MemberApi.MAX_NAME)))) { decode(Account.serializer(), it) }.also(::learnFrom)

    /** Everything about the member is gone from the server afterwards. What is saved on this phone stays. */
    suspend fun deleteAccount(): Reply<Unit> = order(HttpMethod.Delete, MemberApi.ME).also { if (it is Reply.Yes) forget() }

    suspend fun signOut(): Reply<Unit> {
        if (locked) load()
        // Without the token the server cannot be told. Better that than an account nobody can get out of.
        if (locked) { forget(); return Reply.Yes(Unit) }
        val here = current() ?: when (val now = refresh()) {
            is Reply.Yes -> current() ?: return Reply.Refused(null)
            Reply.SignedOut -> return Reply.Yes(Unit)
            is Reply.No -> return now
        }
        return when (val reply = order(HttpMethod.Delete, "${MemberApi.DEVICES}/${here.encodeURLPathPart()}")) {
            is Reply.Yes, Reply.SignedOut -> { forget(); Reply.Yes(Unit) }
            else -> reply
        }
    }

    private fun current(): String? = account?.devices?.firstOrNull { it.current }?.id

    /** Signs out another phone of the same member. */
    suspend fun signOut(device: Device): Reply<Unit> =
        order(HttpMethod.Delete, "${MemberApi.DEVICES}/${device.id.encodeURLPathPart()}").also { if (it is Reply.Yes) refresh() }

    suspend fun invite(kind: MemberKind, household: Boolean): Reply<Invite> =
        ask(HttpMethod.Post, MemberApi.INVITES, Api.json.encodeToString(InviteRequest.serializer(), InviteRequest(kind, household))) { decode(Invite.serializer(), it) }

    /** As text to read and keep. Nothing is left out, not even what this version does not know. */
    suspend fun export(): Reply<String> = ask(HttpMethod.Get, MemberApi.EXPORT) { text ->
        try { READABLE.encodeToString(JsonElement.serializer(), Api.json.parseToJsonElement(text).jsonObject) } catch (_: Exception) { null }
    }

    suspend fun tellAddress(target: PushTarget): Reply<Unit> = order(HttpMethod.Put, MemberApi.PUSH, Api.json.encodeToString(PushTarget.serializer(), target))
    suspend fun forgetAddress(): Reply<Unit> = order(HttpMethod.Delete, MemberApi.PUSH)

    suspend fun sync(request: SyncRequest): Reply<SyncAnswer> = ask(HttpMethod.Post, MemberApi.SYNC, Api.json.encodeToString(SyncRequest.serializer(), request), read = ::readAnswer)

    /** Item by item: a kind of thing that only newer versions know must not keep the others from arriving. */
    private fun readAnswer(text: String): SyncAnswer? = try {
        val answer = Api.json.parseToJsonElement(text).jsonObject
        SyncAnswer(
            answer.getValue("at").jsonPrimitive.long,
            answer.getValue("items").jsonArray.mapNotNull { try { Api.json.decodeFromJsonElement(Kept.serializer(), it) } catch (_: Exception) { null } },
            answer["more"]?.jsonPrimitive?.content == "true",
            answer["refused"]?.jsonArray.orEmpty().mapNotNull { try { Api.json.decodeFromJsonElement(KeptKey.serializer(), it) } catch (_: Exception) { null } },
        )
    } catch (_: Exception) {
        null
    }

    suspend fun loadRequests(): Reply<List<FeatureRequest>> {
        while (true) {
            val before = changes
            val reply = ask(HttpMethod.Get, MemberApi.REQUESTS) { decode(ListSerializer(FeatureRequest.serializer()), it) }
            // Something was sent or decided meanwhile, and this list may be from before that.
            if (reply is Reply.Yes && changes != before) continue
            if (reply is Reply.Yes) requests = reply.value
            return reply
        }
    }

    suspend fun request(text: String): Reply<FeatureRequest> {
        val body = Api.json.encodeToString(NewFeatureRequest.serializer(), NewFeatureRequest(text.trim().take(MemberApi.MAX_REQUEST)))
        return ask(HttpMethod.Post, MemberApi.REQUESTS, body) { decode(FeatureRequest.serializer(), it) }
            .also { if (it is Reply.Yes) { changes++; requests = listOf(it.value) + requests.orEmpty().filter { old -> old.id != it.value.id } } }
    }

    suspend fun decide(id: String, status: RequestStatus): Reply<FeatureRequest> =
        ask(HttpMethod.Put, "${MemberApi.REQUESTS}/${id.encodeURLPathPart()}", Api.json.encodeToString(FeatureDecision.serializer(), FeatureDecision(status))) { decode(FeatureRequest.serializer(), it) }
            .also { if (it is Reply.Yes) { changes++; requests = requests?.map { old -> if (old.id == it.value.id) it.value else old } } }

    /** For what the server answers with nothing but "done". Only its 204 counts, so no other page can claim that something was deleted. */
    private suspend fun order(method: HttpMethod, path: String, body: String? = null): Reply<Unit> = ask(method, path, body, done = true) { Unit }

    private suspend fun <T> ask(method: HttpMethod, path: String, body: String? = null, done: Boolean = false, read: (String) -> T?): Reply<T> {
        if (locked) load()
        val mine = token
        if (mine == null && path != MemberApi.JOIN) return if (locked) Reply.Offline else Reply.SignedOut
        return try {
            val response = http.request(base + path) {
                this.method = method
                // Some phones keep answers on disk unless they are asked not to.
                header(HttpHeaders.CacheControl, "no-store")
                mine?.let { header(HttpHeaders.Authorization, "Bearer $it") }
                body?.let { setBody(TextContent(it, ContentType.Application.Json)) }
            }
            val status = response.status
            when {
                status == HttpStatusCode.Unauthorized && mine != null -> {
                    // Someone may have joined again while this was on its way.
                    if (token == mine) { forget(); thrownOut = true; keep { settings.putBoolean(OUT, true) } }
                    Reply.SignedOut
                }
                status == HttpStatusCode.TooManyRequests -> Reply.TooMany
                done && status != HttpStatusCode.NoContent && status.isSuccess() -> Reply.Offline
                status.isSuccess() -> read(response.bodyAsText())?.let { Reply.Yes(it) } ?: Reply.Offline
                status.value in 400..499 -> Reply.Refused(decode(ApiError.serializer(), response.bodyAsText())?.message?.trim()?.take(200)?.takeIf { it.isNotEmpty() && (mine == null || mine !in it) })
                else -> Reply.Offline
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            Reply.Offline
        }
    }

    private fun learnFrom(reply: Reply<Account>) { if (reply is Reply.Yes && token != null) learn(reply.value) }

    private fun learn(value: Account) {
        account = value
        keep { settings.putString(ACCOUNT, Api.json.encodeToString(Account.serializer(), value)) }
    }

    private fun newSession(): String = @OptIn(ExperimentalUuidApi::class) Uuid.random().toString().also { keep { settings.putString(SESSION, it) } }

    /** Only the account. Trips, plans, places and the logbook are none of its business. */
    private fun forget() {
        token = null
        locked = false
        vault.clear()
        account = null
        session = null
        requests = null
        settings.remove(ACCOUNT)
        settings.remove(SESSION)
    }

    /** A full storage must not stop anyone. Then it is only known until the app closes. */
    private fun keep(write: () -> Unit) = try { write() } catch (_: Throwable) { }

    private fun <T> decode(type: KSerializer<T>, text: String): T? = runCatching { Api.json.decodeFromString(type, text) }.getOrNull()

    private companion object {
        const val ACCOUNT = "crew.account"
        const val SESSION = "crew.session"
        const val OUT = "crew.out"
        const val KNOWN = "crew.known"
        const val PROBE = "probe"
        val READABLE = Json { prettyPrint = true }
    }
}
