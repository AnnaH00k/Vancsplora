@file:OptIn(ExperimentalWasmJsInterop::class)

package tech.hookin.vancsplora.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.HtmlElementView
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLIFrameElement
import org.w3c.dom.MessageEvent
import org.w3c.dom.events.Event
import tech.hookin.vancsplora.model.Api
import tech.hookin.vancsplora.screens.Quiet
import tech.hookin.vancsplora.theme.Cozy

/**
 * The page of the website lets no foreign script in, also not YouTube's. So the player stands alone in its frame, and
 * says in messages when a video does not play.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal actual fun Trailer(videos: List<String>, sorry: String, link: String, modifier: Modifier) {
    val keys = remember(videos) { videos.filter(Api.TRAILER_KEY::matches) }
    var at by remember(keys) { mutableIntStateOf(0) }
    var frame by remember { mutableStateOf<HTMLIFrameElement?>(null) }
    DisposableEffect(frame, keys) {
        val listener: (Event) -> Unit = { event ->
            val message = event as? MessageEvent
            if (message?.origin == PLAYER && "\"event\":\"onError\"" in words(message)) at++
        }
        window.addEventListener("message", listener)
        onDispose { window.removeEventListener("message", listener) }
    }
    if (at < keys.size) HtmlElementView(
        factory = {
            (document.createElement("iframe") as HTMLIFrameElement).apply {
                setAttribute("allow", "autoplay; encrypted-media; fullscreen; picture-in-picture")
                // The website itself tells nobody where someone comes from, but YouTube does not play without it.
                setAttribute("referrerpolicy", "strict-origin-when-cross-origin")
                title = "YouTube"
                style.border = "0"
                style.width = "100%"
                style.height = "100%"
                addEventListener("load") { listen(this) }
                frame = this
            }
        },
        modifier = modifier,
        update = { "$PLAYER/embed/${keys[at]}?autoplay=1&playsinline=1&rel=0&enablejsapi=1&origin=${window.location.origin}".let { url -> if (it.src != url) it.src = url } },
        onRelease = { it.src = "about:blank"; frame = null },
    ) else Column(modifier.background(Cozy.colors.paper).padding(16.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Quiet(sorry)
        keys.firstOrNull()?.let { LinkAction(link, atYouTube(it)) }
    }
}

/** From then on the player reports what happens. */
private fun listen(frame: HTMLIFrameElement) { frame.contentWindow?.postMessage("""{"event":"listening","id":1,"channel":"widget"}""".toJsString(), PLAYER) }

private fun words(message: MessageEvent): String = js("typeof message.data === 'string' ? message.data : ''")
