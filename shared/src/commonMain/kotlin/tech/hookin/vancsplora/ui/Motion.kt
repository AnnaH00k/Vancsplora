package tech.hookin.vancsplora.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * True when the device asks for less motion. Then nothing travels or draws itself: everything is shown where it
 * ends up. Provided once in App, read wherever something moves.
 */
val LocalReduceMotion = staticCompositionLocalOf { false }

/** The device's own setting: animations off on Android, Reduce Motion on iOS, prefers-reduced-motion on the web. */
@Composable
internal expect fun systemReducesMotion(): Boolean
