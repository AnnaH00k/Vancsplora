package tech.hookin.vancsplora.ui.shelf

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import androidx.compose.material3.MaterialTheme
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import tech.hookin.vancsplora.model.Film
import tech.hookin.vancsplora.theme.Cozy

// Everything on a case is drawn on a field of these units and then laid onto its side, so it looks the same on the
// shelf and in the hand, on every screen.
internal const val CASE_H = 368f
internal const val CASE_W = CASE_H * CaseShape.WIDTH
internal const val CASE_D = CASE_H * CaseShape.DEPTH
/** The disc, from its middle to its rim, and how much of that its middle ring takes. */
internal const val DISC = CASE_W / 2 - 20
internal const val HUB = 0.32f

/** A case is a thing, so it keeps its colours at night. Only the logo's two and old paper. */
private class Tone(val cover: Color, val ink: Color, val band: Color)

private val INK = Color(0xFF240403)
private val LEATHER = Color(0xFF4E2927)
private val PAPER = Color(0xFFF6EEDC)
private val TONES = listOf(
    Tone(LEATHER, PAPER, Color(0xFFC3AA84)),
    Tone(Color(0xFFEADBBE), INK, LEATHER),
    Tone(INK, Color(0xFFEADBBE), Color(0xFF8D6C58)),
    Tone(Color(0xFFDCC9A3), INK, INK),
    Tone(Color(0xFF5E3D38), PAPER, Color(0xFFEADBBE)),
    Tone(PAPER, LEATHER, Color(0xFF8D6C58)),
)

/** What a tap on the disc does. Without a trailer it only has its hole. */
internal enum class DiscSign { None, Play, Stop }

/** What is printed on one case. Measured once, because it is drawn with every frame. */
internal class CaseArt(
    val cover: Color, val ink: Color, val band: Color, val state: Film.State, val rating: Int?,
    val spine: TextLayoutResult, val front: TextLayoutResult, val year: TextLayoutResult?, val back: TextLayoutResult, val disc: TextLayoutResult,
    val title: TextLayoutResult, val about: TextLayoutResult?,
)

/** [backText] is what stands on the back under the name, and [about] what one reads inside. Null while that is still to come. */
@Composable
internal fun rememberCaseArt(film: Film, backText: String, about: String? = null, measurer: TextMeasurer = rememberTextMeasurer()): CaseArt {
    val pen = MaterialTheme.typography.titleLarge
    val plain = MaterialTheme.typography.bodyMedium
    val mono = Cozy.data
    return remember(film.id, film.name, film.year, film.state, film.rating, backText, about, measurer, pen, plain, mono) {
        // The same movie looks the same on every phone.
        val tone = TONES[film.id.fold(7) { hash, char -> hash * 31 + char.code }.mod(TONES.size)]
        fun write(text: String, style: TextStyle, size: Int, width: Float, lines: Int, color: Color, align: TextAlign = TextAlign.Start) = measurer.measure(
            text, style.copy(fontSize = size.sp, lineHeight = (size * 1.15f).sp, color = color, textAlign = align), TextOverflow.Ellipsis,
            maxLines = lines, constraints = Constraints(maxWidth = width.toInt()), density = Density(1f),
        )
        // Above the sun there is room for this much.
        val front = listOf(44, 36, 28).map { write(film.name, pen, it, CASE_W - 60, 6, tone.ink, TextAlign.Center) }.let { sizes -> sizes.firstOrNull { it.size.height < CASE_H * 0.46f && !it.hasVisualOverflow } ?: sizes.last() }
        // As large as the name allows, and in two lines when it is long.
        val spine = listOf(31, 26).map { write(film.name, pen, it, CASE_H - 100, 1, tone.ink) }.firstOrNull { !it.hasVisualOverflow } ?: write(film.name, pen, 20, CASE_H - 100, 2, tone.ink)
        val title = write(film.name, pen, 23, PAGE_W, 2, INK)
        // As large as it fits, because on a phone the page is small.
        val room = PAGE_BOTTOM - PAGE_TOP - title.size.height - PAGE_GAP
        val words = about?.let { text -> listOf(24, 22, 20, 18, 17).map { write(text, plain, it, PAGE_W, (room / (it * 1.15f)).toInt(), INK) }.let { sizes -> sizes.firstOrNull { !it.hasVisualOverflow } ?: sizes.last() } }
        CaseArt(
            tone.cover, tone.ink, tone.band, film.state, film.rating,
            spine = spine,
            front = front,
            year = film.year?.let { write("$it", mono, 16, 80f, 1, tone.ink) },
            back = write(film.name + "\n\n" + backText, plain, 17, CASE_W - 56, 11, INK),
            disc = write(film.name, pen, 20, 130f, 2, INK, TextAlign.Center),
            title = title, about = words,
        )
    }
}

/**
 * A case in the room, its middle at [centre]. [poster] covers the drawn front as far as [printed]
 * says, from 0 to 1. [shine] moves the light on the plastic, from -1 to 1. The disc is turned by [spin] degrees and has
 * [sign] in its middle.
 */
internal fun DrawScope.drawCase(shape: CaseShape, art: CaseArt, centre: Offset, poster: ImageBitmap? = null, printed: Float = 1f, shine: Float = 0f, spin: Float = 0f, sign: DiscSign = DiscSign.None) {
    fun on(side: Side, w: Float, h: Float, draw: DrawScope.() -> Unit) {
        if (!side.isSeen) return
        // The corners of a side are in pixels already, its drawing is in units.
        withTransform({ transform(side.matrix(w, h, centre)) }) {
            draw()
            // What looks away from the lamp is darker.
            drawRect(INK, size = Size(w, h), alpha = ((0.88f - side.light) * 0.6f).coerceAtLeast(0f))
            // The rim catches light, or a dark case would vanish at night.
            drawRect(PAPER, size = Size(w, h), alpha = 0.3f, style = Stroke(2f))
        }
    }
    val plastic: DrawScope.() -> Unit = { drawRect(art.cover, size = Size(CASE_W, CASE_D)) }
    on(shape.back, CASE_W, CASE_H) { drawBack(art) }
    on(shape.top, CASE_W, CASE_D, plastic)
    on(shape.bottom, CASE_W, CASE_D, plastic)
    on(shape.edge, CASE_D, CASE_H) {
        drawRect(art.cover, size = Size(CASE_D, CASE_H))
        // Where the two halves meet.
        drawLine(art.ink, Offset(CASE_D / 2, 0f), Offset(CASE_D / 2, CASE_H), 1.5f, alpha = 0.5f)
        drawRect(art.ink, Offset(CASE_D / 2 - 7, CASE_H / 2 - 24), Size(14f, 48f), alpha = 0.25f)
    }
    on(shape.spine, CASE_D, CASE_H) { drawSpine(art) }
    if (shape.open > 0) {
        on(shape.front, CASE_W, CASE_H) { drawTray(art, shine, spin, sign) }
        on(shape.inside, CASE_W, CASE_H) { drawInside(art) }
    }
    on(shape.cover, CASE_W, CASE_H) { drawFront(art, poster, printed, shine) }
}

internal fun DrawScope.drawSpine(art: CaseArt) {
    drawRect(art.cover, size = Size(CASE_D, CASE_H))
    for (y in listOf(14f, 20f, CASE_H - 54, CASE_H - 48)) drawLine(art.band, Offset(0f, y), Offset(CASE_D, y), 2.5f)
    // Written from top to bottom, as on every case.
    val text = art.spine
    withTransform({ translate(CASE_D / 2 + text.size.height / 2f, 32f); rotate(90f, Offset.Zero) }) { drawText(text) }
    // A sticker from the store: empty until watched, half while watching, full when seen.
    val at = Offset(CASE_D / 2, CASE_H - 25)
    drawCircle(PAPER, 15f, at)
    drawCircle(LEATHER, 15f, at, style = Stroke(2f))
    when (art.state) {
        Film.State.ToWatch -> {}
        Film.State.Watching -> clipRect(right = at.x) { drawCircle(LEATHER, 9f, at) }
        Film.State.Seen -> drawCircle(LEATHER, 9f, at)
    }
    // Round plastic catches a little light along the middle.
    drawRect(Brush.horizontalGradient(0f to INK.copy(alpha = 0.22f), 0.3f to Color.Transparent, 0.45f to PAPER.copy(alpha = 0.14f), 0.65f to Color.Transparent, 1f to INK.copy(alpha = 0.22f), startX = 0f, endX = CASE_D), size = Size(CASE_D, CASE_H))
}

private fun DrawScope.drawFront(art: CaseArt, poster: ImageBitmap?, printed: Float, shine: Float) {
    drawRect(art.cover, size = Size(CASE_W, CASE_H))
    if (poster == null || printed < 1f) {
        val frame = Size(CASE_W - 28, CASE_H - 28)
        drawRoundRect(art.band, Offset(14f, 14f), frame, CornerRadius(6f), style = Stroke(3f))
        drawRoundRect(art.band, Offset(20f, 20f), Size(frame.width - 12, frame.height - 12), CornerRadius(4f), style = Stroke(1.2f))
        drawText(art.front, topLeft = Offset((CASE_W - art.front.size.width) / 2, CASE_H * 0.34f - art.front.size.height / 2f))
        // The sun over the water, as on an old book.
        val sun = Offset(CASE_W / 2, CASE_H * 0.74f)
        clipRect(bottom = sun.y) {
            drawCircle(art.band, 26f, sun, style = Stroke(2.5f))
            for (i in 1..9) (i * PI / 10).toFloat().let { a -> drawLine(art.band, sun + Offset(cos(a), -sin(a)) * 33f, sun + Offset(cos(a), -sin(a)) * 44f, 2.5f) }
        }
        for (i in 0..2) drawPath(wave(sun.x, sun.y + 6 + i * 9, 62f - i * 12), art.band, style = Stroke(2.5f))
        art.year?.let { drawText(it, topLeft = Offset((CASE_W - it.size.width) / 2, CASE_H - 52)) }
    }
    poster?.let {
        // Posters are a little taller than a case, so a strip above and below is cut off.
        val room = Size(CASE_W - 10, CASE_H - 10)
        val tall = (it.width * room.height / room.width).roundToInt().coerceAtMost(it.height)
        drawImage(
            it, IntOffset(0, (it.height - tall) / 2), IntSize(it.width, tall), IntOffset(5, 5), IntSize(room.width.roundToInt(), room.height.roundToInt()),
            alpha = printed.coerceIn(0f, 1f),
        )
    }
    val from = CASE_W * (0.15f + shine * 0.7f)
    drawRect(
        Brush.linearGradient(0f to Color.Transparent, 0.45f to PAPER.copy(alpha = 0.2f), 0.55f to PAPER.copy(alpha = 0.2f), 1f to Color.Transparent, start = Offset(from, 0f), end = Offset(from + 110, 60f)),
        size = Size(CASE_W, CASE_H),
    )
}

private fun wave(x: Float, y: Float, half: Float) = Path().apply {
    moveTo(x - half, y)
    for (i in 0..3) { val at = x - half + i * half / 2; quadraticTo(at + half / 8, y - 5, at + half / 4, y); quadraticTo(at + half * 3 / 8, y + 5, at + half / 2, y) }
}

private fun DrawScope.drawBack(art: CaseArt) {
    drawRect(art.cover, size = Size(CASE_W, CASE_H))
    drawRect(PAPER, Offset(12f, 12f), Size(CASE_W - 24, CASE_H - 24))
    drawText(art.back, topLeft = Offset(28f, 30f))
    for (i in 0 until Film.MOST_STARS) star(Offset(40f + i * 26, CASE_H - 92), 11f).let { path ->
        if (i < (art.rating ?: 0)) drawPath(path, LEATHER)
        drawPath(path, LEATHER, style = Stroke(1.6f))
    }
    // A barcode, different for every movie.
    var x = 28f
    var code = art.back.layoutInput.text.text.hashCode()
    while (x < 128) { val bar = 1.5f + (code and 3); drawRect(INK, Offset(x, CASE_H - 62), Size(bar, 34f)); x += bar + 2.5f + (code shr 2 and 1); code = code * 31 + 17 }
}

private fun star(at: Offset, r: Float) = Path().apply {
    for (i in 0 until 10) {
        val a = (i * PI / 5 - PI / 2).toFloat()
        val p = at + Offset(cos(a), sin(a)) * (if (i % 2 == 0) r else r * 0.45f)
        if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
    }
    close()
}

private fun DrawScope.drawInside(art: CaseArt) {
    drawRect(art.cover, size = Size(CASE_W, CASE_H))
    drawRect(PAPER, Offset(12f, 12f), Size(CASE_W - 28, CASE_H - 24))
    drawText(art.title, topLeft = Offset(PAGE_LEFT, PAGE_TOP))
    val under = PAGE_TOP + art.title.size.height + PAGE_GAP / 2
    drawLine(LEATHER, Offset(PAGE_LEFT, under), Offset(PAGE_LEFT + PAGE_W, under), 1.5f, alpha = 0.5f)
    art.about?.let { drawText(it, topLeft = Offset(PAGE_LEFT, under + PAGE_GAP / 2)) }
}

// The sheet of paper inside the cover.
private const val PAGE_LEFT = 24f
private const val PAGE_W = CASE_W - 52
private const val PAGE_TOP = 22f
private const val PAGE_BOTTOM = CASE_H - 20
private const val PAGE_GAP = 16f

/** The half with the disc. The light stays where the lamp is, and the print turns under it. */
private fun DrawScope.drawTray(art: CaseArt, shine: Float, spin: Float, sign: DiscSign) {
    drawRect(art.cover, size = Size(CASE_W, CASE_H))
    drawRect(INK, Offset(8f, 8f), Size(CASE_W - 16, CASE_H - 16), alpha = 0.55f)
    val at = Offset(CASE_W / 2, CASE_H / 2)
    val r = DISC
    drawCircle(INK, r + 4, at + Offset(0f, 3f), alpha = 0.5f)
    drawCircle(Color(0xFFDCC9A3), r, at)
    rotate(shine * 70, at) {
        val light = PAPER.copy(alpha = 0.95f)
        val none = PAPER.copy(alpha = 0f)
        drawCircle(Brush.sweepGradient(0f to none, 0.1f to light, 0.2f to none, 0.5f to none, 0.6f to light, 0.7f to none, 1f to none, center = at), r, at)
    }
    for (i in 1..5) drawCircle(LEATHER, r * (0.42f + i * 0.1f), at, alpha = 0.14f, style = Stroke(1f))
    rotate(spin, at) {
        drawText(art.disc, topLeft = Offset(at.x - art.disc.size.width / 2f, at.y - r * 0.62f - art.disc.size.height / 2f))
        // Something small on the other side, or one would hardly see it turn.
        art.year?.let { drawText(it, INK, Offset(at.x - it.size.width / 2f, at.y + r * 0.62f - it.size.height / 2f)) }
        for (side in listOf(-1, 1)) drawCircle(LEATHER, 3.5f, at + Offset(side * r * 0.62f, 0f))
    }
    drawCircle(PAPER, r * HUB, at, alpha = if (sign == DiscSign.None) 0.8f else 1f)
    if (sign != DiscSign.None) {
        drawCircle(LEATHER, r * HUB, at, style = Stroke(2.5f))
        val s = r * HUB * 0.5f
        if (sign == DiscSign.Stop) drawRect(LEATHER, at - Offset(s * 0.8f, s * 0.8f), Size(s * 1.6f, s * 1.6f))
        else drawPath(Path().apply { moveTo(at.x - s * 0.7f, at.y - s); lineTo(at.x + s * 1.1f, at.y); lineTo(at.x - s * 0.7f, at.y + s); close() }, LEATHER)
        drawCircle(LEATHER, r, at, style = Stroke(1.5f))
        return
    }
    drawCircle(INK, r * 0.14f, at)
    for (i in 0..5) (i * PI / 3).toFloat().let { a -> drawCircle(Color(0xFF8D6C58), 2.4f, at + Offset(cos(a), sin(a)) * (r * 0.09f)) }
    drawCircle(LEATHER, r, at, style = Stroke(1.5f))
}

/** The shadow a case throws on what is behind it. */
internal fun DrawScope.drawCaseShadow(centre: Offset, height: Float, strength: Float, opened: Float) {
    if (strength <= 0) return
    // An open case stands on both halves, with the middle at its spine.
    val wide = height * (0.52f + 0.3f * opened)
    val at = centre + Offset(-height * CaseShape.WIDTH / 2 * opened, height * 0.54f)
    withTransform({ translate(at.x, at.y); scale(1f, 0.13f, Offset.Zero) }) {
        drawCircle(Brush.radialGradient(0f to INK.copy(alpha = 0.45f * strength), 1f to Color.Transparent, center = Offset.Zero, radius = wide), wide, Offset.Zero)
    }
}
