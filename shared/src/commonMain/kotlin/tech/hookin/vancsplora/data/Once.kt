package tech.hookin.vancsplora.data

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Something shipped with the app that is read the first time it is needed, away from the thread that draws the screen. */
class Once<T : Any>(private val read: suspend () -> T) {
    private val reading = Mutex()
    private var cached: T? = null

    /** Whoever asks while it is being read waits for that one reading. */
    suspend fun load(): T = cached ?: reading.withLock { cached ?: withContext(Dispatchers.Default) { read() }.also { cached = it } }

    /** Null for the moment it takes to read it the first time. */
    @Composable
    fun current(): T? {
        val value by produceState(cached, this) { value = load() }
        return value
    }
}
