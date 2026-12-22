package tech.hookin.vancsplora.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDate
import kotlinx.datetime.number
import org.jetbrains.compose.resources.stringArrayResource
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.data.Bundled
import tech.hookin.vancsplora.data.searchStreaming
import tech.hookin.vancsplora.model.StreamingService
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.*

/** "Streaming in Canada": which service carries the show you want, what it costs and how to sign up. Under Events. */
@Composable
fun StreamingScreen(onBack: () -> Unit) {
    val streaming = Bundled.streaming.current()
    val search = rememberTextFieldState()
    val found = searchStreaming(streaming.orEmpty(), search.text.toString())
    Page {
        block(key = "top") {
            Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
            Spacer(Modifier.height(if (LocalWide.current) 24.dp else 8.dp))
            BackLink(stringResource(Res.string.stream_back), onBack)
            Spacer(Modifier.height(8.dp))
            Eyebrow(stringResource(Res.string.stream_eyebrow).uppercase())
            Spacer(Modifier.height(6.dp))
            Text(stringResource(Res.string.stream_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.displaySmall)
            Spacer(Modifier.height(8.dp))
            Text(stringResource(Res.string.stream_intro), style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.inkSoft)
            Spacer(Modifier.height(18.dp))
            SearchField(search, stringResource(Res.string.stream_search))
            Spacer(Modifier.height(8.dp))
            Text(stringResource(Res.string.stream_note), style = MaterialTheme.typography.bodySmall, color = Cozy.colors.inkSoft)
            if (streaming != null && found.isEmpty()) {
                Spacer(Modifier.height(14.dp))
                Text(
                    stringResource(Res.string.stream_none),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().height(2.dp).background(Cozy.colors.ink))
        }
        found.forEach { service -> block(key = "service ${service.id}") { ServiceRow(service) } }
    }
}

/** A plain "← Events" link back to where the page was opened from. */
@Composable
private fun BackLink(label: String, onClick: () -> Unit) = Row(
    Modifier.clip(MaterialTheme.shapes.small).clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(end = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(6.dp),
) {
    Icon(CozyIcons.Back, null, Modifier.size(18.dp), tint = Cozy.colors.cedar)
    Text(label, style = MaterialTheme.typography.labelLarge, color = Cozy.colors.cedar)
}

/** One service as a compact row: what it is, what to look for there, what it costs, and the way in. */
@Composable
private fun ServiceRow(service: StreamingService) {
    val c = Cozy.colors
    val carries = service.carries.joinToString(stringResource(Res.string.stream_list_separator))
    val name: @Composable () -> Unit = {
        Text(service.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
        Text(service.bestFor, style = MaterialTheme.typography.bodySmall, color = c.inkSoft)
    }
    val what: @Composable () -> Unit = {
        if (carries.isNotEmpty()) Text(stringResource(Res.string.stream_carries_line, carries), style = MaterialTheme.typography.bodyMedium)
        if (service.howToGet.isNotEmpty()) Text(service.howToGet, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = c.inkSoft)
    }
    val cost: @Composable () -> Unit = {
        if (service.cost.isNotEmpty()) Text(service.cost, Modifier.padding(bottom = 4.dp), style = Cozy.data, color = c.ink)
        CheckedOn(service.checked)
    }
    val link: @Composable () -> Unit = { LinkAction(stringResource(Res.string.stream_open, service.name), service.url) }
    Column(Modifier.fillMaxWidth()) {
        if (LocalWide.current) {
            Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Column(Modifier.weight(1f)) { name() }
                Column(Modifier.weight(1.4f)) { what() }
                Column(Modifier.weight(1f)) { cost(); link() }
            }
        } else {
            Column(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                name()
                what()
                cost()
                link()
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    }
}

@Composable
private fun CheckedOn(date: LocalDate) {
    val month = stringArrayResource(Res.array.months).getOrNull(date.month.number - 1).orEmpty()
    Text(
        stringResource(Res.string.stream_checked, month, date.day, date.year),
        style = MaterialTheme.typography.labelMedium,
        color = Cozy.colors.inkSoft,
    )
}
