package tech.hookin.vancsplora.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager

/** Where the text fields of one window are, and whether someone is typing in one of them. */
private class Typing {
    var window: LayoutCoordinates? = null
    val places = HashMap<Any, LayoutCoordinates>()
    val focused = HashSet<Any>()

    fun isAt(point: Offset): Boolean {
        val here = window?.takeIf { it.isAttached } ?: return false
        return places.values.any { it.isAttached && here.localBoundingBoxOf(it).contains(point) }
    }
}

private val LocalTyping = staticCompositionLocalOf<Typing?> { null }

/**
 * Around everything in a window. A tap beside a text field puts the keyboard away, also a tap on a button, which still does
 * its own work. Scrolling and pinching leave it open. On an iPhone the number keys have no other way out.
 */
@Composable
fun TapClosesKeyboard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val focus = LocalFocusManager.current
    val typing = remember { Typing() }
    CompositionLocalProvider(LocalTyping provides typing) {
        Box(
            modifier.onGloballyPositioned { typing.window = it }.pointerInput(focus) {
                awaitEachGesture {
                    // Last in line, so whatever was tapped has had its turn.
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
                    if (typing.focused.isEmpty() || typing.isAt(down.position)) return@awaitEachGesture
                    while (true) {
                        val changes = awaitPointerEvent(PointerEventPass.Final).changes
                        if (changes.size > 1 || changes.any { (it.position - down.position).getDistance() > viewConfiguration.touchSlop }) return@awaitEachGesture
                        if (changes.none { it.pressed }) break
                    }
                    focus.clearFocus()
                }
            },
            propagateMinConstraints = true,
        ) { content() }
    }
}

/** For a text field, and for a button beside it with which someone goes on typing. */
@Composable
fun Modifier.keepsKeyboard(): Modifier {
    val typing = LocalTyping.current ?: return this
    val me = remember { Any() }
    DisposableEffect(typing) { onDispose { typing.places -= me; typing.focused -= me } }
    return onGloballyPositioned { typing.places[me] = it }.onFocusChanged { if (it.hasFocus) typing.focused += me else typing.focused -= me }
}
