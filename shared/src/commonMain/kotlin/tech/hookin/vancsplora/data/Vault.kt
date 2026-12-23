package tech.hookin.vancsplora.data

/** There is a token, but the phone does not hand it out just now. It may later, for example once it has been unlocked. */
class VaultLocked : Exception()

/** Where the login token rests, and nothing else. */
interface Vault {
    /** Null when there is none, or when it is lost for good. Throws [VaultLocked], and nothing else. */
    fun read(): String?
    /** False when it could not be put away safely. */
    fun write(token: String): Boolean
    fun clear()

    /**
     * Whether [mark] was called since the app was installed, where the phone can tell that even while it is still locked
     * after a restart. An iPhone may start the app then to say where it is, and shows it settings that look empty.
     */
    val marked: Boolean get() = false
    fun mark() {}
}

/** The phone's own safe: the Keychain on iPhones, a key in the Android Keystore elsewhere. */
expect fun deviceVault(): Vault

/** Members are a phone feature. On the web there is nowhere safe for a token, so nothing about accounts shows there. */
expect val hasAccounts: Boolean
