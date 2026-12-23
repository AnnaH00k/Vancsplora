package tech.hookin.vancsplora

import java.io.File
import kotlin.test.*
import tech.hookin.vancsplora.model.GeoPoint
import tech.hookin.vancsplora.ui.map.readWorld

/** Checks the shipped coasts of the world: small, whole, and land where people expect it. */
class WorldContentTest {
    private val path = "src/commonMain/composeResources/files/maps/world.txt"
    private val file: File = generateSequence(File("").absoluteFile) { it.parentFile }.flatMap { sequenceOf(File(it, path), File(it, "shared/$path")) }.first { it.isFile }
    private val rings = readWorld(file.readText())

    private fun onLand(lat: Double, lon: Double) = rings.count { ring ->
        ring.indices.count { i ->
            val (a, b) = ring[i] to ring[(i + 1) % ring.size]
            (a.lat > lat) != (b.lat > lat) && lon < (b.lon - a.lon) * (lat - a.lat) / (b.lat - a.lat) + a.lon
        } % 2 == 1
    } % 2 == 1

    @Test
    fun staysSmallEnoughToBundle() = assertTrue(file.length() < 40_000, "${file.length()} bytes")

    @Test
    fun everyPointIsOnEarth() = rings.flatten().forEach { p: GeoPoint -> assertTrue(p.lat in -60.0..84.0 && p.lon in -180.0..180.0, "$p") }

    @Test
    fun landAndSeaAreWhereTheyBelong() {
        listOf("Berlin" to (52.5 to 13.4), "Kamloops" to (50.7 to -120.3), "Toronto" to (44.5 to -79.0), "Alice Springs" to (-23.7 to 133.9)).forEach { (name, at) -> assertTrue(onLand(at.first, at.second), name) }
        listOf("Atlantic" to (45.0 to -35.0), "Pacific" to (45.0 to -140.0), "North Sea" to (56.0 to 3.0)).forEach { (name, at) -> assertFalse(onLand(at.first, at.second), name) }
    }
}
