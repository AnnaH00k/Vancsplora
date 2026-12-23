package tech.hookin.vancsplora.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

actual val hasAccounts: Boolean = true

actual fun deviceVault(): Vault = KeystoreVault(requireNotNull(VaultPlace.context) { "VaultPlace.context is set when the app starts" })

/** Set once by the application, before anything is drawn. */
object VaultPlace { var context: Context? = null }

/** The key never leaves the Android Keystore. The encrypted token has a file of its own, which backups leave out. */
private class KeystoreVault(context: Context) : Vault {
    private val file by lazy { context.getSharedPreferences("vault", Context.MODE_PRIVATE) }

    override fun read(): String? = try {
        file.getString(TOKEN, null)?.let { text ->
            val sealed = Base64.decode(text, Base64.NO_WRAP)
            key()?.let { key ->
                val cipher = Cipher.getInstance(AES_GCM)
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
                cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES).decodeToString()
            }
        }
    } catch (_: AEADBadTagException) {
        null // Not sealed with this key. No waiting will open it.
    } catch (_: IllegalArgumentException) {
        null // The file is damaged.
    } catch (_: Exception) {
        // Keystores of some phones fail now and then, shortly after a restart for example.
        throw VaultLocked()
    }

    override fun write(token: String): Boolean = quietly {
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.ENCRYPT_MODE, key() ?: newKey())
        check(cipher.iv.size == IV_BYTES)
        file.edit().putString(TOKEN, Base64.encodeToString(cipher.iv + cipher.doFinal(token.encodeToByteArray()), Base64.NO_WRAP)).commit()
    } == true

    override fun clear() {
        quietly { file.edit().clear().commit() }
        quietly { store().deleteEntry(ALIAS) }
    }

    private fun store() = KeyStore.getInstance(KEYSTORE).apply { load(null) }
    private fun key() = store().getKey(ALIAS, null) as? SecretKey
    private fun newKey(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
        init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build(),
        )
        generateKey()
    }

    /** Keystores of some phones fail in their own ways, also with errors that are not declared. */
    private fun <T> quietly(work: () -> T): T? = try { work() } catch (_: Exception) { null }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "vancsplora.token"
        const val TOKEN = "token"
        const val AES_GCM = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
