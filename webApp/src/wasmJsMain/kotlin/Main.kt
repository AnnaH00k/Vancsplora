import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import androidx.navigation.ExperimentalBrowserHistoryApi
import androidx.navigation.bindToBrowserNavigation
import tech.hookin.vancsplora.App

/** Leads addresses from before the pages moved to where they are now. It has to happen before the app reads the address. */
private fun forwardOldAddress(): Unit = js("""{
    const old = location.hash.slice(1);
    const moved = { 'trips': 'explore', 'events': 'explore', 'events/streaming': 'explore', 'places': 'map', 'home': 'profile/home' };
    const now = old.startsWith('trips/') ? 'explore/trip/' + old.slice(6) : Object.hasOwn(moved, old) ? moved[old] : null;
    if (now) history.replaceState(history.state, '', location.pathname + location.search + '#' + now);
}""")

@OptIn(ExperimentalComposeUiApi::class, ExperimentalBrowserHistoryApi::class)
fun main() {
    forwardOldAddress()
    ComposeViewport(viewportContainerId = "app") {
        App(onNavigationReady = { it.bindToBrowserNavigation() })
    }
}
