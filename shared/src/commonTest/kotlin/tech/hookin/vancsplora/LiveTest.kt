package tech.hookin.vancsplora

import com.russhwolf.settings.Settings
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import tech.hookin.vancsplora.data.Live
import tech.hookin.vancsplora.data.Saved
import tech.hookin.vancsplora.model.GeoPoint

internal class MemorySettings(private val map: MutableMap<String, Any> = mutableMapOf()) : Settings {
    /** Like a browser at its limit. */
    var full = false
    override val keys get() = map.keys
    override val size get() = map.size
    override fun clear() = map.clear()
    override fun remove(key: String) { map.remove(key) }
    override fun hasKey(key: String) = key in map
    override fun putInt(key: String, value: Int) { map[key] = value }
    override fun getInt(key: String, defaultValue: Int) = map[key] as? Int ?: defaultValue
    override fun getIntOrNull(key: String) = map[key] as? Int
    override fun putLong(key: String, value: Long) { map[key] = value }
    override fun getLong(key: String, defaultValue: Long) = map[key] as? Long ?: defaultValue
    override fun getLongOrNull(key: String) = map[key] as? Long
    override fun putString(key: String, value: String) { check(!full) { "The storage is full" }; map[key] = value }
    override fun getString(key: String, defaultValue: String) = map[key] as? String ?: defaultValue
    override fun getStringOrNull(key: String) = map[key] as? String
    override fun putFloat(key: String, value: Float) { map[key] = value }
    override fun getFloat(key: String, defaultValue: Float) = map[key] as? Float ?: defaultValue
    override fun getFloatOrNull(key: String) = map[key] as? Float
    override fun putDouble(key: String, value: Double) { map[key] = value }
    override fun getDouble(key: String, defaultValue: Double) = map[key] as? Double ?: defaultValue
    override fun getDoubleOrNull(key: String) = map[key] as? Double
    override fun putBoolean(key: String, value: Boolean) { map[key] = value }
    override fun getBoolean(key: String, defaultValue: Boolean) = map[key] as? Boolean ?: defaultValue
    override fun getBooleanOrNull(key: String) = map[key] as? Boolean
}

class LiveTest {
    private val weather = """{"temperature":6.0,"sky":"Rain","high":8,"low":3,"updated":"2026-12-20T18:00:00Z","source":"test"}"""

    @Test
    fun keepsTheLastAnswerForWhenTheServerIsAway() = runTest {
        val settings = MemorySettings()
        var up = true
        val http = HttpClient(MockEngine { if (up) respond(weather) else respond("", HttpStatusCode.BadGateway) })
        val live = Live(http, settings, "http://test")
        assertEquals(false, live.weather()?.saved)
        up = false
        val kept = live.weather()
        assertEquals(true, kept?.saved)
        assertEquals(6.0, kept?.value?.temperature)
    }

    @Test
    fun badAnswersAreIgnored() = runTest {
        val live = Live(HttpClient(MockEngine { respond("<html>") }), MemorySettings(), "http://test")
        assertNull(live.weather())
        assertNull(live.places("bike", null, null))
    }

    @Test
    fun titlesAreAskedPageByPageAndNotKept() = runTest {
        val settings = MemorySettings()
        val asked = mutableListOf<String>()
        val http = HttpClient(MockEngine { request ->
            asked += request.url.toString()
            respond("""{"total":1,"page":2,"pages":2,"items":[{"id":"series-77236","kind":"Series","name":"A Discovery of Witches","year":2018,"link":"https://example.org","offers":{"stream":[{"name":"Shudder","through":["Amazon"]}]}},{"id":"movie-1","kind":"Movie","name":"Witches","link":"https://example.org"}]}""")
        })
        val page = Live(http, settings, "http://test").titles(" discovery witches ", 2)
        assertEquals("http://test/v1/titles?q=discovery+witches&page=2", asked.single())
        assertEquals(listOf("Amazon"), page?.items?.first()?.offers?.stream?.single()?.through)
        assertNull(page?.items?.last()?.offers)
        assertEquals(0, settings.size)
    }

    @Test
    fun placesNearSendOnlyTheSnappedPoint() = runTest {
        val asked = mutableListOf<String>()
        val http = HttpClient(MockEngine { request ->
            asked += request.url.toString()
            respond("""{"total":0,"items":[]}""")
        })
        val live = Live(http, MemorySettings(), "http://test")
        assertEquals(0, live.places("", null, null, near = GeoPoint(49.268123, -123.154987))?.total)
        val near = asked.single().substringAfter("near=").substringBefore('&').replace("%2C", ",")
        assertEquals("49.270,-123.155", near)
        assertFalse("49.268" in asked.single(), asked.single())
        live.places("bike", null, null)
        assertFalse("near" in asked.last())
    }

    @Test
    fun geocodeAsksTheServerEveryTime() = runTest {
        val asked = mutableListOf<String>()
        var up = true
        val http = HttpClient(MockEngine { request ->
            asked += request.url.encodedPathAndQuery
            if (up) respond("""[{"label":"800 Robson Street, Vancouver","point":{"lat":49.2807,"lon":-123.1237}}]""")
            else respond("", HttpStatusCode.BadGateway)
        })
        val live = Live(http, MemorySettings(), "http://test")
        assertEquals("800 Robson Street, Vancouver", live.geocode(" 800 Robson Street ")?.single()?.label)
        assertEquals("/v1/geocode?q=800+Robson+Street", asked.single())
        up = false
        assertNull(live.geocode("800 Robson Street"))
        assertEquals(2, asked.size)
        assertNull(live.geocode("  "))
        assertEquals(2, asked.size)
    }

    @Test
    fun theIntroIsRememberedUntilReplayed() {
        val settings = MemorySettings()
        assertFalse(Saved(settings).introSeen)
        Saved(settings).finishIntro()
        assertTrue(Saved(settings).introSeen)
        Saved(settings).replayIntro()
        assertFalse(Saved(settings).introSeen)
    }
}
