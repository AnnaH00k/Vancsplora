package tech.hookin.vancsplora.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable

/** Whether the app is light or dark. Until someone chooses, it follows the device. */
enum class Look { System, Light, Dark }

@Composable
fun Look.isDark(): Boolean = when (this) {
    Look.System -> isSystemInDarkTheme()
    Look.Light -> false
    Look.Dark -> true
}

/**
 * Has what the system draws around the app follow [look]: the clock and battery icons, the keyboard, on the web the page
 * itself. Otherwise they would be dark on dark. [dark] is what [look] comes to just now.
 */
@Composable
internal expect fun SystemFollows(look: Look, dark: Boolean)
