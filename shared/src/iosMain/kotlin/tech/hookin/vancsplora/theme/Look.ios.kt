package tech.hookin.vancsplora.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.uikit.LocalUIViewController
import platform.UIKit.UIUserInterfaceStyle

/** Set on the window, because the clock and battery icons do not listen to a page inside it. */
@Composable
internal actual fun SystemFollows(look: Look, dark: Boolean) {
    val page = LocalUIViewController.current
    LaunchedEffect(page, look) {
        // Right after the start the page may not be in its window yet.
        while (page.view.window == null) withFrameNanos {}
        page.view.window?.overrideUserInterfaceStyle = when (look) {
            Look.System -> UIUserInterfaceStyle.UIUserInterfaceStyleUnspecified
            Look.Light -> UIUserInterfaceStyle.UIUserInterfaceStyleLight
            Look.Dark -> UIUserInterfaceStyle.UIUserInterfaceStyleDark
        }
    }
}
