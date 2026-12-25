package tech.hookin.vancsplora.ui.shelf

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke

/** Where the disc of an open case is on the screen. Turned a little it is an oval, and [radius] is its height. */
internal class Disc(val at: Offset, val radius: Float) {
    operator fun contains(point: Offset): Boolean = (point - at).getDistance() <= radius
}

/** The disc of a case whose middle is at [centre]. It lies in the half that stays when the cover opens. */
internal fun CaseShape.disc(centre: Offset): Disc {
    val at = front.seen(0.5f, 0.5f)
    return Disc(at + centre, (front.seen(0.5f, 0.5f + DISC / CASE_H) - at).getDistance())
}

/** The light on its way from the hole of [disc] to the screen [to]: a small round spot at 0, and exactly the screen at 1. */
internal fun growing(disc: Disc, to: Rect, t: Float): RoundRect {
    val small = disc.radius * HUB
    fun between(a: Float, b: Float) = a + (b - a) * t
    val size = Size(between(small * 2, to.width), between(small * 2, to.height))
    val at = Offset(between(disc.at.x, to.center.x), between(disc.at.y, to.center.y))
    return RoundRect(Rect(at - Offset(size.width / 2, size.height / 2), size), CornerRadius(size.minDimension / 2 * (1 - t)))
}

/** The disc throws the screen up like a projector in a cinema. Nothing of it is left at 1, because then the player is there. */
internal fun DrawScope.drawGrowing(disc: Disc, to: Rect, t: Float) {
    if (t <= 0f || t >= 1f) return
    val screen = growing(disc, to, t)
    val glow = 1 - t
    val small = disc.radius * HUB
    drawPath(
        Path().apply {
            moveTo(disc.at.x - small, disc.at.y); lineTo(screen.left, screen.bottom - screen.bottomLeftCornerRadius.y)
            lineTo(screen.right, screen.bottom - screen.bottomRightCornerRadius.y); lineTo(disc.at.x + small, disc.at.y); close()
        },
        Brush.verticalGradient(0f to LIGHT.copy(alpha = 0.15f * glow), 1f to LIGHT.copy(alpha = 0.75f * glow), startY = screen.bottom, endY = maxOf(disc.at.y, screen.bottom + 1)),
    )
    val shape = Path().apply { addRoundRect(screen) }
    drawPath(shape, DARK)
    val middle = Offset((screen.left + screen.right) / 2, (screen.top + screen.bottom) / 2)
    drawPath(shape, Brush.radialGradient(0f to LIGHT.copy(alpha = glow), 1f to LIGHT.copy(alpha = 0.2f * glow), center = middle, radius = maxOf(screen.width, screen.height) / 2))
    drawPath(shape, LIGHT, alpha = 0.6f * glow, style = Stroke(disc.radius * 0.03f))
}

private val DARK = Color(0xFF240403)
private val LIGHT = Color(0xFFF6EEDC)
