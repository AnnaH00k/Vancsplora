package tech.hookin.vancsplora.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset

/** Browsers ask a question before they tell this, and a shelf is not worth one. */
@Composable
internal actual fun rememberTilt(on: Boolean): State<Offset> = remember { mutableStateOf(Offset.Zero) }
