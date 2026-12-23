@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package tech.hookin.vancsplora.data

import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.value
import platform.CoreFoundation.*
import platform.Foundation.*
import platform.Security.*
import platform.darwin.OSStatus

actual val hasAccounts: Boolean = true
actual fun deviceVault(): Vault = Keychain

/** One item in the Keychain. It never goes into a backup or to another device, and can be read once the phone was unlocked. */
private object Keychain : Vault {
    private const val SERVICE = "tech.hookin.vancsplora"
    private const val ACCOUNT = "token"

    override fun read(): String? = memScoped {
        val found = alloc<CFTypeRefVar>()
        val status = item(kSecReturnData to kCFBooleanTrue, kSecMatchLimit to kSecMatchLimitOne) { SecItemCopyMatching(it, found.ptr) }
        if (status == errSecItemNotFound) return null
        if (status != errSecSuccess) throw VaultLocked()
        val data = CFBridgingRelease(found.value) as? NSData ?: return null
        data.bytes?.readBytes(data.length.toInt())?.decodeToString()
    }

    override fun write(token: String): Boolean {
        clear()
        val data = CFBridgingRetain(NSString.create(string = token).dataUsingEncoding(NSUTF8StringEncoding))
        val status = item(kSecValueData to data, kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly) { SecItemAdd(it, null) }
        data?.let { CFRelease(it) }
        return status == errSecSuccess
    }

    override fun clear() { item { SecItemDelete(it) } }

    /** An empty file that goes with the app, unlike the Keychain, and can be seen before the phone is unlocked, unlike the settings. */
    private val mark: String? by lazy { NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).firstOrNull()?.let { "$it/known" } }
    override val marked: Boolean get() = mark?.let { NSFileManager.defaultManager.fileExistsAtPath(it) } == true

    override fun mark() {
        val path = mark ?: return
        if (marked) return
        val files = NSFileManager.defaultManager
        files.createDirectoryAtPath(path.substringBeforeLast('/'), withIntermediateDirectories = true, attributes = null, error = null)
        files.createFileAtPath(path, contents = null, attributes = mapOf<Any?, Any?>(NSFileProtectionKey to NSFileProtectionNone))
    }

    /** Asks the Keychain about our one item. The dictionary holds on to its values, so ours are let go at the end. */
    private fun item(vararg more: Pair<CFTypeRef?, CFTypeRef?>, ask: (CFDictionaryRef?) -> OSStatus): OSStatus {
        val service = CFBridgingRetain(SERVICE)
        val account = CFBridgingRetain(ACCOUNT)
        val query = CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        (listOf(kSecClass to kSecClassGenericPassword, kSecAttrService to service, kSecAttrAccount to account) + more).forEach { (key, value) -> CFDictionarySetValue(query, key, value) }
        val status = ask(query)
        listOf(query, service, account).forEach { it?.let { CFRelease(it) } }
        return status
    }
}
