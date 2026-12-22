package tech.hookin.vancsplora.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.PathParser
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.theme.Palette
import kotlin.math.max

/** The app's illustrations. Decorative only, so they carry no screen reader text. */
enum class Scene { Harbour, Surf, Lanterns, Shops, Moving }

private const val W = 360f
private const val H = 200f

/**
 * Draws [scene] to fill the space. When it has to crop, [focusX] and [focusY] (0 to 1) say which
 * part to keep: 1 on both keeps the bottom right corner.
 */
@Composable
fun SceneArt(scene: Scene, modifier: Modifier = Modifier, focusX: Float = 0.5f, focusY: Float = 1f) {
    val p = Cozy.colors
    val paths = remember { PathCache() }
    Canvas(modifier.clipToBounds()) {
        val s = max(size.width / W, size.height / H)
        drawRect(p.rainSoft)
        withTransform({
            translate((size.width - W * s) * focusX, (size.height - H * s) * focusY)
            scale(s, s, Offset.Zero)
        }) {
            Pen(this, p, paths).run {
                when (scene) {
                    Scene.Harbour -> harbour()
                    Scene.Surf -> surf()
                    Scene.Lanterns -> lanterns()
                    Scene.Shops -> shops()
                    Scene.Moving -> moving()
                }
            }
        }
    }
}

private class PathCache {
    private val map = HashMap<String, Path>()
    operator fun get(d: String): Path = map.getOrPut(d) { PathParser().parsePathString(d).toPath() }
}

private class Pen(val scope: DrawScope, val p: Palette, val paths: PathCache) {
    val inkLine = if (p.isDark) lerp(p.paper, p.ink, 0.72f) else p.ink
    val far = lerp(p.rainSoft, p.rain, 0.38f)
    val mid = lerp(p.rainSoft, p.rain, 0.75f)
    val forest = if (p.isDark) Color(0xFF3B6B56) else p.cedar
    val forestDeep = lerp(forest, Color(0xFF10201A), 0.28f)
    val cream = if (p.isDark) Color(0xFFD9D0BE) else p.card

    fun fill(d: String, c: Color) = scope.drawPath(paths[d], c)
    fun ink(d: String, w: Float = 1.6f, c: Color = inkLine) =
        scope.drawPath(paths[d], c, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
    fun shape(d: String, c: Color, w: Float = 1.6f) { fill(d, c); ink(d, w) }
    fun dot(x: Float, y: Float, r: Float, c: Color) = scope.drawCircle(c, r, Offset(x, y))

    fun cedar(x: Float, base: Float, h: Float, c: Color) {
        val w = h * 0.2f
        val path = Path().apply {
            moveTo(x, base - h)
            for (i in 1..4) {
                val y = base - h + h * 0.22f * i
                val half = w * (0.35f + 0.2f * i)
                lineTo(x + half, y)
                lineTo(x + half * 0.5f, y - h * 0.02f)
            }
            lineTo(x + w * 0.12f, base - h * 0.14f); lineTo(x + w * 0.12f, base)
            lineTo(x - w * 0.12f, base); lineTo(x - w * 0.12f, base - h * 0.14f)
            for (i in 4 downTo 1) {
                val y = base - h + h * 0.22f * i
                val half = w * (0.35f + 0.2f * i)
                lineTo(x - half * 0.5f, y - h * 0.02f)
                lineTo(x - half, y)
            }
            close()
        }
        scope.drawPath(path, c)
    }

    fun rain(vararg at: Pair<Float, Float>) = at.forEach { (x, y) ->
        scope.drawLine(mid, Offset(x, y), Offset(x - 3f, y + 10f), 1.4f, StrokeCap.Round)
    }

    /** North Shore peaks over the inlet, one cabin with the light on. */
    fun harbour() {
        // Rain and peaks stay right of centre: the greeting sits top left.
        rain(258f to 60f, 276f to 42f, 306f to 54f, 324f to 70f, 338f to 46f)
        fill("M0 120 L40 104 L72 114 L122 90 L146 100 L188 64 L202 78 L218 56 L250 92 L292 84 L360 116 V200 H0 Z", far)
        fill("M0 130 Q50 108 104 122 T214 116 T300 120 T360 112 V200 H0 Z", mid)
        fill("M0 146 H360 V200 H0 Z", lerp(p.rainSoft, p.rain, 0.2f))
        ink("M30 156 H74 M102 162 H128 M18 168 H40 M146 154 H182 M70 174 H96", 1.4f, mid)
        // little ferry
        shape("M50 146 L56 154 H92 L99 146 Z", cream, 1.3f)
        shape("M62 146 V139 H86 V146 Z", cream, 1.3f)
        ink("M68 142.5 H80", 1.3f)
        // near shore
        fill("M166 200 Q196 160 258 158 T360 150 V200 Z", forest)
        cedar(228f, 168f, 58f, forestDeep); cedar(244f, 166f, 40f, forestDeep)
        cedar(332f, 160f, 76f, forestDeep); cedar(351f, 162f, 54f, forestDeep); cedar(315f, 160f, 46f, forestDeep)
        // cabin
        dot(281f, 148f, 25f, p.lantern.copy(alpha = .18f))
        shape("M262 164 V142 H300 V164 Z", cream)
        shape("M256 143 L281 123 L306 143 Z", forestDeep)
        shape("M273 145 H289 V157 H273 Z", p.lantern)
        ink("M281 145 V157", 1.3f)
        shape("M292 130 V120 H297 V135", cream, 1.3f)
        ink("M294 115 Q290 110 295 106 T295 96", 1.4f, mid)
    }

    /** A clean wave on the island's outer coast, board waiting in the sand. */
    fun surf() {
        dot(96f, 70f, 22f, p.lantern)
        fill("M0 108 L46 96 L92 104 L150 90 L188 104 H0 Z", far)
        fill("M0 104 H360 V200 H0 Z", mid)
        fill("M120 168 Q168 160 196 120 Q224 82 278 84 Q248 92 252 112 Q258 132 290 132 Q330 130 360 108 V200 H120 Z", lerp(p.rain, p.cedar, 0.25f))
        ink("M120 168 Q168 160 196 120 Q224 82 278 84 Q248 92 252 112 Q258 132 290 132 Q330 130 360 108", 1.8f, cream)
        ink("M176 164 Q214 152 232 118 M206 168 Q238 160 250 136 M244 168 Q262 164 274 148", 1.5f, cream)
        fill("M0 176 Q90 152 190 170 T360 166 V200 H0 Z", lerp(p.lanternSoft, p.card, 0.35f))
        ink("M0 174 Q90 150 190 168 T360 164", 1.6f, cream)
        shape("M50 184 Q40 130 54 96 Q68 130 60 184 Z", p.lanternSoft)
        ink("M54.5 102 V183 M46.4 150 L63 144")
        ink("M92 186 H104 M126 182 H134 M222 184 H236", 1.4f, inkLine.copy(alpha = .35f))
        ink("M140 60 Q146 54 151 60 Q156 54 162 60 M172 46 Q176 42 180 46 Q184 42 188 46", 1.5f)
    }

    /** Lanterns strung between two cedars. */
    fun lanterns() {
        fill("M0 140 L54 108 L96 128 L150 96 L206 130 L262 104 L320 132 L360 116 V200 H0 Z", far)
        fill("M0 164 Q90 146 180 158 T360 152 V200 H0 Z", forest)
        cedar(26f, 178f, 128f, forestDeep); cedar(336f, 174f, 138f, forestDeep)
        cedar(58f, 172f, 64f, forestDeep); cedar(304f, 170f, 58f, forestDeep)
        ink("M28 62 Q180 128 334 50")
        listOf(84f to 85f, 134f to 96f, 186f to 97f, 238f to 87f, 286f to 72f).forEachIndexed { i, (x, y) ->
            val r = if (i % 2 == 0) 11f else 9f
            dot(x, y + r + 5f, r * 2f, p.lantern.copy(alpha = .16f))
            val d = "M${x - r * .5f} ${y + 4f} Q${x - r * 1.5f} ${y + 4f + r} ${x - r * .5f} ${y + 4f + r * 2} H${x + r * .5f} Q${x + r * 1.5f} ${y + 4f + r} ${x + r * .5f} ${y + 4f} Z"
            shape(d, if (i % 2 == 0) p.lantern else p.lanternSoft)
            ink("M$x $y V${y + 4f} M$x ${y + 4f + r * 2} V${y + 9f + r * 2}")
        }
        person(150f, 176f, p.rain); person(168f, 178f, p.lanternSoft)
    }

    fun person(x: Float, base: Float, coat: Color) {
        shape("M${x - 6} $base L${x - 4} ${base - 20} Q$x ${base - 25} ${x + 4} ${base - 20} L${x + 6} $base Z", coat, 1.4f)
        dot(x, base - 27f, 4.2f, cream)
        ink("M${x - 4.6f} ${base - 28} Q$x ${base - 35} ${x + 4.6f} ${base - 28} Z", 1.4f)
    }

    /** A short block of shops on a wet street. */
    fun shops() {
        fill("M0 112 L60 78 L104 98 L150 70 L222 104 L284 80 L360 108 V200 H0 Z", far)
        fill("M0 172 H360 V200 H0 Z", mid)
        shop(34f, 88f, 84f, p.lanternSoft, p.lantern)
        shop(122f, 70f, 102f, cream, forest)
        shop(228f, 94f, 78f, lerp(p.cedarSoft, p.card, .3f), p.rain)
        ink("M0 172 H360")
        ink("M54 182 H92 M150 188 H202 M246 181 H280 M316 190 H336 M14 191 H28", 1.5f, cream.copy(alpha = .7f))
        ink("M332 172 V104 Q332 96 324 96"); dot(323f, 99f, 4f, p.lantern)
        person(18f, 172f, p.lantern)
    }

    fun shop(x: Float, top: Float, w: Float, wall: Color, awning: Color) {
        shape("M$x 172 V$top H${x + w} V172 Z", wall)
        ink("M${x - 3} $top H${x + w + 3}", 2.4f)
        val a = 116f
        shape("M${x + 5} $a H${x + w - 5} L${x + w - 1} ${a + 13} H${x + 1} Z", awning)
        val step = (w - 2f) / 4f
        for (i in 1..3) ink("M${x + 5 + (w - 10) / 4 * i} $a L${x + 1 + step * i} ${a + 13}", 1.3f, cream)
        shape("M${x + 8} 137 H${x + w * .58f} V161 H${x + 8} Z", lerp(p.lanternSoft, p.lantern, if (p.isDark) .55f else .18f))
        shape("M${x + w * .68f} 137 H${x + w - 8} V172 H${x + w * .68f} Z", awning)
        dot(x + w - 13f, 156f, 1.6f, cream)
    }

    /** First night in a new flat: boxes, a plant, an umbrella, the window. */
    fun moving() {
        fill("M0 0 H360 V200 H0 Z", lerp(p.lanternSoft, p.paper, .5f))
        shape("M206 24 H310 V112 H206 Z", p.rainSoft)
        fill("M207 92 L232 68 L246 80 L262 60 L284 84 L296 76 L309 88 V111 H207 Z", mid)
        fill("M207 100 Q250 88 309 98 V111 H207 Z", forest)
        ink("M206 24 H310 V112 H206 Z M258 24 V112 M200 113 H316", 2f)
        fill("M0 164 H360 V200 H0 Z", lerp(p.lanternSoft, p.lantern, .22f))
        ink("M0 164 H360")
        val box = lerp(p.lanternSoft, p.lantern, .42f)
        shape("M62 180 V122 H140 V180 Z", box); shape("M62 122 L48 108 H88 L101 122 Z", p.lanternSoft); shape("M140 122 L154 108 H114 L101 122 Z", p.lanternSoft)
        ink("M78 164 H98 M78 170 H90")
        // plant peeking out
        ink("M101 120 Q100 98 104 78 M102 104 Q84 98 80 82 Q98 84 102 104 M103 94 Q120 90 126 72 Q106 74 103 94")
        fill("M102 104 Q84 98 80 82 Q98 84 102 104 Z M103 94 Q120 90 126 72 Q106 74 103 94 Z", forest)
        shape("M158 182 V146 H208 V182 Z", box); ink("M183 146 V158 M176 158 H190")
        // umbrella
        ink("M240 124 L252 184 Q254 192 261 189", 2f)
        shape("M240 126 L229 180 Q240 174 250 178 Q246 152 240 126 Z", p.lantern)
        // lamp
        dot(330f, 96f, 30f, p.lantern.copy(alpha = .14f))
        ink("M330 100 V176 M318 177 H342", 2f); shape("M322 82 H338 L346 104 H314 Z", p.lantern)
    }
}
