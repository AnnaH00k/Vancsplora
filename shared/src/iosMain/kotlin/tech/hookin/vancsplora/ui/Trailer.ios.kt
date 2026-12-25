package tech.hookin.vancsplora.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import platform.CoreGraphics.CGRectZero
import platform.Foundation.NSBundle
import platform.Foundation.NSURL
import platform.UIKit.UIColor
import platform.WebKit.WKAudiovisualMediaTypeNone
import platform.WebKit.WKNavigationAction
import platform.WebKit.WKNavigationActionPolicy
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.WebKit.WKWebsiteDataStore
import platform.darwin.NSObject

@OptIn(ExperimentalForeignApi::class, ExperimentalComposeUiApi::class)
@Composable
internal actual fun Trailer(videos: List<String>, sorry: String, link: String, modifier: Modifier) {
    val open by rememberUpdatedState(rememberBrowser())
    // The view does not hold on to it by itself.
    val doorman = remember { Doorman { open(it) } }
    UIKitView(
        factory = {
            val setup = WKWebViewConfiguration().apply {
                allowsInlineMediaPlayback = true
                // The tap on the disc was the question. A second tap would only be in the way.
                mediaTypesRequiringUserActionForPlayback = WKAudiovisualMediaTypeNone
                // What the player leaves behind is forgotten with it.
                websiteDataStore = WKWebsiteDataStore.nonPersistentDataStore()
            }
            WKWebView(CGRectZero.readValue(), setup).apply {
                val dark = UIColor(red = 36 / 255.0, green = 4 / 255.0, blue = 3 / 255.0, alpha = 1.0)
                setOpaque(false)
                backgroundColor = dark
                scrollView.backgroundColor = dark
                scrollView.scrollEnabled = false
                navigationDelegate = doorman
                // YouTube wants to know which app this is, and does not play without it.
                loadHTMLString(trailerPage(videos, sorry, link), NSURL(string = doorman.home))
            }
        },
        modifier = modifier,
        onRelease = {
            it.navigationDelegate = null
            it.stopLoading()
            // Otherwise the sound can go on for a moment.
            it.loadHTMLString("", null)
        },
        // The player gets its touches at once, and a screen reader can go into it.
        properties = UIKitInteropProperties(interactionMode = UIKitInteropInteractionMode.NonCooperative, isNativeAccessibilityEnabled = true),
    )
}

/** Lets only our page and what is inside it load here. Everything else opens in the browser, so nobody loses the app. */
private class Doorman(private val open: (String) -> Unit) : NSObject(), WKNavigationDelegateProtocol {
    val home = "https://${NSBundle.mainBundle.bundleIdentifier.orEmpty().lowercase()}"

    override fun webView(webView: WKWebView, decidePolicyForNavigationAction: WKNavigationAction, decisionHandler: (WKNavigationActionPolicy) -> Unit) {
        val target = decidePolicyForNavigationAction.targetFrame
        val address = decidePolicyForNavigationAction.request.URL?.absoluteString.orEmpty()
        val stays = target != null && (!target.mainFrame || address.startsWith(home) || address.startsWith("about:"))
        decisionHandler(if (stays) WKNavigationActionPolicy.WKNavigationActionPolicyAllow else WKNavigationActionPolicy.WKNavigationActionPolicyCancel)
        if (!stays && address.startsWith("https://")) open(address)
    }
}
