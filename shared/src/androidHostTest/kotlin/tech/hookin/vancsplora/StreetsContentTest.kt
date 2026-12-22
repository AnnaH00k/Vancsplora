package tech.hookin.vancsplora

import java.io.File
import kotlin.test.*
import kotlinx.serialization.json.*

/** Checks the shipped street layer: small enough to bundle, inside Metro Vancouver, and the roads people know. */
class StreetsContentTest {
    private val path = "src/commonMain/composeResources/files/maps/streets.json"

    private val file: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .flatMap { sequenceOf(File(it, path), File(it, "shared/$path")) }
        .first { it.isFile }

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
