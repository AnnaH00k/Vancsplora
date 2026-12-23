package tech.hookin.vancsplora

/**
 * The one place that knows the public addresses. The server runs on a home laptop behind Tailscale Funnel, under
 * /vancsplora because other things share that address, and the website is on GitHub Pages. If vancsplora.fyi is
 * bought, change [API] to `https://api.vancsplora.fyi` and [SITE] to `https://vancsplora.fyi`.
 */
object AppConfig {
    const val API = "https://datadino.tailcb612b.ts.net/vancsplora"
    const val SITE = "https://annah00k.github.io/Vancsplora"

    /** Off: the apps use a server on this computer instead, for development. */
    const val LIVE = true

    /** An invitation someone can tap. What follows the # is never sent to the website. */
    fun invitation(code: String): String = "$SITE/join.html#$code"

    /** How links that open the app with an invitation begin. */
    const val JOIN_LINK = "vancsplora://join/"

    /** The privacy policy. The web version serves it next to the app. */
    val privacyUrl: String get() = privacyPath ?: "$SITE/privacy.html"

    val apiUrl: String get() = if (LIVE) API else "http://$developmentHost:8080"
}

/** How this platform reaches the computer it is being developed on. */
internal expect val developmentHost: String

/** Whether directions open in Apple Maps rather than Google Maps. */
internal expect val appleMaps: Boolean

/** Where the policy sits relative to the app, if the app is itself a web page. */
internal expect val privacyPath: String?
