package tech.hookin.vancsplora

import android.Manifest
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.CompletableDeferred
import tech.hookin.vancsplora.model.InviteCode
import tech.hookin.vancsplora.model.Platform

/**
 * Firebase would like apps to move from tokens to installation ids, which one switch turns on for all of them. Our server
 * sends to tokens.
 *
 * Has to be made before [activity] starts, because that is when Android wants to know what may be asked.
 */
@Suppress("DEPRECATION")
class AndroidPhone(private val activity: ComponentActivity) : Phone {
    override val platform = Platform.Android
    override val device: String = Build.MODEL.orEmpty().ifBlank { "Android" }
    override val family = InviteCode.read(BuildConfig.FAMILY)
    override val canNotify = VancsploraApp.canNotify
    override val compass = (activity.application as VancsploraApp).compass

    private var answer: CompletableDeferred<Boolean>? = null
    private val question = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { answer?.complete(it) }
    private val where = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { compass.answered() }
    init { compass.question = { where.launch(it) } }

    private val file = activity.registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { place ->
        val text = toSave.also { toSave = null }
        if (place != null && text != null) try {
            activity.contentResolver.openOutputStream(place, "wt")?.use { it.write(text.encodeToByteArray()) }
        } catch (_: Exception) {
            // Whoever offered the place did not take the file. It is not there then, and can be asked for again.
        }
    }

    override suspend fun allowsNotifications(): Boolean = activity.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    override suspend fun askForNotifications(): Boolean {
        if (Build.VERSION.SDK_INT < 33 || allowsNotifications()) return allowsNotifications()
        val waiting = CompletableDeferred<Boolean>().also { answer = it }
        question.launch(Manifest.permission.POST_NOTIFICATIONS)
        return waiting.await()
    }

    override fun listen() {
        if (canNotify) FirebaseMessaging.getInstance().token.addOnSuccessListener { Arrivals.pushAddress(it) }
    }

    override fun stopListening() { if (canNotify) FirebaseMessaging.getInstance().deleteToken() }

    override fun openNotificationSettings() = open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName))

    override fun copy(text: String) = activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Vancsplora", text))
    override fun share(text: String) = open(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))

    override fun save(name: String, text: String) {
        toSave = text
        try { file.launch(name) } catch (_: ActivityNotFoundException) { toSave = null }
    }

    private fun open(intent: Intent) = try { activity.startActivity(intent) } catch (_: ActivityNotFoundException) { }

    private companion object {
        /** Not in the activity: that is made anew when someone turns the phone while choosing a place. */
        var toSave: String? = null
    }
}
