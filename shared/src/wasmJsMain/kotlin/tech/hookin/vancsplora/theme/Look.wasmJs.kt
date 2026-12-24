package tech.hookin.vancsplora.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

@Composable
internal actual fun SystemFollows(look: Look, dark: Boolean) = LaunchedEffect(look, dark) { dressPage(look.name, dark) }

/** The styles in index.html go by data-look. look.js sets it too, before the app has loaded. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun dressPage(look: String, dark: Boolean): Unit = js("""{
    document.documentElement.dataset.look = look;
    document.querySelectorAll('meta[name="theme-color"]').forEach(it => { it.content = dark ? '#240403' : '#EADBBE'; });
}""")
