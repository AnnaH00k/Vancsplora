package tech.hookin.vancsplora

/**
 * The phone itself. `adb reverse tcp:8080 tcp:8080` passes it on to the computer, for emulators and phones on a cable.
 * Since Android 17 an app may not reach the local network, and so not the emulator's 10.0.2.2, without asking first.
 */
internal actual val developmentHost = "127.0.0.1"

internal actual val privacyPath: String? = null
internal actual val appleMaps: Boolean = false
