package tech.hookin.vancsplora.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import tech.hookin.vancsplora.theme.Cozy

/** True when there is room for a side rail and two columns. */
val LocalWide = staticCompositionLocalOf { false }

/** Centred, scrolling page. Content never grows past a comfortable reading width. */
@Composable
fun Page(content: LazyListScope.() -> Unit) {
    val list = rememberLazyListState()
    val pastHeader by remember { derivedStateOf { list.firstVisibleItemIndex > 0 } }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = list,
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(bottom = 40.dp),
            content = content,
        )
        // Once the illustration is gone, text must not run under the clock and battery icons.
        if (pastHeader) Spacer(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars).background(Cozy.colors.paper))
    }
}

/** One full-width block inside a [Page]. */
fun LazyListScope.block(top: Int = 0, key: Any? = null, content: @Composable ColumnScope.() -> Unit) = item(key) {
    Column(
        Modifier.widthIn(max = 1000.dp).fillMaxWidth().padding(horizontal = 20.dp).padding(top = top.dp),
        content = content,
    )
}

/** Cards in one column on phones and two on wide screens, with equal heights in a row. */
fun <T> LazyListScope.cardGrid(list: List<T>, wide: Boolean, card: @Composable (T, Modifier) -> Unit) {
    items(list.chunked(if (wide) 2 else 1)) { row ->
        Row(
            Modifier.widthIn(max = 1000.dp).fillMaxWidth().padding(horizontal = 20.dp).padding(top = 14.dp).height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            row.forEach { card(it, Modifier.weight(1f).fillMaxHeight()) }
            if (wide && row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

/**
 * The top of a section: a small eyebrow, a big title and one sentence. [art] is drawn above on phones and beside
 * on wide screens, usually a map. Without it the page opens with type alone.
 */
fun LazyListScope.pageHeader(
    title: String,
    intro: String,
    eyebrow: String? = null,
    art: (@Composable (Modifier) -> Unit)? = null,
) = item("header") {
    val words: @Composable (Modifier) -> Unit = { m ->
        Column(m) {
            eyebrow?.let { Eyebrow(it); Spacer(Modifier.height(6.dp)) }
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.displaySmall)
            Spacer(Modifier.height(8.dp))
            Text(intro, style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.inkSoft)
        }
    }
    if (LocalWide.current) {
        Row(
            Modifier.widthIn(max = 1000.dp).fillMaxWidth().padding(horizontal = 20.dp).padding(top = 32.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(32.dp),
        ) {
            words(Modifier.weight(1f))
            art?.invoke(Modifier.weight(1.1f).height(320.dp).clip(MaterialTheme.shapes.medium))
        }
    } else {
        Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars.takeIf { art == null } ?: WindowInsets(0))) {
            art?.invoke(Modifier.fillMaxWidth().height(260.dp))
            words(Modifier.padding(horizontal = 20.dp).padding(top = 22.dp))
        }
    }
}

/** Small mono label in ferry orange, such as "This weekend". Not a heading. */
@Composable
fun Eyebrow(text: String, color: Color = Cozy.colors.lanternText) = Text(text, style = Cozy.eyebrow, color = color)

/** A section title over a heavy rule, like a timetable heading, with an optional action at the right. */
@Composable
fun SectionTitle(text: String, action: (@Composable () -> Unit)? = null) = Column {
    Row(Modifier.fillMaxWidth().heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        action?.invoke()
    }
    Box(Modifier.fillMaxWidth().height(2.dp).background(Cozy.colors.ink))
}

/**
 * Something you can open or act on. No box: a thin rule on top and room to breathe, so lists read like a guide.
 * With [tint] it becomes a quiet filled block, for the one thing on a page that should stand out.
 */
@Composable
fun CozyCard(modifier: Modifier = Modifier, tint: Color? = null, content: @Composable ColumnScope.() -> Unit) {
    if (tint != null) {
        Column(modifier.clip(MaterialTheme.shapes.medium).background(tint).padding(18.dp), content = content)
    } else {
        Column(modifier) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(Cozy.colors.line))
            Column(Modifier.padding(top = 14.dp, bottom = 6.dp), content = content)
        }
    }
}

/**
 * One line of a timetable-like list: a mono figure at the left (distance, time), the name and a quiet second line,
 * and a short status at the right. Clickable when [onClick] is given.
 */
@Composable
fun DataRow(
    lead: String?,
    title: String,
    sub: String? = null,
    trail: String? = null,
    trailColor: Color = Cozy.colors.go,
    leadWidth: Int = 64,
    onClick: (() -> Unit)? = null,
) {
    val c = Cozy.colors
    Column(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (lead != null) Text(lead, Modifier.width(leadWidth.dp), style = Cozy.data, color = c.ink)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                sub?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.inkSoft) }
            }
            trail?.let {
                Spacer(Modifier.width(12.dp))
                Text(it, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = trailColor)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChipRow(content: @Composable () -> Unit) = FlowRow(horizontalArrangement = Arrangement.spacedBy(18.dp)) { content() }

/**
 * A filter, drawn as an underlined text tab rather than a pill. Set [single] when picking one clears the others.
 * The selected one is bold ink with an orange bar; the touch target is 48dp tall.
 */
@Composable
fun Chip(label: String, selected: Boolean, single: Boolean = false, onClick: () -> Unit) {
    val c = Cozy.colors
    val action =
        if (single) Modifier.selectable(selected, role = Role.RadioButton, onClick = onClick)
        else Modifier.toggleable(selected, role = Role.Checkbox, onValueChange = { onClick() })
    Column(Modifier.then(action).heightIn(min = 48.dp).width(IntrinsicSize.Max), verticalArrangement = Arrangement.Center) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal),
            color = if (selected) c.ink else c.inkSoft,
        )
        Spacer(Modifier.height(5.dp))
        // Selection is told by weight and the bar, not by colour alone.
        Box(Modifier.fillMaxWidth().height(3.dp).background(if (selected) c.lantern else Color.Transparent))
    }
}

/** Small fact, such as a trip tag. Mono, quiet, not interactive. */
@Composable
fun Tag(label: String) = Text(label, style = Cozy.data, color = Cozy.colors.inkSoft)

/** The one main action of a block: ink, square-ish, 48dp. */
@Composable
fun PrimaryButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) = Box(
    modifier.heightIn(min = 48.dp).clip(MaterialTheme.shapes.small).background(Cozy.colors.cedar)
        .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 18.dp),
    contentAlignment = Alignment.Center,
) { Text(label, style = MaterialTheme.typography.labelLarge, color = Cozy.colors.onCedar) }

/** A second action beside [PrimaryButton]. */
@Composable
fun SecondaryButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) = Box(
    modifier.heightIn(min = 48.dp).clip(MaterialTheme.shapes.small).border(2.dp, Cozy.colors.cedar, MaterialTheme.shapes.small)
        .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
    contentAlignment = Alignment.Center,
) { Text(label, style = MaterialTheme.typography.labelLarge, color = Cozy.colors.cedar) }

@Composable
fun TextAction(label: String, icon: ImageVector = CozyIcons.Arrow, onClick: () -> Unit) = Row(
    Modifier.clip(MaterialTheme.shapes.small).clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(end = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(6.dp),
) {
    Text(label, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelLarge, color = Cozy.colors.cedar)
    Icon(icon, null, Modifier.size(18.dp), tint = Cozy.colors.cedar)
}

/** Opens [url] in the browser. */
@Composable
fun LinkAction(label: String, url: String) {
    val handler = LocalUriHandler.current
    // Some devices have no browser, and some links are refused. Doing nothing beats crashing.
    TextAction(label, CozyIcons.External) {
        try {
            handler.openUri(url)
        } catch (_: Exception) {
        }
    }
}
