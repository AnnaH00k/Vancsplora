package tech.hookin.vancsplora.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

private const val DARK = 0xFF240403.toInt()

// The page is our own and holds only the player. It has no way into the app.
@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal actual fun Trailer(videos: List<String>, sorry: String, link: String, modifier: Modifier) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val open by rememberUpdatedState(rememberBrowser())
    var web by remember { mutableStateOf<WebView?>(null) }
    val whole = remember(context) { WholeScreen(context.activity()) }

    AndroidView(
        factory = { made ->
            WebView(made).apply {
                // Otherwise the page counts as endlessly high, and everything that fills it gets no height at all.
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                setBackgroundColor(DARK)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                // The tap on the disc was the question. A second tap would only be in the way.
                settings.mediaPlaybackRequiresUserGesture = false
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        if (!request.isForMainFrame) return false
                        if (request.hasGesture() && request.url.scheme == "https") open(request.url.toString())
                        return true
                    }
                }
                webChromeClient = whole
                // YouTube wants to know which app this is, and does not play without it.
                loadDataWithBaseURL("https://${made.packageName}", trailerPage(videos, sorry, link), "text/html", "UTF-8", null)
                web = this
            }
        },
        modifier = modifier,
        onRelease = { old ->
            whole.onHideCustomView()
            old.stopLoading()
            old.destroy()
            // Nothing else in the app shows web pages, so this forgets only what the player left behind.
            WebStorage.getInstance().deleteAllData()
            CookieManager.getInstance().removeAllCookies(null)
        },
    )
    // Its page goes on by itself when the app is not to be seen, and with it the sound.
    DisposableEffect(lifecycle, web) {
        val watcher = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) web?.onPause()
            if (event == Lifecycle.Event.ON_RESUME) web?.onResume()
        }
        lifecycle.addObserver(watcher)
        onDispose { lifecycle.removeObserver(watcher) }
    }
    BackHandler(enabled = whole.shown) { whole.onHideCustomView() }
}

private tailrec fun Context.activity(): Activity? = this as? Activity ?: (this as? ContextWrapper)?.baseContext?.activity()

/** The player's own button for the whole screen hands its picture over here. The phone may be turned for it. */
private class WholeScreen(private val activity: Activity?) : WebChromeClient() {
    private var picture: View? = null
    private var done: CustomViewCallback? = null
    var shown by mutableStateOf(false); private set

    override fun onShowCustomView(view: View, callback: CustomViewCallback) {
        val window = activity?.window
        if (window == null || picture != null) return callback.onCustomViewHidden()
        picture = view
        done = callback
        shown = true
        view.setBackgroundColor(DARK)
        (window.decorView as ViewGroup).addView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        WindowCompat.getInsetsController(window, view).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    override fun onHideCustomView() {
        val view = picture ?: return
        picture = null
        shown = false
        activity?.window?.let { window ->
            (window.decorView as ViewGroup).removeView(view)
            WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
        }
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        done?.onCustomViewHidden()
        done = null
    }
}
