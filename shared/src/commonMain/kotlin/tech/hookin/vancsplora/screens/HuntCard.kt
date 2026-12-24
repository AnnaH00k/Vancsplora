package tech.hookin.vancsplora.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.time.Clock
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.data.LocalMembers
import tech.hookin.vancsplora.data.currentMinute
import tech.hookin.vancsplora.model.Hunt
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.*

/** Lets a member send the server out for new events, and shows how far it has got. Nothing for everyone else. */
@Composable
internal fun HuntCard(modifier: Modifier = Modifier) {
    val members = LocalMembers.current?.takeIf { it.crew.joined } ?: return
    val hunter = members.hunter
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Counts the taps, so that each one starts anew. The search goes on at the server when someone leaves the page.
    var asked by remember { mutableIntStateOf(0) }
    LaunchedEffect(members.crew.session, asked, lifecycle) {
        var start = asked > 0
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { val go = start; start = false; hunter.follow(go) }
    }
    val hunt = hunter.hunt
    val minutes = currentMinute().let { hunter.again?.let { ((it - Clock.System.now()).inWholeSeconds + 59) / 60 }?.toInt() ?: 0 }
    Column(modifier.widthIn(max = 560.dp).fillMaxWidth()) {
        if (hunt?.running == true) Progress(hunt)
        else {
            hunt?.finished?.takeIf { minutes > 0 || hunter.news != null }?.let {
                val found = if (hunt.fresh.isEmpty()) stringResource(Res.string.hunt_nothing) else pluralStringResource(Res.plurals.hunt_found, hunt.fresh.size, hunt.fresh.size)
                Text(found, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleMedium)
                if (hunt.failed > 0) Quiet(pluralStringResource(Res.plurals.hunt_failed, hunt.failed, hunt.failed), Modifier.padding(top = 4.dp))
                Spacer(Modifier.height(8.dp))
            }
            if (minutes > 0) Quiet(pluralStringResource(Res.plurals.hunt_again, minutes, minutes))
            else SecondaryButton(stringResource(Res.string.hunt_start)) { asked++ }
            hunter.trouble?.let { Notice(wordsFor(it), Modifier.padding(top = 8.dp)) }
        }
    }
}

@Composable
private fun Progress(hunt: Hunt) {
    val c = Cozy.colors
    val words = stringResource(Res.string.hunt_progress, hunt.done, hunt.total)
    val share = if (hunt.total == 0) 0f else hunt.done.toFloat() / hunt.total
    val shown by animateFloatAsState(share, if (LocalReduceMotion.current) snap() else tween(500))
    Text(stringResource(Res.string.hunt_running), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(8.dp))
    Box(
        Modifier.fillMaxWidth().height(14.dp).clip(MaterialTheme.shapes.small).background(c.card).border(1.5.dp, c.ink, MaterialTheme.shapes.small)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(share, 0f..1f); contentDescription = words },
    ) { Box(Modifier.fillMaxWidth(shown).fillMaxHeight().background(c.leather)) }
    Quiet(words, Modifier.padding(top = 6.dp))
}
