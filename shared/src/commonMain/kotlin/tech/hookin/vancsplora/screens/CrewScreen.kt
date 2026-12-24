package tech.hookin.vancsplora.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.AppConfig
import tech.hookin.vancsplora.VancouverTime
import tech.hookin.vancsplora.data.Bell
import tech.hookin.vancsplora.data.Members
import tech.hookin.vancsplora.data.Reply
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.model.Member
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.*

internal val MemberKind.label: StringResource
    get() = when (this) {
        MemberKind.Vancouverite -> Res.string.kind_vancouverite
        MemberKind.Alien -> Res.string.kind_alien
    }

/** Why something did not work, in words. The server's own come first: it knows more. */
@Composable
internal fun wordsFor(no: Reply.No, refused: StringResource = Res.string.no_refused): String = when (no) {
    Reply.Offline -> stringResource(Res.string.no_offline)
    Reply.SignedOut -> stringResource(Res.string.no_signed_out)
    is Reply.Refused -> no.message ?: stringResource(refused)
    Reply.TooMany -> stringResource(Res.string.no_too_many)
    Reply.NoVault -> stringResource(Res.string.no_vault)
    Reply.NotFromHere -> stringResource(Res.string.where_elsewhere)
    Reply.NoLeave -> stringResource(Res.string.where_no_leave)
}

/** Read out when it appears. */
@Composable
internal fun Notice(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium, color = Cozy.colors.leather)

@Composable
internal fun Quiet(text: String, modifier: Modifier = Modifier) = Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = Cozy.colors.inkSoft)

@Composable
internal fun Heading(text: String) = Text(text, Modifier.padding(top = 18.dp).semantics { heading() }, style = MaterialTheme.typography.labelLarge, color = Cozy.colors.inkSoft)

/** One question to the server at a time, and what came of it. */
internal class Asking(val busy: Boolean, val no: Reply.No?, val start: (suspend () -> Reply<*>) -> Unit)

@Composable
internal fun rememberAsking(onDone: () -> Unit = {}): Asking {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var no by remember { mutableStateOf<Reply.No?>(null) }
    val done by rememberUpdatedState(onDone)
    return Asking(busy, no) { ask ->
        if (!busy) {
            busy = true
            no = null
            scope.launch {
                try { no = ask() as? Reply.No } finally { busy = false }
                if (no == null) done()
            }
        }
    }
}

/** The phones, and everything someone can do with their account. Who else is in the crew has a tab of its own. */
@Composable
internal fun ColumnScope.AccountSection(members: Members, onCrew: () -> Unit) {
    val crew = members.crew
    SectionTitle(stringResource(Res.string.account_title))
    if (!crew.joined) {
        Spacer(Modifier.height(12.dp))
        if (crew.thrownOut) { Notice(stringResource(Res.string.crew_thrown_out)); Spacer(Modifier.height(10.dp)) }
        Text(stringResource(Res.string.account_none), style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.inkSoft)
        TextAction(stringResource(Res.string.account_to_crew), onClick = onCrew)
        return
    }
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    val account = crew.account
    if (account == null) Quiet(stringResource(Res.string.crew_loading), Modifier.padding(top = 12.dp))
    else {
        DataRow(null, account.me.name, stringResource(account.me.kind.label), stringResource(Res.string.crew_change)) { sheet = Sheet.Me }
        val shows = when {
            account.page.figures && account.page.saved -> Res.string.page_all
            account.page.figures -> Res.string.page_figures
            account.page.saved -> Res.string.page_saved
            else -> Res.string.page_nothing
        }
        DataRow(null, stringResource(Res.string.page_title), stringResource(shows), stringResource(Res.string.crew_change)) { sheet = Sheet.Page }
        Heading(stringResource(Res.string.crew_devices))
        InStep(members)
        account.devices.sortedByDescending { it.current }.forEach { device ->
            val seen = device.seen?.let { VancouverTime.now(it).date }
            DataRow(
                null, device.name,
                if (device.current) stringResource(Res.string.crew_device_this) else seen?.let { stringResource(Res.string.crew_device_seen, dayWords(it)) },
                stringResource(Res.string.crew_sign_out),
            ) { sheet = Sheet.SignOut(device) }
        }
    }
    val download = rememberAsking()
    TextAction(stringResource(if (download.busy) Res.string.crew_busy else Res.string.crew_download), CozyIcons.Down) {
        download.start { crew.export().also { if (it is Reply.Yes) members.phone.save("vancsplora.json", it.value) } }
    }
    download.no?.let { Notice(wordsFor(it)) }
    // Someone whose account cannot be shown must still be able to leave.
    if (account == null) TextAction(stringResource(Res.string.crew_sign_out), CozyIcons.Clear) { sheet = Sheet.SignOut(null) }
    TextAction(stringResource(Res.string.crew_delete), CozyIcons.Clear) { sheet = Sheet.Delete }

    val close = { sheet = null }
    when (val open = sheet) {
        null -> {}
        Sheet.Me -> account?.let { MeDialog(members, it, close) }
        Sheet.Page -> account?.let { PageDialog(members, it, close) }
        is Sheet.SignOut -> {
            val device = open.device?.takeIf { !it.current }
            val words = if (device == null) stringResource(Res.string.crew_sign_out_ask) else stringResource(Res.string.crew_sign_out_other, device.name)
            SureDialog(stringResource(Res.string.crew_sign_out), listOf(words), stringResource(Res.string.crew_sign_out), close) { if (device == null) crew.signOut() else crew.signOut(device) }
        }
        Sheet.Delete -> SureDialog(
            stringResource(Res.string.crew_delete), listOf(stringResource(Res.string.crew_delete_ask), stringResource(Res.string.crew_delete_stays)),
            stringResource(Res.string.crew_delete_yes), close,
        ) { crew.deleteAccount() }
    }
}

private sealed interface Sheet {
    data object Me : Sheet
    data object Page : Sheet
    data object Delete : Sheet
    /** Null for this phone. */
    class SignOut(val device: Device?) : Sheet
}

/** Whether the phones have the same things. */
@Composable
private fun InStep(members: Members) {
    val keeper = members.keeper
    val trouble = keeper.trouble
    if (keeper.waiting > 0) Quiet(pluralStringResource(Res.plurals.crew_step_waiting, keeper.waiting, keeper.waiting), Modifier.padding(top = 8.dp))
    if (keeper.onlyHere > 0) Quiet(pluralStringResource(Res.plurals.crew_step_only_here, keeper.onlyHere, keeper.onlyHere), Modifier.padding(top = 8.dp))
    if (trouble != null) Quiet(wordsFor(trouble), Modifier.padding(vertical = 8.dp))
    else if (keeper.waiting == 0 && keeper.onlyHere == 0 && keeper.last != null) Quiet(stringResource(Res.string.crew_step_done), Modifier.padding(vertical = 8.dp))
}

/** Asks once more before something that cannot be undone with a tap. */
@Composable
internal fun SureDialog(title: String, words: List<String>, yes: String, onDismiss: () -> Unit, onYes: suspend () -> Reply<*>) {
    val asked = rememberAsking(onDismiss)
    PaperDialog(title, onDismiss) {
        words.forEach { Text(it, Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.ink) }
        asked.no?.let { Notice(wordsFor(it), Modifier.padding(bottom = 12.dp)) }
        PrimaryButton(if (asked.busy) stringResource(Res.string.crew_busy) else yes, Modifier.fillMaxWidth()) { asked.start(onYes) }
        TextAction(stringResource(Res.string.back), CozyIcons.Back, onDismiss)
    }
}

@Composable
private fun MeDialog(members: Members, account: Account, onDismiss: () -> Unit) {
    val name = rememberTextFieldState(account.me.name)
    var kind by remember { mutableStateOf(account.me.kind) }
    val saving = rememberAsking(onDismiss)
    PaperDialog(stringResource(Res.string.profile_me), onDismiss) {
        Label(stringResource(Res.string.crew_change_name))
        TextEntry(name, stringResource(Res.string.crew_change_name), max = MemberApi.MAX_NAME)
        Label(stringResource(Res.string.profile_kind))
        Column(Modifier.selectableGroup()) { MemberKind.entries.forEach { Chip(stringResource(it.label), it == kind, single = true) { kind = it } } }
        saving.no?.let { Notice(wordsFor(it), Modifier.padding(top = 8.dp)) }
        Spacer(Modifier.height(16.dp))
        PrimaryButton(stringResource(if (saving.busy) Res.string.crew_busy else Res.string.crew_save), Modifier.fillMaxWidth()) {
            val text = name.text.toString().trim()
            if (text.isNotEmpty()) saving.start { members.crew.change(MyDetails(text, kind, account.start.takeIf { members.saved.wishes.isNotEmpty() })) }
        }
        TextAction(stringResource(Res.string.back), CozyIcons.Back, onDismiss)
    }
}

/** For the owner: a code for one person. It is shown this one time, because the server does not keep it. */
@Composable
internal fun InviteDialog(members: Members, onDismiss: () -> Unit) {
    var kind by remember { mutableStateOf(MemberKind.Vancouverite) }
    var household by remember { mutableStateOf(false) }
    var invite by remember { mutableStateOf<Invite?>(null) }
    var copied by remember { mutableStateOf(false) }
    val making = rememberAsking()
    PaperDialog(stringResource(Res.string.invite_someone), onDismiss) {
        val made = invite
        if (made == null) {
            Quiet(stringResource(Res.string.invite_who))
            Column(Modifier.selectableGroup()) { MemberKind.entries.forEach { Chip(stringResource(it.label), it == kind, single = true) { kind = it } } }
            TickRow(stringResource(Res.string.invite_lives_here), household) { household = !household }
            making.no?.let { Notice(wordsFor(it), Modifier.padding(vertical = 8.dp)) }
            Spacer(Modifier.height(12.dp))
            PrimaryButton(stringResource(if (making.busy) Res.string.crew_busy else Res.string.invite_make), Modifier.fillMaxWidth()) {
                making.start { members.crew.invite(kind, household).also { if (it is Reply.Yes) invite = it.value } }
            }
        } else {
            val link = AppConfig.invitation(made.code)
            val message = stringResource(Res.string.invite_message, link)
            Quiet(stringResource(Res.string.invite_code))
            SelectionContainer {
                Column {
                    Text(InviteCode.show(made.code), Modifier.padding(vertical = 6.dp), style = Cozy.data.copy(fontSize = MaterialTheme.typography.bodyLarge.fontSize, lineHeight = MaterialTheme.typography.bodyLarge.lineHeight), color = Cozy.colors.ink)
                    Text(link, style = Cozy.data, color = Cozy.colors.inkSoft)
                }
            }
            Quiet(stringResource(Res.string.invite_expires, dayWords(VancouverTime.now(made.expires).date)), Modifier.padding(vertical = 10.dp))
            PrimaryButton(stringResource(Res.string.invite_share), Modifier.fillMaxWidth()) { members.phone.share(message) }
            TextAction(stringResource(if (copied) Res.string.invite_copied else Res.string.invite_copy), if (copied) CozyIcons.Check else CozyIcons.Arrow) { members.phone.copy(link); copied = true }
        }
        TextAction(stringResource(Res.string.back), CozyIcons.Back, onDismiss)
    }
}

/** The page an invitation leads to. [code] fills the field, and nothing happens until someone presses Join. */
@Composable
internal fun JoinScreen(members: Members, code: String, onBack: () -> Unit, onCrew: () -> Unit, onJoined: () -> Unit) {
    val typed = rememberTextFieldState(code.takeIf { it.isNotEmpty() }?.let(InviteCode::show).orEmpty())
    val name = rememberTextFieldState()
    var unclear by remember { mutableStateOf(false) }
    var nameless by remember { mutableStateOf(false) }
    val crew = members.crew
    // The code can also be that of a family. Then there are names to choose from, and nothing to type.
    var family by remember { mutableStateOf<Pair<String, List<Member>>?>(null) }
    suspend fun look(read: String) { (crew.family(read) as? Reply.Yes)?.value?.takeIf { it.isNotEmpty() }?.let { family = read to it } }
    // Whoever took the tour before this build came, or skipped it, finds the names here.
    LaunchedEffect(code) { if (!crew.joined) (InviteCode.read(code) ?: members.phone.family)?.let { look(it) } }
    val joining = rememberAsking { if (crew.joined) onJoined() }
    // The keyboard must not cover the button.
    Box(Modifier.imePadding()) { Page {
        block(key = "join") {
            Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
            BackAction(onBack)
            Spacer(Modifier.height(8.dp))
            Eyebrow(stringResource(Res.string.join_eyebrow))
            Spacer(Modifier.height(6.dp))
            Text(stringResource(Res.string.join_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.displaySmall)
            Spacer(Modifier.height(8.dp))
            if (members.crew.joined && !joining.busy) {
                Text(stringResource(Res.string.join_already), style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.inkSoft)
                TextAction(stringResource(Res.string.join_back), onClick = onCrew)
                return@block
            }
            family?.let { (read, people) ->
                Column(Modifier.widthIn(max = 560.dp)) {
                    Text(stringResource(Res.string.intro_who_title), style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(Res.string.intro_who_body), style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.inkSoft)
                    Spacer(Modifier.height(14.dp))
                    WhoChoice(members, read, people, { family = (read to it).takeIf { it.second.isNotEmpty() } }, onJoined, onOther = { family = null })
                }
                return@block
            }
            Column(Modifier.widthIn(max = 560.dp)) {
                Text(stringResource(Res.string.join_body), style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.inkSoft)
                Label(stringResource(Res.string.join_code))
                // Long enough for a whole link.
                TextEntry(typed, stringResource(Res.string.join_code), max = 200, keyboard = KeyboardOptions(KeyboardCapitalization.Characters, autoCorrectEnabled = false))
                if (unclear) Notice(stringResource(Res.string.join_code_wrong), Modifier.padding(top = 6.dp))
                Label(stringResource(Res.string.join_name))
                TextEntry(name, stringResource(Res.string.join_name), max = MemberApi.MAX_NAME, keyboard = KeyboardOptions(KeyboardCapitalization.Words))
                if (nameless) Notice(stringResource(Res.string.join_name_missing), Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(16.dp))
                Quiet(stringResource(Res.string.join_stores))
                LinkAction(stringResource(Res.string.privacy), AppConfig.privacyUrl)
                joining.no?.let { Notice(wordsFor(it, refused = Res.string.join_failed), Modifier.padding(vertical = 8.dp)) }
                Spacer(Modifier.height(8.dp))
                PrimaryButton(stringResource(if (joining.busy) Res.string.crew_busy else Res.string.join_go), Modifier.fillMaxWidth()) {
                    val read = InviteCode.read(typed.text.toString())
                    unclear = read == null
                    val who = name.text.toString().trim()
                    nameless = who.isEmpty()
                    if (read != null && who.isNotEmpty()) joining.start {
                        crew.join(read, who, members.phone.platform, members.phone.device) { if (members.saved.home == null) members.saved.chooseHome(it) }.let { reply ->
                            if (reply is Reply.Refused) look(read)
                            if (reply is Reply.Refused && family != null) Reply.Yes(Unit) else reply
                        }
                    }
                }
            }
        }
    } }
}

@Composable
private fun Label(text: String) = Text(text, Modifier.padding(top = 18.dp, bottom = 4.dp), style = MaterialTheme.typography.labelLarge, color = Cozy.colors.inkSoft)

// ---- Notifications ----

/** Our own question before the system's, with the reason. */
@Composable
internal fun BellQuestion(members: Members) {
    val bell = members.bell
    // It has to outlive the question: the system asks its own only after ours is gone.
    val scope = rememberCoroutineScope()
    if (!bell.asking) return
    PaperDialog(stringResource(Res.string.bell_ask_title), bell::later) {
        Text(stringResource(Res.string.bell_ask), style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.ink)
        Spacer(Modifier.height(18.dp))
        PrimaryButton(stringResource(Res.string.bell_yes), Modifier.fillMaxWidth()) { scope.launch { bell.turnOn() } }
        Spacer(Modifier.height(8.dp))
        SecondaryButton(stringResource(Res.string.bell_no), Modifier.fillMaxWidth()) { scope.launch { bell.turnOff() } }
    }
}

@Composable
internal fun BellRow(members: Members) {
    val bell = members.bell
    if (!members.crew.joined) return
    val scope = rememberCoroutineScope()
    val title = stringResource(Res.string.bell_title)
    if (!bell.possible) return DataRow(null, title, stringResource(Res.string.bell_impossible))
    when (bell.state) {
        Bell.State.Off -> DataRow(null, title, stringResource(Res.string.bell_off), stringResource(Res.string.bell_turn_on)) { scope.launch { bell.turnOn() } }
        Bell.State.On -> DataRow(null, title, stringResource(Res.string.bell_on), stringResource(Res.string.bell_turn_off)) { scope.launch { bell.turnOff() } }
        Bell.State.Blocked -> DataRow(null, title, stringResource(Res.string.bell_blocked), stringResource(Res.string.bell_settings)) { members.phone.openNotificationSettings() }
    }
}

// ---- The tech alien ----

private val RequestStatus.label: StringResource
    get() = when (this) {
        RequestStatus.Received -> Res.string.request_received
        RequestStatus.Approved -> Res.string.request_approved
        RequestStatus.Building -> Res.string.request_building
        RequestStatus.Ready -> Res.string.request_ready
        RequestStatus.Declined -> Res.string.request_declined
    }

/** Where the crew asks for new features, and sees what becomes of them. */
@Composable
internal fun AlienScreen(members: Members, onBack: () -> Unit, onJoin: () -> Unit) {
    val crew = members.crew
    val text = rememberTextFieldState()
    var sent by remember { mutableStateOf(false) }
    val sending = rememberAsking { text.clearText(); sent = true; members.bell.offer() }
    val loading = rememberAsking()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Also on coming back, perhaps because a notification said that something changed.
    LaunchedEffect(crew.session, lifecycle) { if (crew.joined) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { loading.start { crew.loadRequests() } } }
    val requests = crew.requests
    val owner = crew.account?.owner == true
    // The keyboard must not cover the button.
    Box(Modifier.imePadding()) { Page {
        block(key = "alien") {
            Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
            BackAction(onBack)
            Spacer(Modifier.height(8.dp))
            Text(stringResource(Res.string.alien_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.displaySmall)
            Spacer(Modifier.height(8.dp))
            Text(stringResource(Res.string.alien_body), Modifier.widthIn(max = 640.dp), style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.inkSoft)
            Spacer(Modifier.height(18.dp))
            if (!crew.joined) {
                Text(stringResource(Res.string.alien_needs_account), style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(14.dp))
                PrimaryButton(stringResource(Res.string.crew_join), onClick = onJoin)
                return@block
            }
            Column(Modifier.widthIn(max = 560.dp)) {
                TextEntry(text, stringResource(Res.string.alien_hint), max = MemberApi.MAX_REQUEST, lines = 4, keyboard = KeyboardOptions(KeyboardCapitalization.Sentences))
                sending.no?.let { Notice(wordsFor(it), Modifier.padding(top = 8.dp)) }
                if (sent && text.text.isEmpty()) Notice(stringResource(Res.string.alien_sent), Modifier.padding(top = 8.dp))
                Spacer(Modifier.height(12.dp))
                PrimaryButton(stringResource(if (sending.busy) Res.string.crew_busy else Res.string.alien_send)) {
                    val wanted = text.text.toString()
                    if (wanted.isNotBlank()) sending.start { crew.request(wanted) }
                }
            }
        }
        if (crew.joined) block(top = 32, key = "requests") {
            SectionTitle(stringResource(if (owner) Res.string.alien_everyones else Res.string.alien_yours))
            loading.no?.let { Notice(wordsFor(it), Modifier.padding(top = 12.dp)) }
            if (requests?.isEmpty() == true) Quiet(stringResource(Res.string.alien_none), Modifier.padding(top = 12.dp))
            requests?.forEach { key(it.id) { RequestRow(members, it, owner) } }
        }
    } }
}

@Composable
private fun RequestRow(members: Members, request: FeatureRequest, owner: Boolean) {
    val deciding = rememberAsking()
    val day = dayWords(VancouverTime.now(request.at).date)
    val status = stringResource(request.status.label)
    DataRow(null, request.text, if (owner) stringResource(Res.string.alien_by, status, request.by.name, day) else stringResource(Res.string.alien_on, status, day))
    if (owner && request.status == RequestStatus.Received) ChipRow {
        TextAction(stringResource(Res.string.alien_approve), CozyIcons.Check) { deciding.start { members.crew.decide(request.id, RequestStatus.Approved) } }
        TextAction(stringResource(Res.string.alien_decline), CozyIcons.Clear) { deciding.start { members.crew.decide(request.id, RequestStatus.Declined) } }
    }
    deciding.no?.let { Notice(wordsFor(it)) }
}
