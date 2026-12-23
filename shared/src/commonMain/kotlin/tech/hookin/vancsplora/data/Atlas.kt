package tech.hookin.vancsplora.data

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.russhwolf.settings.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tech.hookin.vancsplora.model.Api
import tech.hookin.vancsplora.model.Catalogue
import tech.hookin.vancsplora.model.Trip

val LocalAtlas = staticCompositionLocalOf<Atlas> { error("App provides it") }

/** Our ideas and trips: what the app came with, or what the server sent since, whichever has the higher version. */
class Atlas(private val live: Live, private val settings: Settings = Settings()) {
    private var newer by mutableStateOf<Catalogue?>(null)

    /** Null for the moment it takes to read it. */
    @Composable
    fun current(): Catalogue? = newer ?: Bundled.catalogue.current()

    @Composable
    fun trips(): List<Trip>? = current()?.trips

    /** Takes out what was kept, then asks the server for something newer. */
    suspend fun refresh() {
        val shipped = Bundled.catalogue.load()
        val kept = settings.getStringOrNull(KEY)?.let { withContext(Dispatchers.Default) { decode(it) } }
        // An update of the app can bring newer content than the server sent before it.
        if (kept != null && kept.version > shipped.version) newer = kept else settings.remove(KEY)
        val text = live.catalogue(have = newer?.version ?: shipped.version) ?: return
        val sent = withContext(Dispatchers.Default) { decode(text) } ?: return
        if (sent.version <= (newer?.version ?: shipped.version) || sent.ideas.isEmpty() || sent.trips.isEmpty()) return
        newer = sent
        try {
            settings.putString(KEY, text)
        } catch (_: Throwable) {
            // Browsers cap storage. Then it is asked for again next time.
        }
    }

    private fun decode(text: String): Catalogue? = runCatching { Api.json.decodeFromString(Catalogue.serializer(), text) }.getOrNull()

    private companion object { const val KEY = "catalogue" }
}
