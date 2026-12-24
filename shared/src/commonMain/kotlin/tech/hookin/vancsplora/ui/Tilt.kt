package tech.hookin.vancsplora.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.math.exp

/**
 * How far the phone is tilted from how it is usually held: x from -1 (left edge down) to 1 (right edge down), y from -1
 * (top edge up) to 1 (top edge down). Always zero while not [on], on the web, and on a phone without the sensor. It is read
 * only while the page that asks is showing, stays on the phone, and needs no permission.
 */
@Composable
internal expect fun rememberTilt(on: Boolean): State<Offset>

/** Turns the direction of down, as the phone feels it, into something calm. Whatever way someone holds the phone becomes level after a while. */
internal class Tilting {
    private var rest: Offset? = null
    private var now = Offset.Zero
    private var shown = Offset.Zero

    /** [x] and [y] are how much of down goes along the phone's right and top edge. [seconds] have passed since last time. */
    fun feel(x: Float, y: Float, seconds: Float): Offset {
        if (!x.isFinite() || !y.isFinite()) return shown
        val at = Offset(x, y)
        val old = rest ?: at
        val passed = seconds.coerceIn(0f, 0.5f)
        val level = old + (at - old) * (1 - exp(-passed / SETTLES))
        rest = level
        val wanted = (at - level) * REACH
        val held = Offset(wanted.x.coerceIn(-1f, 1f), wanted.y.coerceIn(-1f, 1f))
        now += (held - now) * (1 - exp(-passed / CALMS))
        // A sensor is never quite still. What nobody can see would only draw the page again and again.
        if (abs(now.x - shown.x) + abs(now.y - shown.y) > VISIBLE) shown = now
        return shown
    }

    private companion object {
        /** Seconds until a new way of holding the phone counts as level, roughly. */
        const val SETTLES = 4f
        /** Seconds that take the shaking out of a hand. */
        const val CALMS = 0.02f
        const val VISIBLE = 0.006f
        /** About 20 degrees go all the way. */
        const val REACH = 2.8f
    }
}
