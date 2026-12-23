package tech.hookin.vancsplora.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.foundation.text.input.then
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy

@Composable
fun SearchField(state: TextFieldState, hint: String) {
    val c = Cozy.colors
    BasicTextField(
        state,
        Modifier.keepsKeyboard().widthIn(max = 560.dp).fillMaxWidth().semantics { contentDescription = hint },
        lineLimits = TextFieldLineLimits.SingleLine,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.ink),
        cursorBrush = SolidColor(c.leather),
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

/** Whole dollars, at most four digits. */
@Composable
fun DollarField(state: TextFieldState, name: String, hint: String) {
    val c = Cozy.colors
    BasicTextField(
        state,
        Modifier.keepsKeyboard().width(112.dp.withText()).semantics { contentDescription = name },
        inputTransformation = remember { InputTransformation.maxLengthTrim(4).then { if (asCharSequence().any { it !in '0'..'9' }) revertAllChanges() } },
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.ink),
        cursorBrush = SolidColor(c.leather),
        decorator = { field ->
            Row(
                Modifier.heightIn(min = 48.dp).clip(MaterialTheme.shapes.medium).background(c.card).border(1.5.dp, c.inkSoft, MaterialTheme.shapes.medium).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("$", style = MaterialTheme.typography.bodyLarge, color = c.inkSoft)
                Spacer(Modifier.width(6.dp))
                Box(Modifier.weight(1f)) {
                    if (state.text.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyLarge, color = c.inkSoft)
                    field()
                }
            }
        },
    )
}

/**
 * Plain text, at most [max] characters. With more than one of [lines] it starts that high and grows a little. With
 * [onEnter] the enter key does that, and the keyboard stays.
 */
@Composable
fun TextEntry(
    state: TextFieldState, hint: String, max: Int = 60, modifier: Modifier = Modifier, lines: Int = 1, keyboard: KeyboardOptions = KeyboardOptions.Default, onEnter: (() -> Unit)? = null,
) {
    val c = Cozy.colors
    BasicTextField(
        state,
        modifier.keepsKeyboard().fillMaxWidth().semantics { contentDescription = hint },
        inputTransformation = remember(max) { InputTransformation.maxLengthTrim(max) },
        lineLimits = if (lines == 1) TextFieldLineLimits.SingleLine else TextFieldLineLimits.MultiLine(lines, lines * 2),
        keyboardOptions = keyboard,
        onKeyboardAction = onEnter?.let { enter -> KeyboardActionHandler { enter() } },
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.ink),
        cursorBrush = SolidColor(c.leather),
        decorator = { field ->
            Box(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(MaterialTheme.shapes.medium).background(c.card)
                    .border(1.5.dp, c.inkSoft, MaterialTheme.shapes.medium).padding(horizontal = 12.dp, vertical = if (lines == 1) 0.dp else 12.dp),
                contentAlignment = if (lines == 1) Alignment.CenterStart else Alignment.TopStart,
            ) {
                if (state.text.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyLarge, color = c.inkSoft)
                field()
            }
        },
    )
}
