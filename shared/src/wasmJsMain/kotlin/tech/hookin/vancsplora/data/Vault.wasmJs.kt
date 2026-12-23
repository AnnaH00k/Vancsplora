package tech.hookin.vancsplora.data

actual val hasAccounts: Boolean = false

/** Keeps nothing: whatever a page stores, any script on it can read. */
actual fun deviceVault(): Vault = object : Vault {
    override fun read(): String? = null
    override fun write(token: String) = false
    override fun clear() {}
}
