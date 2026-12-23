package tech.hookin.vancsplora.ui.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

/*
 * The hand that draws the maps. Every shake of it is computed from the place on the map, never from a random number,
 * so a line looks the same each time it is drawn and nothing flickers.
 */

/** A number from 0 to 1 that always belongs to the same whole [x], [y] and [seed]. */
internal fun chance(x: Int, y: Int, seed: Int = 0): Float {
    var h = x * 374_761_393 + y * 668_265_263 + seed * 1_274_126_177
    h = (h xor (h ushr 13)) * 1_274_126_177
    return ((h xor (h ushr 16)) and 0xFFFFFF) / 16_777_215f
}

/** Smooth hills and dips from -1 to 1 across the plane, about one per unit. */
internal fun tremble(x: Float, y: Float, seed: Int): Float {
    val x0 = floor(x).toInt()
    val y0 = floor(y).toInt()
    fun ease(t: Float) = t * t * (3 - 2 * t)
    val u = ease(x - x0)
    val v = ease(y - y0)
    val top = chance(x0, y0, seed) * (1 - u) + chance(x0 + 1, y0, seed) * u
    val low = chance(x0, y0 + 1, seed) * (1 - u) + chance(x0 + 1, y0 + 1, seed) * u
    return (top * (1 - v) + low * v) * 2 - 1
}

/**
 * [points] as a pen would follow them: long stretches get extra points, and each wanders up to [shake] pixels off the
 * line. [origin] is what the shake is measured from, so the same coast keeps its shape while the map moves.
 */
internal fun handPath(points: List<Offset>, shake: Float, step: Float, origin: Offset = Offset.Zero, seed: Int = 0, close: Boolean = false): Path = Path().apply {
    if (points.size < 2) return@apply
    fun wander(p: Offset): Offset {
        val x = (p.x - origin.x) / step
        val y = (p.y - origin.y) / step
        return Offset(p.x + tremble(x, y, seed) * shake, p.y + tremble(x, y, seed + 7) * shake)
    }
    var last = points[0]
    wander(last).let { moveTo(it.x, it.y) }
    val end = if (close) points.size else points.size - 1
    for (i in 1..end) {
        val next = points[i % points.size]
        val pieces = (hypot(next.x - last.x, next.y - last.y) / step).toInt().coerceIn(1, 60)
        for (k in 1..pieces) wander(last + (next - last) * (k / pieces.toFloat())).let { lineTo(it.x, it.y) }
        last = next
    }
    if (close) close()
}

/** This closed ring cut down to what lies in [box], one side after the other. Empty when nothing does. */
internal fun List<Offset>.clipped(box: Rect): List<Offset> {
    if (isEmpty() || maxOf { it.x } < box.left || minOf { it.x } > box.right || maxOf { it.y } < box.top || minOf { it.y } > box.bottom) return emptyList()
    fun List<Offset>.cut(depth: (Offset) -> Float): List<Offset> {
        if (isEmpty() || all { depth(it) >= 0 }) return this
        val kept = ArrayList<Offset>(size)
        var a = last()
        for (b in this) {
            val da = depth(a)
            val db = depth(b)
            if ((da >= 0) != (db >= 0)) kept += a + (b - a) * (da / (da - db))
            if (db >= 0) kept += b
            a = b
        }
        return kept
    }
    return cut { it.x - box.left }.cut { box.right - it.x }.cut { it.y - box.top }.cut { box.bottom - it.y }
}

/** Without the points that lie closer than [gap] to the one before. */
internal fun List<Offset>.thinned(gap: Float): List<Offset> {
    val kept = ArrayList<Offset>(size)
    for (p in this) if (kept.isEmpty() || (p - kept.last()).getDistanceSquared() >= gap * gap) kept += p
    return kept
}

internal fun DrawScope.pen(width: Float) = Stroke(width * density, cap = StrokeCap.Round, join = StrokeJoin.Round)

/** A mountain as explorers drew them: two slopes, the shadow side hatched. [h] is its height in pixels. */
internal fun DrawScope.mountain(at: Offset, h: Float, ink: Color, fill: Color, seed: Int = 0) {
    val w = h * (0.95f + 0.25f * chance(seed, 1))
    val top = Offset(at.x + h * 0.12f * (chance(seed, 2) - 0.5f), at.y - h)
    val slope = Path().apply {
        moveTo(at.x - w, at.y)
        quadraticTo(at.x - w * 0.42f, at.y - h * 0.38f, top.x, top.y)
        quadraticTo(at.x + w * 0.30f, at.y - h * 0.58f, at.x + w * 0.44f, at.y - h * 0.34f)
        quadraticTo(at.x + w * 0.70f, at.y - h * 0.16f, at.x + w, at.y)
    }
    drawPath(Path().apply { addPath(slope); close() }, fill)
    drawPath(slope, ink, style = pen(1.3f))
    for (i in 1..4) {
        val t = i / 5f
        val from = Offset(top.x + (w * 0.5f) * t * 0.9f, top.y + h * (0.12f + 0.62f * t))
        drawLine(ink.copy(alpha = ink.alpha * 0.7f), from, from + Offset(-h * 0.10f, h * (0.24f - 0.03f * i)), 0.9f * density, StrokeCap.Round)
    }
}

/** A small conifer. [h] is its height in pixels. */
internal fun DrawScope.tree(at: Offset, h: Float, ink: Color) {
    val stroke = 1f * density
    drawLine(ink, at, at - Offset(0f, h), stroke, StrokeCap.Round)
    for (i in 1..3) {
        val y = at.y - h + h * 0.24f * i
        val half = h * 0.11f * (i + 0.6f)
        drawLine(ink, Offset(at.x, y - h * 0.12f), Offset(at.x - half, y + h * 0.08f), stroke, StrokeCap.Round)
        drawLine(ink, Offset(at.x, y - h * 0.12f), Offset(at.x + half, y + h * 0.08f), stroke, StrokeCap.Round)
    }
}

/** Two little waves. */
internal fun DrawScope.wave(at: Offset, w: Float, ink: Color) = drawPath(Path().apply {
    moveTo(at.x - w, at.y)
    quadraticTo(at.x - w * 0.5f, at.y - w * 0.5f, at.x, at.y)
    quadraticTo(at.x + w * 0.5f, at.y + w * 0.5f, at.x + w, at.y)
}, ink, style = pen(1f))

/** A little sailing ship, its keel at [at]. [bow] is 1 when it sails to the right and -1 to the left. */
internal fun DrawScope.ship(at: Offset, size: Float, ink: Color, sail: Color, bow: Float, sway: Float = 0f) = rotate(sway, at) {
    fun p(x: Float, y: Float) = Offset(at.x + x * size * bow, at.y + y * size)
    fun shape(o: List<Offset>) = Path().apply { o.forEachIndexed { i, q -> if (i == 0) moveTo(q.x, q.y) else lineTo(q.x, q.y) }; close() }
    val line = pen(1.2f)
    drawLine(ink, p(0f, -0.2f), p(0f, -1.35f), 1.5f * density, StrokeCap.Round)
    val main = Path().apply {
        moveTo(p(0.05f, -1.25f).x, p(0f, -1.25f).y)
        quadraticTo(p(0.75f, 0f).x, p(0f, -0.95f).y, p(0.62f, 0f).x, p(0f, -0.38f).y)
        lineTo(p(0.05f, 0f).x, p(0f, -0.38f).y); close()
    }
    drawPath(main, sail); drawPath(main, ink, style = line)
    val back = shape(listOf(p(-0.06f, -1.05f), p(-0.06f, -0.38f), p(-0.52f, -0.38f)))
    drawPath(back, sail); drawPath(back, ink, style = line)
    val hull = Path().apply {
        moveTo(p(-0.72f, 0f).x, p(0f, -0.26f).y)
        lineTo(p(0.86f, 0f).x, p(0f, -0.30f).y)
        quadraticTo(p(0.62f, 0f).x, p(0f, 0.12f).y, p(0.3f, 0f).x, p(0f, 0.12f).y)
        lineTo(p(-0.4f, 0f).x, p(0f, 0.12f).y)
        quadraticTo(p(-0.66f, 0f).x, p(0f, 0.08f).y, p(-0.72f, 0f).x, p(0f, -0.26f).y); close()
    }
    drawPath(hull, ink)
}

/** X marks the spot. [t] from 0 to 1 draws one stroke and then the other. */
internal fun DrawScope.cross(at: Offset, r: Float, ink: Color, halo: Color, t: Float = 1f) {
    fun stroke(from: Offset, to: Offset, part: Float) {
        if (part <= 0f) return
        val end = from + (to - from) * part.coerceAtMost(1f)
        drawLine(halo, from, end, 7.5f * density, StrokeCap.Round)
        drawLine(ink, from, end, 3.6f * density, StrokeCap.Round)
    }
    stroke(at + Offset(-r, -r * 0.92f), at + Offset(r * 1.04f, r), t * 2)
    stroke(at + Offset(r * 0.94f, -r), at + Offset(-r, r * 0.96f), t * 2 - 1)
}

/** The compass rose: a long point to the north, eight in all, half of each in ink. */
internal fun DrawScope.compassRose(at: Offset, r: Float, ink: Color, paper: Color) {
    fun ray(angle: Double, long: Float, wide: Float) {
        val dir = Offset(sin(angle).toFloat(), -cos(angle).toFloat())
        val side = Offset(-dir.y, dir.x) * wide
        fun half(s: Offset, fill: Color) {
            val path = Path().apply {
                moveTo(at.x + dir.x * long, at.y + dir.y * long)
                lineTo(at.x + s.x + dir.x * wide, at.y + s.y + dir.y * wide); lineTo(at.x, at.y); close()
            }
            drawPath(path, fill)
            drawPath(path, ink, style = pen(0.8f))
        }
        half(side, ink); half(side * -1f, paper)
    }
    drawCircle(ink.copy(alpha = 0.7f), r * 0.60f, at, style = pen(0.9f))
    drawCircle(ink.copy(alpha = 0.7f), r * 0.54f, at, style = pen(0.6f))
    for (i in 0..3) ray(PI / 4 + i * PI / 2, r * 0.56f, r * 0.10f)
    for (i in 0..3) ray(i * PI / 2, if (i == 0) r else r * 0.82f, r * 0.13f)
    // A small crown over the north point, where the letter N would be too small to read.
    val n = at - Offset(0f, r * 1.20f)
    drawPath(Path().apply {
        moveTo(n.x - r * 0.10f, n.y + r * 0.10f); lineTo(n.x - r * 0.10f, n.y - r * 0.12f)
        lineTo(n.x + r * 0.10f, n.y + r * 0.10f); lineTo(n.x + r * 0.10f, n.y - r * 0.12f)
    }, ink, style = pen(1.2f))
}

/** The edge of a printed map: two lines with a ladder of dark and light steps between them. */
internal fun DrawScope.neatline(ink: Color, paper: Color) {
    val gap = 4f * density
    val outer = Rect(Offset(1f, 1f), Size(size.width - 2f, size.height - 2f))
    val inner = outer.deflate(gap)
    if (inner.width < 80 * density || inner.height < 80 * density) return
    fun ladder(length: Float, draw: (Float, Float, Boolean) -> Unit) {
        val steps = (length / (22f * density)).toInt().coerceAtLeast(4) / 2 * 2 + 1
        val one = length / steps
        for (i in 0 until steps) draw(i * one, one, i % 2 == 0)
    }
    ladder(outer.width) { from, one, dark ->
        val c = if (dark) ink else paper
        drawRect(c, Offset(outer.left + from, outer.top), Size(one, gap))
        drawRect(c, Offset(outer.left + from, outer.bottom - gap), Size(one, gap))
    }
    ladder(outer.height) { from, one, dark ->
        val c = if (dark) ink else paper
        drawRect(c, Offset(outer.left, outer.top + from), Size(gap, one))
        drawRect(c, Offset(outer.right - gap, outer.top + from), Size(gap, one))
    }
    drawRect(ink, outer.topLeft, outer.size, style = Stroke(1f * density))
    drawRect(ink, inner.topLeft, inner.size, style = Stroke(1f * density))
}
