package tech.hookin.vancsplora.ui.shelf

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Matrix
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** A point or a direction in the room: x to the right, y down, z towards the reader. */
internal data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Float) = Vec3(x * k, y * k, z * k)
    fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    val length: Float get() = sqrt(x * x + y * y + z * z)
}

/**
 * One flat side of a case somewhere in the room. [corner] is where its drawing begins, top left as seen from outside,
 * and [across] and [down] are its whole edges. A drawing [width] by [height] is laid onto it by [matrix].
 */
internal class Side(val corner: Vec3, val across: Vec3, val down: Vec3, private val eye: Float) {
    /** Where a point of the side, each from 0 to 1, is seen on the screen, measured from the middle of the case. */
    fun seen(u: Float, v: Float): Offset {
        val p = corner + across * u + down * v
        val k = eye / (eye - p.z)
        return Offset(p.x * k, p.y * k)
    }

    /** Whether its outside is turned to the reader. Seen from behind, its corners run the other way round. */
    val isSeen: Boolean
        get() {
            val (a, b, c) = Triple(seen(0f, 0f), seen(1f, 0f), seen(0f, 1f))
            return (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x) > 0.5f
        }

    /** 1 when it looks straight at a lamp that stands above the reader's left shoulder, 0 when it looks away. */
    val light: Float
        get() {
            val n = across.cross(down)
            return if (n.length == 0f) 0f else ((n.x * LAMP.x + n.y * LAMP.y + n.z * LAMP.z) / n.length).coerceIn(0f, 1f)
        }

    /**
     * Lays a drawing of [width] by [height] onto this side, with the middle of the case at [centre]. Perspective needs no
     * equations here: a point (u, v) of the side is seen at p.xy / (1 - p.z / eye), and p grows evenly with u and v.
     */
    fun matrix(width: Float, height: Float, centre: Offset): Matrix {
        val (u, v) = across * (1 / width) to down * (1 / height)
        fun depth(p: Vec3) = -p.z / eye
        val m = Matrix()
        m.values[Matrix.ScaleX] = u.x + centre.x * depth(u)
        m.values[Matrix.SkewY] = u.y + centre.y * depth(u)
        m.values[Matrix.Perspective0] = depth(u)
        m.values[Matrix.SkewX] = v.x + centre.x * depth(v)
        m.values[Matrix.ScaleY] = v.y + centre.y * depth(v)
        m.values[Matrix.Perspective1] = depth(v)
        val w = 1 + depth(corner)
        m.values[Matrix.TranslateX] = corner.x + centre.x * w
        m.values[Matrix.TranslateY] = corner.y + centre.y * w
        m.values[Matrix.Perspective2] = w
        return m
    }

    private companion object {
        val LAMP = Vec3(-0.32f, -0.42f, 0.85f)
    }
}

/**
 * A DVD case of [width], [height] and [depth] pixels, turned by [yaw] and [pitch] degrees, with its cover opened by [open]
 * degrees. At yaw 0 it shows its front, at 90 its spine, at 180 its back.
 */
internal class CaseShape(private val width: Float, private val height: Float, private val depth: Float, yaw: Float, pitch: Float, val open: Float = 0f) {
    private val eye = height * EYE
    private val yawR = yaw * PI.toFloat() / 180
    private val pitchR = pitch * PI.toFloat() / 180

    private fun turned(p: Vec3): Vec3 {
        val x = p.x * cos(yawR) + p.z * sin(yawR)
        val z = -p.x * sin(yawR) + p.z * cos(yawR)
        return Vec3(x, p.y * cos(pitchR) - z * sin(pitchR), p.y * sin(pitchR) + z * cos(pitchR))
    }

    private fun side(corner: Vec3, across: Vec3, down: Vec3) = Side(turned(corner), turned(across), turned(down), eye)

    private val w = width / 2
    private val h = height / 2
    private val d = depth / 2
    private val tall = Vec3(0f, height, 0f)

    val front = side(Vec3(-w, -h, d), Vec3(width, 0f, 0f), tall)
    val back = side(Vec3(w, -h, -d), Vec3(-width, 0f, 0f), tall)
    val spine = side(Vec3(-w, -h, -d), Vec3(0f, 0f, depth), tall)
    val edge = side(Vec3(w, -h, d), Vec3(0f, 0f, -depth), tall)
    val top = side(Vec3(-w, -h, -d), Vec3(width, 0f, 0f), Vec3(0f, 0f, depth))
    val bottom = side(Vec3(-w, h, d), Vec3(width, 0f, 0f), Vec3(0f, 0f, -depth))

    // The cover hangs on the left edge of the front and swings towards the reader.
    private val swing = Vec3(width * cos(open * PI.toFloat() / 180), 0f, width * sin(open * PI.toFloat() / 180))
    val cover = side(Vec3(-w, -h, d), swing, tall)
    val inside = side(Vec3(-w, -h, d) + swing, swing * -1f, tall)

    companion object {
        /** How far away the reader is, in heights of a case. Nearer looks more dramatic, and bends more. */
        const val EYE = 4.2f
        /** A real DVD case is 130 by 184 by 14 millimetres. This one is as thick as a video tape, so that its spine can be read and tapped. */
        const val WIDTH = 130f / 184
        const val DEPTH = 30f / 184
    }
}
