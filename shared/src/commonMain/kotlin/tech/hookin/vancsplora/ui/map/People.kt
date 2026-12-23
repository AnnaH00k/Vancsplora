package tech.hookin.vancsplora.ui.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import tech.hookin.vancsplora.model.GeoPoint
import tech.hookin.vancsplora.model.MemberKind
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.theme.Palette

/** Someone on a map. [rough] is a soft circle that many km around, and null when the point is exact. */
internal class Figure(val point: GeoPoint, val kind: MemberKind, val label: String, val rough: Double?)

/** An explorer or a small alien beside a name. Only decoration: the words say the same. */
@Composable
internal fun PersonMark(kind: MemberKind, modifier: Modifier = Modifier, height: Dp = 32.dp) {
    val c = Cozy.colors
    Canvas(modifier.size(height * 0.8f, height)) { person(kind, Offset(center.x, size.height - 1f * density), size.height - 2f * density, c.ink, c.card, null) }
}

/** Explorers live in Vancouver, aliens come from far away. [feet] is where they stand, and [halo] keeps the map off them. */
internal fun DrawScope.person(kind: MemberKind, feet: Offset, h: Float, ink: Color, skin: Color, halo: Color?) {
    fun x(v: Float) = feet.x + v * h
    fun y(v: Float) = feet.y - v * h
    fun oval(cx: Float, cy: Float, rx: Float, ry: Float) = Path().apply { addOval(Rect(x(cx - rx), y(cy + ry), x(cx + rx), y(cy - ry))) }
    val line = Stroke((h / 22f).coerceAtLeast(1f), cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun shape(path: Path, fill: Color) { drawPath(path, fill); drawPath(path, ink, style = line) }
    fun behind(vararg paths: Path) { if (halo != null) paths.forEach { drawPath(it, halo, style = Stroke(h / 5f, join = StrokeJoin.Round)); drawPath(it, halo) } }
    when (kind) {
        MemberKind.Vancouverite -> {
            val coat = Path().apply { moveTo(x(-0.13f), y(0.48f)); lineTo(x(0.13f), y(0.48f)); quadraticTo(x(0.2f), y(0.2f), x(0.24f), y(0f)); lineTo(x(-0.24f), y(0f)); quadraticTo(x(-0.2f), y(0.2f), x(-0.13f), y(0.48f)); close() }
            val head = oval(0f, 0.6f, 0.15f, 0.16f)
            val brim = Path().apply { moveTo(x(-0.32f), y(0.68f)); quadraticTo(x(0f), y(0.79f), x(0.32f), y(0.68f)); quadraticTo(x(0f), y(0.71f), x(-0.32f), y(0.68f)); close() }
            val crown = Path().apply { moveTo(x(-0.16f), y(0.72f)); quadraticTo(x(-0.15f), y(0.97f), x(-0.04f), y(0.93f)); quadraticTo(x(0f), y(0.9f), x(0.04f), y(0.93f)); quadraticTo(x(0.15f), y(0.97f), x(0.16f), y(0.72f)); close() }
            behind(coat, head, brim, crown)
            shape(coat, ink); shape(head, skin); shape(brim, ink); shape(crown, ink)
            // A bag across the coat, and a stick for the hills.
            drawLine(skin, Offset(x(-0.11f), y(0.44f)), Offset(x(0.17f), y(0.14f)), h / 20f)
            drawLine(ink, Offset(x(0.33f), y(0f)), Offset(x(0.3f), y(0.46f)), h / 18f, StrokeCap.Round)
            for (side in listOf(-0.055f, 0.055f)) drawCircle(ink, h * 0.022f, Offset(x(side), y(0.6f)))
        }
        MemberKind.Alien -> {
            val suit = Path().apply { moveTo(x(-0.09f), y(0.32f)); lineTo(x(0.09f), y(0.32f)); quadraticTo(x(0.2f), y(0.14f), x(0.17f), y(0f)); lineTo(x(-0.17f), y(0f)); quadraticTo(x(-0.2f), y(0.14f), x(-0.09f), y(0.32f)); close() }
            // Wide where the thoughts are, and hardly any chin.
            val head = Path().apply { moveTo(x(0f), y(0.27f)); cubicTo(x(0.12f), y(0.27f), x(0.3f), y(0.46f), x(0.28f), y(0.6f)); cubicTo(x(0.26f), y(0.8f), x(-0.26f), y(0.8f), x(-0.28f), y(0.6f)); cubicTo(x(-0.3f), y(0.46f), x(-0.12f), y(0.27f), x(0f), y(0.27f)); close() }
            behind(suit, head)
            for (side in listOf(-1f, 1f)) {
                val feeler = Path().apply { moveTo(x(0.1f * side), y(0.72f)); quadraticTo(x(0.12f * side), y(0.86f), x(0.2f * side), y(0.92f)) }
                halo?.let { drawPath(feeler, it, style = Stroke(h / 7f, cap = StrokeCap.Round)) }
                drawPath(feeler, ink, style = line)
                drawCircle(ink, h * 0.045f, Offset(x(0.2f * side), y(0.93f)))
            }
            shape(suit, ink); shape(head, skin)
            for (side in listOf(-1f, 1f)) drawPath(Path().apply {
                moveTo(x(0.05f * side), y(0.47f)); quadraticTo(x(0.06f * side), y(0.6f), x(0.2f * side), y(0.61f)); quadraticTo(x(0.18f * side), y(0.48f), x(0.05f * side), y(0.47f)); close()
            }, ink)
        }
    }
}

/** Indices of [spots] in groups that stand closer together than [reach], so that people who live together do not cover each other. */
internal fun together(spots: List<Offset>, reach: Float): List<List<Int>> {
    val groups = mutableListOf<MutableList<Int>>()
    spots.indices.forEach { i -> (groups.firstOrNull { g -> g.any { (spots[it] - spots[i]).getDistance() < reach } } ?: mutableListOf<Int>().also { groups += it }) += i }
    return groups
}

/**
 * Everyone in [people] at their place, with [labels] on slips of paper underneath, one line for each. An exact place is a
 * dot under the feet, and a rough one is only a soft circle.
 */
internal fun DrawScope.crowd(people: List<Figure>, labels: List<TextLayoutResult>, c: Palette, pxPerKm: Float, taken: List<Rect> = emptyList(), spot: (GeoPoint) -> Offset) {
    val h = 34.dp.toPx()
    val wide = h * 0.78f
    val spots = people.map { spot(it.point) }
    people.forEachIndexed { i, one -> one.rough?.let { cloud(spots[i], maxOf(pxPerKm * it.toFloat(), h * 0.75f), c.ink) } }
    val slips = taken.toMutableList()
    val groups = together(spots, h * 0.9f)
    // Dots first, or one could end up on somebody's face.
    people.forEachIndexed { i, one -> if (one.rough == null) { drawCircle(c.land, 5.dp.toPx(), spots[i]); drawCircle(c.ink, 3.2.dp.toPx(), spots[i]) } }
    groups.sortedBy { g -> g.maxOf { spots[it].y } }.forEach { group ->
        val middle = group.fold(Offset.Zero) { sum, i -> sum + spots[i] } / group.size.toFloat()
        val rough = group.all { people[it].rough != null }
        // In a rough circle they stand in the middle of it, and on an exact dot right above.
        val feet = middle.y + if (rough) h * 0.4f else -5.dp.toPx()
        val half = wide * group.size / 2
        val left = (middle.x - half).coerceIn(6.dp.toPx(), maxOf(6.dp.toPx(), size.width - 2 * half - 6.dp.toPx()))
        group.forEachIndexed { n, i -> person(people[i].kind, Offset(left + wide * (n + 0.5f), feet), h, c.ink, c.card, c.land) }
        val texts = group.map { labels[it] }
        val pad = 5.dp.toPx()
        val box = Size(texts.maxOf { it.size.width } + 2 * pad, texts.sumOf { it.size.height } + pad)
        val edge = 8.dp.toPx()
        fun at(top: Float) = Rect(Offset((middle.x - box.width / 2).coerceIn(edge, maxOf(edge, size.width - box.width - edge)), top), box)
        val under = at(feet + 9.dp.toPx())
        val above = at(feet - h - box.height - 3.dp.toPx())
        val free = { r: Rect -> r.bottom < size.height - edge && r.top > edge && slips.none { it.overlaps(r) } }
        val slip = if (free(under) || !free(above)) at(under.top.coerceAtMost(size.height - box.height - edge)) else above
        slips += slip
        drawRoundRect(c.card.copy(alpha = 0.94f), slip.topLeft, slip.size, CornerRadius(3.dp.toPx()))
        drawRoundRect(c.ink, slip.topLeft, slip.size, CornerRadius(3.dp.toPx()), style = Stroke(1.dp.toPx()))
        var y = slip.top + pad / 2
        texts.forEach { drawText(it, topLeft = Offset(slip.left + pad, y)); y += it.size.height }
    }
}

/** Somewhere in here. No middle that could be taken for a place. */
private fun DrawScope.cloud(at: Offset, r: Float, ink: Color) {
    drawCircle(Brush.radialGradient(0f to ink.copy(alpha = 0.26f), 0.65f to ink.copy(alpha = 0.2f), 1f to ink.copy(alpha = 0f), center = at, radius = r * 1.15f), r * 1.15f, at)
    drawCircle(ink.copy(alpha = 0.5f), r, at, style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 5.dp.toPx()))))
}
