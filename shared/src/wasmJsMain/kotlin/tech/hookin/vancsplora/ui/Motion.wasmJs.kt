package tech.hookin.vancsplora.ui

import androidx.compose.runtime.Composable
import kotlinx.browser.window

@Composable
internal actual fun systemReducesMotion(): Boolean = window.matchMedia("(prefers-reduced-motion: reduce)").matches
