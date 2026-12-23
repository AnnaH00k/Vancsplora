package tech.hookin.vancsplora

import java.io.File
import kotlin.math.abs
import kotlin.test.*
import kotlinx.serialization.json.*
import tech.hookin.vancsplora.ui.map.Streets

/** Checks the shipped street layer: small enough to bundle, inside Metro Vancouver, and the roads people know. */
class StreetsContentTest {
    private fun map(name: String): File = "src/commonMain/composeResources/files/maps/$name".let { path ->
        generateSequence(File("").absoluteFile) { it.parentFile }.flatMap { sequenceOf(File(it, path), File(it, "shared/$path")) }.first { it.isFile }
    }

    private val file = map("streets.json")

    private val doc by lazy { Json.parseToJsonElement(file.readText()).jsonObject }

    private fun JsonElement.points() = jsonArray.map { p -> p.jsonArray.let { it[0].jsonPrimitive.double to it[1].jsonPrimitive.double } }

    private val roads by lazy { doc.getValue("roads").jsonArray.map { it.jsonObject } }
    private val parks by lazy { doc.getValue("parks").jsonArray.map { it.points() } }
    private val water by lazy { doc.getValue("water").jsonArray.map { it.points() } }

    private fun inside(lon: Double, lat: Double, rings: List<List<Pair<Double, Double>>>) = rings.any { r ->
        var odd = false
        r.indices.forEach { i ->
            val (x1, y1) = r[i]
            val (x2, y2) = r[(i + 1) % r.size]
            if ((y1 > lat) != (y2 > lat) && lon < (x2 - x1) * (lat - y1) / (y2 - y1) + x1) odd = !odd
        }
        odd
    }

    @Test
    fun staysSmallEnoughToBundle() = assertTrue(file.length() < 600_000, "${file.length()} bytes")

    @Test
    fun smallStreetsAreReadWhereTheyBelong() {
        val bytes = map("small-streets.bin").readBytes()
        assertTrue(bytes.size < 600_000, "${bytes.size} bytes")
        val lines = Streets.parseSmall(bytes)
        assertTrue(lines.size > 40_000 && lines.all { it.size >= 4 })
        // A few long ones at the edge run on past the box they were asked for.
        lines.forEach { line ->
            for (i in line.indices step 2) assertTrue(line[i] in Streets.x(-123.45)..Streets.x(-122.25) && line[i + 1] in Streets.y(49.50)..Streets.y(48.90))
        }
        fun around(lat: Double, lon: Double) = lines.count { line ->
            line.indices.step(2).any { abs(line[it] - Streets.x(lon)) < 0.003 && abs(line[it + 1] - Streets.y(lat)) < 0.003 }
        }
        assertTrue(around(49.279, -123.088) > 20, "Strathcona")
        assertTrue(around(49.163, -123.150) > 20, "Richmond")
        assertEquals(0, around(49.25, -123.33), "the Strait of Georgia")
    }

    @Test
    fun smallStreetsUnderstandLongStepsAndBothDirections() {
        // One street of two points: 300 east and 1 south of the corner, then 2 west and 64 north.
        val line = Streets.parseSmall(byteArrayOf(1, 2, 0xD8.toByte(), 4, 1, 3, 0x80.toByte(), 1)).single()
        assertContentEquals(floatArrayOf(Streets.x(-123.347), Streets.y(48.98999), Streets.x(-123.34702), Streets.y(48.99063)), line)
    }

    @Test
    fun saysWhereItCameFrom() {
        assertTrue(doc.getValue("licence").jsonPrimitive.content.contains("OpenStreetMap"))
        assertTrue(doc.getValue("source").jsonPrimitive.content.contains("OpenStreetMap"))
    }

    @Test
    fun everyPointIsInsideTheBox() {
        val all = roads.flatMap { it.getValue("line").points() } + parks.flatten() + water.flatten()
        assertTrue(all.size > 5_000)
        all.forEach { (lon, lat) -> assertTrue(lon in -123.30..-122.45 && lat in 49.00..49.40, "$lon,$lat") }
    }

    @Test
    fun roadsHaveRanksAndLines() {
        roads.forEach { road ->
            assertTrue(road.getValue("rank").jsonPrimitive.int in 1..4)
            assertTrue(road.getValue("line").jsonArray.size >= 2)
        }
        val ranks = roads.map { it.getValue("rank").jsonPrimitive.int }.toSet()
        assertTrue(setOf(1, 2, 3).all { it in ranks }, "$ranks")
    }

    @Test
    fun theRoadsPeopleKnowAreThere() {
        val names = roads.mapNotNull { it["name"]?.jsonPrimitive?.content }.toSet()
        listOf("Trans-Canada Highway", "Kingsway", "Lougheed Highway", "King George Boulevard", "Knight Street").forEach {
            assertTrue(it in names, it)
        }
    }

    @Test
    fun parksAndRiversAreWherePeopleExpect() {
        assertTrue(inside(-123.140, 49.302, parks), "Stanley Park")
        assertTrue(inside(-123.125, 49.270, water), "False Creek")
        assertTrue(inside(-123.10, 49.112, water), "Fraser River, main arm")
        assertTrue(inside(-122.905, 49.200, water), "Fraser River at New Westminster")
        assertFalse(inside(-123.12, 49.282, water), "downtown")
    }
}
