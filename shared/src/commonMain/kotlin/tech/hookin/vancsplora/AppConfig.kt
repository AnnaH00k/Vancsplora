package tech.hookin.vancsplora

/** The one place that knows the public address. Change [DOMAIN] if a different domain is bought. */
object AppConfig {
    const val DOMAIN = "vancsplora.fyi"

    /** Turn on once the domain points at the server. Until then the apps use a server on this computer. */
    const val LIVE = false

    /** The privacy policy. The web version serves it next to the app. */
    val privacyUrl: String get() = privacyPath ?: "https://$DOMAIN/privacy.html"

    val apiUrl: String get() = if (LIVE) "https://api.$DOMAIN" else "http://$developmentHost:8080"
}

/** How this platform reaches the computer it is being developed on. */
internal expect val developmentHost: String

/** Where the policy sits relative to the app, if the app is itself a web page. */
internal expect val privacyPath: String?
