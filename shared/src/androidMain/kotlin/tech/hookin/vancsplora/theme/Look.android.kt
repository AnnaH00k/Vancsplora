package tech.hookin.vancsplora.theme

import android.app.UiModeManager
import android.graphics.Color
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.LocalActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

/** What [enableEdgeToEdge] puts behind the navigation buttons by itself. */
private val lightScrim = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
private val darkScrim = Color.argb(0x80, 0x1b, 0x1b, 0x1b)

@Composable
internal actual fun SystemFollows(look: Look, dark: Boolean) {
    val activity = LocalActivity.current as? ComponentActivity ?: return
    LaunchedEffect(activity, dark) {
        activity.enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
            navigationBarStyle = SystemBarStyle.auto(lightScrim, darkScrim) { dark },
        )
    }
    // Android remembers this, so the first moment of the next start has the right colour too. Older versions cannot.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) LaunchedEffect(activity, look) {
        activity.getSystemService(UiModeManager::class.java).setApplicationNightMode(
            when (look) {
                Look.System -> UiModeManager.MODE_NIGHT_AUTO
                Look.Light -> UiModeManager.MODE_NIGHT_NO
                Look.Dark -> UiModeManager.MODE_NIGHT_YES
            },
        )
    }
}
