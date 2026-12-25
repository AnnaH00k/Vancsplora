package tech.hookin.vancsplora

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import kotlin.math.abs
import kotlin.test.*
import tech.hookin.vancsplora.ui.shelf.CaseShape
import tech.hookin.vancsplora.ui.shelf.Disc
import tech.hookin.vancsplora.ui.shelf.disc
import tech.hookin.vancsplora.ui.shelf.growing
import tech.hookin.vancsplora.ui.trailerPage
import tech.hookin.vancsplora.ui.shelf.Side
import tech.hookin.vancsplora.ui.Tilting

class CaseGeometryTest {
    private fun case(yaw: Float, pitch: Float = 0f, open: Float = 0f) = CaseShape(130f, 184f, 19f, yaw, pitch, open)
    private fun near(a: Offset, b: Offset, by: Float = 0.05f) = assertTrue(abs(a.x - b.x) < by && abs(a.y - b.y) < by, "$a is not $b")
    private fun CaseShape.shown() = listOf("front" to front, "back" to back, "spine" to spine, "edge" to edge, "top" to top, "bottom" to bottom).filter { it.second.isSeen }.map { it.first }.toSet()

    @Test
    fun turningShowsOneSideAfterTheOther() {
        assertEquals(setOf("front"), case(0f).shown())
        assertEquals(setOf("spine"), case(90f).shown())
        assertEquals(setOf("back"), case(180f).shown())
        assertEquals(setOf("edge"), case(-90f).shown())
        assertEquals(setOf("front", "spine"), case(45f).shown())
        assertEquals(setOf("front", "edge"), case(-45f).shown())
        assertEquals(setOf("front", "top"), case(0f, -25f).shown() )
        assertEquals(setOf("front", "bottom"), case(0f, 25f).shown())
    }

    @Test
    fun theDrawingLandsWhereTheSideIsSeen() {
        val centre = Offset(300f, 200f)
        for (yaw in listOf(0f, 30f, 77f, -60f, 200f)) for (side: Side in case(yaw, 12f, 40f).let { listOf(it.front, it.spine, it.back, it.cover, it.inside, it.top) }) {
            val m = side.matrix(130f, 184f, centre)
            for ((u, v) in listOf(0f to 0f, 1f to 0f, 1f to 1f, 0f to 1f, 0.3f to 0.8f)) near(m.map(Offset(130 * u, 184 * v)), side.seen(u, v) + centre)
        }
    }

    @Test
    fun theSpineReadsFromBackToFront() {
        // As with a real case: the front cover follows to the right of the spine.
        val spine = case(90f).spine
        assertTrue(spine.seen(0f, 0f).x < spine.seen(1f, 0f).x)
        assertTrue(spine.seen(0f, 0f).y < spine.seen(0f, 1f).y)
    }

    @Test
    fun theCoverSwingsToTheLeft() {
        val shut = case(0f)
        near(shut.front.seen(1f, 1f), shut.cover.seen(1f, 1f))
        assertTrue(shut.cover.isSeen && !shut.inside.isSeen)
        val open = case(0f, open = 150f)
        assertTrue(open.inside.isSeen && !open.cover.isSeen)
        assertTrue(open.cover.seen(1f, 0f).x < open.front.seen(0f, 0f).x)
    }

    @Test
    fun theDiscIsInTheHalfThatStays() {
        val centre = Offset(300f, 200f)
        val disc = case(0f, open = 158f).disc(centre)
        near(centre, disc.at)
        assertTrue(centre in disc && centre + Offset(0f, 50f) in disc)
        // The corners of its half and the page on the left are not the disc.
        assertFalse(centre + Offset(-60f, -85f) in disc)
        assertFalse(centre + Offset(-120f, 0f) in disc)
    }

    @Test
    fun theTrailerGrowsOutOfTheDisc() {
        val disc = Disc(Offset(300f, 600f), 80f)
        val to = Rect(0f, 100f, 390f, 319f)
        val spot = growing(disc, to, 0f)
        near(disc.at, Offset((spot.left + spot.right) / 2, (spot.top + spot.bottom) / 2))
        assertTrue(spot.width < disc.radius && abs(spot.topLeftCornerRadius.x - spot.width / 2) < 0.01f, "$spot")
        assertEquals(RoundRect(to, CornerRadius.Zero), growing(disc, to, 1f))
        val sizes = (0..10).map { growing(disc, to, it / 10f).width }
        assertEquals(sizes.sorted(), sizes)
    }

    @Test
    fun thePageOfThePlayerTakesOnlyKeys() {
        val page = trailerPage(listOf("M7lc1UVf-VE", "\"];alert(1)//"), "Sorry <you>", "Go")
        assertTrue("var videos = [\"M7lc1UVf-VE\"]" in page && "watch?v=M7lc1UVf-VE" in page)
        assertFalse("alert" in page || "<you>" in page)
    }

    @Test
    fun howeverSomeoneHoldsThePhoneIsLevel() {
        val tilting = Tilting()
        assertEquals(Offset.Zero, tilting.feel(0.1f, -0.8f, 0f))
        val turned = tilting.feel(0.3f, -0.8f, 0.016f)
        assertTrue(turned.x > 0.1f && abs(turned.y) < 0.01f, "$turned")
        // Held like that for a while, it is level again.
        var now = turned
        repeat(1_500) { now = tilting.feel(0.3f, -0.8f, 0.016f) }
        assertTrue(abs(now.x) < 0.02f, "$now")
        // On a table nothing moves, however the sensor trembles.
        val calm = tilting.feel(0.3f, -0.8f, 0.016f)
        repeat(100) { assertEquals(calm, tilting.feel(0.3f + (it % 2) * 0.0004f, -0.8f, 0.016f)) }
        repeat(200) { now = tilting.feel(9f, 9f, 0.016f) }
        assertTrue(now.x <= 1f && now.y <= 1f)
        assertEquals(now, tilting.feel(Float.NaN, 0f, 0.016f))
    }
}
