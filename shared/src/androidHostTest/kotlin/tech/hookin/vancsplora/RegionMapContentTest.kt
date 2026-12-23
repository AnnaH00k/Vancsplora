package tech.hookin.vancsplora

import java.io.File
import kotlin.test.*
import kotlinx.serialization.json.*

/** Checks the shipped region outline: small enough to bundle, and land and water where people expect them. */
class RegionMapContentTest {
    private val path = "src/commonMain/composeResources/files/maps/region.json"

    private val file: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .flatMap { sequenceOf(File(it, path), File(it, "shared/$path")) }
        .first { it.isFile }

    private val doc by lazy { Json.parseToJsonElement(file.readText()).jsonObject }

    private fun JsonElement.ring() = jsonArray.map { p -> p.jsonArray.let { it[0].jsonPrimitive.double to it[1].jsonPrimitive.double } }

    private val land by lazy { doc.getValue("land").jsonArray.map { it.ring() } }
    private val lakes by lazy {
        doc.getValue("lakes").jsonArray.associate { lake ->
            lake.jsonObject.getValue("name").jsonPrimitive.content to lake.jsonObject.getValue("rings").jsonArray.map { it.ring() }
        }
    }

    /** Even-odd fill, the same rule the map uses to draw the rings. */
    private fun inside(lon: Double, lat: Double, rings: List<List<Pair<Double, Double>>>): Boolean {
        var odd = false
        rings.forEach { r ->
            r.indices.forEach { i ->
                val (x1, y1) = r[i]
                val (x2, y2) = r[(i + 1) % r.size]
                if ((y1 > lat) != (y2 > lat) && lon < (x2 - x1) * (lat - y1) / (y2 - y1) + x1) odd = !odd
            }
        }
        return odd
    }

    @Test
    fun staysSmallEnoughToBundle() = assertTrue(file.length() < 250_000, "${file.length()} bytes")

    @Test
    fun saysWhereItCameFrom() {
        assertTrue(doc.getValue("licence").jsonPrimitive.content.contains("OpenStreetMap"))
        assertEquals(listOf(-126.2, 48.2, -120.4, 50.6), doc.getValue("bbox").jsonArray.map { it.jsonPrimitive.double })
    }

    @Test
    fun everyPointIsInsideTheBox() = (land + lakes.values.flatten()).flatten().forEach { (lon, lat) ->
        assertTrue(lon in -126.2..-120.4 && lat in 48.2..50.6, "$lon,$lat")
    }

    @Test
    fun landAndWaterAreWherePeopleExpect() {
        val onLand = mapOf(
            "downtown" to (-123.12 to 49.282), "Stanley Park" to (-123.145 to 49.302),
            "Bowen Island" to (-123.36 to 49.38), "Salt Spring Island" to (-123.50 to 48.80),
            "Granville Island" to (-123.134 to 49.2705), "Tofino" to (-125.906 to 49.153), "Whistler" to (-122.957 to 50.116),
        )
        val inWater = mapOf(
            "English Bay" to (-123.19 to 49.29), "Strait of Georgia" to (-123.5 to 49.2),
            "Burrard Inlet" to (-123.06 to 49.297), "Indian Arm" to (-122.875 to 49.38),
            "Howe Sound" to (-123.30 to 49.45), "False Creek" to (-123.115 to 49.2722),
        )
        onLand.forEach { (name, p) -> assertTrue(inside(p.first, p.second, land), name) }
        inWater.forEach { (name, p) -> assertFalse(inside(p.first, p.second, land), name) }
    }

    @Test
    fun bigLakesAreThere() {
        assertTrue(inside(-121.826, 49.529, lakes.getValue("Harrison Lake")))
        assertTrue(inside(-122.534, 49.447, lakes.getValue("Pitt Lake")))
    }
}
