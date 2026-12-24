package tech.hookin.vancsplora.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** True when there is room for a side rail and two columns. */
val LocalWide = staticCompositionLocalOf { false }

/** Centred, scrolling page. Content never grows past a comfortable reading width. */
@Composable
fun Page(list: LazyListState = rememberLazyListState(), content: LazyListScope.() -> Unit) {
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
        if (pastHeader) Spacer(Modifier.fillMaxWidth().background(Cozy.colors.paper).windowInsetsPadding(WindowInsets.statusBars))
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

/** Small mono label in leather, such as "This weekend". Not a heading. */
@Composable
fun Eyebrow(text: String, color: Color = Cozy.colors.leather) = Text(text, style = Cozy.eyebrow, color = color)

/** A section title over a heavy rule, like a timetable heading, with an optional action at the right. */
@Composable
fun SectionTitle(text: String, action: (@Composable () -> Unit)? = null) = Column {
    Row(Modifier.fillMaxWidth().heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        action?.let { Spacer(Modifier.width(12.dp)); it() }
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

/** This width grown with the reader's text size, for columns that hold a figure. */
@Composable
fun Dp.withText(): Dp = this * LocalDensity.current.fontScale.coerceIn(1f, 1.6f)

/** A wax seal says the same as the words beside it: pressed full when open, half when closing soon, an empty ring when shut. */
enum class Seal { Open, Soon, Shut }

@Composable
fun SealMark(seal: Seal, modifier: Modifier = Modifier) {
    val c = Cozy.colors
    Canvas(modifier.size(12.dp)) {
        val r = size.minDimension / 2 - 1f * density
        // Wax never sets in a perfect circle.
        val wax = Path().apply {
            for (i in 0..24) {
                val a = i / 24f * 2 * PI.toFloat()
                val d = r * (1f + 0.07f * sin(a * 3) + 0.05f * sin(a * 5 + 1f))
                val p = Offset(center.x + cos(a) * d, center.y + sin(a) * d)
                if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
            }
            close()
        }
        when (seal) {
            Seal.Open -> drawPath(wax, c.leather)
            Seal.Soon -> clipRect(right = center.x) { drawPath(wax, c.leather) }
            Seal.Shut -> {}
        }
        drawPath(wax, c.leather, style = Stroke(1.5f * density))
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
    trailColor: Color = Cozy.colors.ink,
    seal: Seal? = null,
    leadWidth: Int = 64,
    /** What else can be done with it, at the very end. */
    end: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val c = Cozy.colors
    // With large text there is no room beside the name, and words would break in the middle.
    val below = !LocalWide.current && LocalDensity.current.fontScale > 1.25f
    val status: @Composable () -> Unit = {
        trail?.let {
            Row(verticalAlignment = Alignment.CenterVertically) {
                seal?.let { s -> SealMark(s); Spacer(Modifier.width(6.dp)) }
                Text(it, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = trailColor)
            }
        }
    }
    Column(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (lead != null) Text(lead, Modifier.width(leadWidth.dp.withText()), style = Cozy.data, color = c.ink)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                sub?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.inkSoft) }
                if (below) status()
            }
            if (!below && trail != null) { Spacer(Modifier.width(12.dp)); status() }
            end?.let { Spacer(Modifier.width(4.dp)); it() }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChipRow(content: @Composable () -> Unit) = FlowRow(horizontalArrangement = Arrangement.spacedBy(18.dp)) { content() }

/**
 * A filter, drawn as an underlined text tab rather than a pill. Set [single] when picking one clears the others.
 * The selected one is bold ink with a leather bar; the touch target is 48dp tall.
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
        Box(Modifier.fillMaxWidth().height(3.dp).background(if (selected) c.leather else Color.Transparent))
    }
}

/** Small fact, such as a trip tag. Mono, quiet, not interactive. */
@Composable
fun Tag(label: String) = Text(label, style = Cozy.data, color = Cozy.colors.inkSoft)

/** The one main action of a block: ink, square-ish, 48dp. */
@Composable
fun PrimaryButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) = Box(
    modifier.heightIn(min = 48.dp).clip(MaterialTheme.shapes.small).background(Cozy.colors.leather)
        .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 18.dp),
    contentAlignment = Alignment.Center,
) { Text(label, style = MaterialTheme.typography.labelLarge, color = Cozy.colors.onLeather) }

/** A second action beside [PrimaryButton]. */
@Composable
fun SecondaryButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) = Box(
    modifier.heightIn(min = 48.dp).clip(MaterialTheme.shapes.small).border(2.dp, Cozy.colors.leather, MaterialTheme.shapes.small)
        .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
    contentAlignment = Alignment.Center,
) { Text(label, style = MaterialTheme.typography.labelLarge, color = Cozy.colors.leather) }

@Composable
fun TextAction(label: String, icon: ImageVector = CozyIcons.Arrow, onClick: () -> Unit) = Row(
    Modifier.clip(MaterialTheme.shapes.small).clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(end = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(6.dp),
) {
    Text(label, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelLarge, color = Cozy.colors.leather)
    Icon(icon, null, Modifier.size(18.dp), tint = Cozy.colors.leather)
}

/** Opens [url] in the browser. */
@Composable
fun LinkAction(label: String, url: String) {
    val open = rememberBrowser()
    TextAction(label, CozyIcons.External) { open(url) }
}

/** Opens web addresses in the browser. Some devices have none, and some links are refused. Doing nothing beats crashing. */
@Composable
fun rememberBrowser(): (String) -> Unit {
    val handler = LocalUriHandler.current
    return remember(handler) {
        { url ->
            try {
                handler.openUri(url)
            } catch (_: Exception) {
            }
        }
    }
}

/** The same diamond as on the map of trips: hollow until saved, then filled. */
@Composable
internal fun SaveMark(saved: Boolean, modifier: Modifier = Modifier) {
    val c = Cozy.colors
    Canvas(modifier.size(14.dp)) {
        val r = size.minDimension / 2 - 1.5f * density
        val path = Path().apply {
            moveTo(center.x, center.y - r); lineTo(center.x + r, center.y); lineTo(center.x, center.y + r); lineTo(center.x - r, center.y); close()
        }
        if (saved) drawPath(path, c.ink)
        drawPath(path, c.ink, style = Stroke(1.8f * density))
    }
}

/**
 * Keeps something for later, wherever it is listed: a diamond with "Save" or "Saved" under it, so the state is never
 * colour alone. [small] leaves the word out where a line has no room for it.
 */
@Composable
internal fun SaveToggle(name: String, saved: Boolean, modifier: Modifier = Modifier, small: Boolean = false, onToggle: () -> Unit) {
    val spoken = stringResource(Res.string.trip_save_spoken, name)
    Column(
        modifier.clip(MaterialTheme.shapes.small).toggleable(saved, role = Role.Checkbox, onValueChange = { onToggle() })
            .semantics(mergeDescendants = true) { contentDescription = spoken }.heightIn(min = 48.dp).widthIn(min = 44.dp).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, if (small) Alignment.CenterVertically else Alignment.Top),
    ) {
        SaveMark(saved)
        if (!small) Text(
            stringResource(if (saved) Res.string.trip_saved else Res.string.trip_save),
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = if (saved) FontWeight.Bold else FontWeight.Medium),
            color = if (saved) Cozy.colors.ink else Cozy.colors.inkSoft,
        )
    }
}
