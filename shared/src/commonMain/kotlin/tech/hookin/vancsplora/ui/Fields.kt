package tech.hookin.vancsplora.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy

@Composable
fun SearchField(state: TextFieldState, hint: String) {
    val c = Cozy.colors
    BasicTextField(
        state,
        Modifier.widthIn(max = 560.dp).fillMaxWidth().semantics { contentDescription = hint },
        lineLimits = TextFieldLineLimits.SingleLine,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.ink),
        cursorBrush = SolidColor(c.cedar),
        decorator = { field ->
            Row(
                Modifier.heightIn(min = 54.dp).clip(MaterialTheme.shapes.medium).background(c.card)
                    .border(1.5.dp, c.inkSoft, MaterialTheme.shapes.medium).padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(CozyIcons.Search, null, Modifier.size(22.dp), tint = c.inkSoft)
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (state.text.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyLarge, color = c.inkSoft)
                    field()
                }
                if (state.text.isNotEmpty()) IconButton({ state.clearText() }) {
                    Icon(CozyIcons.Clear, stringResource(Res.string.places_search_clear), Modifier.size(20.dp), tint = c.inkSoft)
                }
            }
        },
    )
}

/** "2 of 4 done" with a bar. */
@Composable
fun Progress(count: Int, total: Int) {
    Text(stringResource(Res.string.today_steps_done, count, total), style = MaterialTheme.typography.labelMedium, color = Cozy.colors.inkSoft)
    Spacer(Modifier.height(6.dp))
    LinearProgressIndicator(
        progress = { if (total == 0) 0f else count.toFloat() / total },
        modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
        color = Cozy.colors.cedar,
        trackColor = Cozy.colors.cedarSoft,
        gapSize = 0.dp,
        drawStopIndicator = {},
    )
}
