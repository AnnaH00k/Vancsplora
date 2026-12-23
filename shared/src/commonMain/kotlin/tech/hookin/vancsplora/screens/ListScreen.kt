package tech.hookin.vancsplora.screens

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.data.Members
import tech.hookin.vancsplora.data.Pinboard
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.*
import tech.hookin.vancsplora.ui.keepsKeyboard

/** One list of the household. The field stays where it is while the list scrolls, so several things go in one after the other. */
@Composable
internal fun ListScreen(members: Members, id: String, onBack: () -> Unit) {
    val board = members.board
    DisposableEffect(board) { board.watched = true; onDispose { board.watched = false } }
    LaunchedEffect(board) { board.sync() }
    val list = board.entries[id]?.takeIf { !it.gone }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars).imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        val column = Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 20.dp)
        Column(column) { BackAction(onBack) }
        if (list == null) Column(column) { Text(stringResource(Res.string.list_gone), style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.inkSoft) }
        else Lines(members, list, column, onBack)
    }
}

@Composable
private fun ColumnScope.Lines(members: Members, list: Entry, column: Modifier, onBack: () -> Unit) {
    val board = members.board
    val entries = board.entries
    val lines = remember(entries, list.id) { Checklists.lines(entries.values, list.id) }
    val (done, open) = lines.partition { it.done }
    val typed = rememberTextFieldState()
    val field = remember { FocusRequester() }
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val reduce = LocalReduceMotion.current
    var editing by remember { mutableStateOf<Entry?>(null) }
    var deleting by remember { mutableStateOf(false) }

    fun add() {
        if (board.add(list.id, typed.text.toString()) == null) return
        typed.clearText()
        field.requestFocus()
        // The new one is the last that is still open.
        scope.launch { (open.size + 1).let { if (reduce) scroll.scrollToItem(it) else scroll.animateScrollToItem(it) } }
    }

    // Adding one thing after the other leaves the keyboard open.
    Row(column.padding(bottom = 10.dp).keepsKeyboard(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextEntry(
            typed, stringResource(if (list.kind == ChecklistKind.Shopping) Res.string.list_add_shopping else Res.string.list_add_todo), MemberApi.MAX_ENTRY,
            Modifier.weight(1f).focusRequester(field), keyboard = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Next), onEnter = ::add,
        )
        PrimaryButton(stringResource(Res.string.list_add), onClick = ::add)
    }
    HorizontalDivider(color = Cozy.colors.line)
    Box(Modifier.weight(1f).consumeWindowInsets(WindowInsets.statusBars)) {
        fun LazyItemScope.moving() = if (reduce) Modifier else Modifier.animateItem()
        Page(scroll) {
            block(top = 18, key = "title") {
                Text(list.text, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
                BoardState(members)
                if (open.isEmpty()) Quiet(stringResource(if (done.isEmpty()) Res.string.list_empty else Res.string.list_all_done), Modifier.padding(top = 12.dp))
            }
            items(open, key = { it.id }) { line -> LineRow(members, line, moving().then(column)) { editing = line } }
            if (done.isNotEmpty()) block(top = 26, key = "done") {
                SectionTitle(stringResource(Res.string.list_done)) { TextAction(stringResource(Res.string.list_clear_done), CozyIcons.Clear) { board.clearDone(list.id) } }
            }
            items(done, key = { it.id }) { line -> LineRow(members, line, moving().then(column)) { editing = line } }
            block(top = 26, key = "list") {
                TextAction(stringResource(Res.string.list_rename), CozyIcons.Pen) { editing = list }
                TextAction(stringResource(Res.string.list_delete), CozyIcons.Clear) { deleting = true }
            }
        }
    }
    editing?.let { EditDialog(board, it) { editing = null } }
    if (deleting) PaperDialog(stringResource(Res.string.list_delete), { deleting = false }) {
        Text(stringResource(Res.string.list_delete_ask, list.text), style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.ink)
        Spacer(Modifier.height(16.dp))
        PrimaryButton(stringResource(Res.string.list_delete_yes), Modifier.fillMaxWidth()) { onBack(); board.remove(list.id) }
        TextAction(stringResource(Res.string.back), CozyIcons.Back) { deleting = false }
    }
}

/** A tap anywhere but on the pen ticks it. */
@Composable
private fun LineRow(members: Members, line: Entry, modifier: Modifier, onEdit: () -> Unit) = Column(modifier) {
    val c = Cozy.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).toggleable(line.done, role = Role.Checkbox) { members.board.tick(line.id, it) }.heightIn(min = 52.dp).padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.size(24.dp).border(1.5.dp, c.leather, MaterialTheme.shapes.small), contentAlignment = Alignment.Center) {
                if (line.done) Icon(CozyIcons.Check, null, Modifier.size(20.dp), tint = c.leather)
            }
            Column(Modifier.weight(1f)) {
                Text(line.text, style = MaterialTheme.typography.bodyLarge.copy(textDecoration = TextDecoration.LineThrough.takeIf { line.done }), color = if (line.done) c.inkSoft else c.ink)
                if (line.done) tickedBy(members, line.by)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.inkSoft) }
            }
        }
        IconButton(onEdit) { Icon(CozyIcons.Pen, stringResource(Res.string.list_edit, line.text), Modifier.size(20.dp), tint = c.inkSoft) }
    }
    HorizontalDivider(color = c.line)
}

/** Null when it was someone who has left since. */
@Composable
private fun tickedBy(members: Members, id: String?): String? {
    if (id != null && id == members.crew.account?.me?.id) return stringResource(Res.string.list_ticked_you)
    return members.others.firstOrNull { it.id == id }?.let { stringResource(Res.string.list_ticked_by, it.name) }
}

/** For a line, which can also be taken off here, and for the name of a list. */
@Composable
private fun EditDialog(board: Pinboard, entry: Entry, onDismiss: () -> Unit) {
    val text = rememberTextFieldState(entry.text)
    val line = entry.list != null
    val title = stringResource(if (line) Res.string.list_edit_title else Res.string.list_rename)
    val save = { board.rename(entry.id, text.text.toString()); onDismiss() }
    PaperDialog(title, onDismiss) {
        TextEntry(text, stringResource(if (line) Res.string.list_words else Res.string.board_name), max = MemberApi.MAX_ENTRY, keyboard = KeyboardOptions(KeyboardCapitalization.Sentences), onEnter = save)
        Spacer(Modifier.height(16.dp))
        PrimaryButton(stringResource(Res.string.crew_save), Modifier.fillMaxWidth(), save)
        if (line) TextAction(stringResource(Res.string.list_remove), CozyIcons.Clear) { board.remove(entry.id); onDismiss() }
        TextAction(stringResource(Res.string.back), CozyIcons.Back, onDismiss)
    }
}
