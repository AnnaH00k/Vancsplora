package tech.hookin.vancsplora

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import tech.hookin.vancsplora.data.VaultPlace

class VancsploraApp : Application() {
    /** Not in the activity: the phone may start the app without one, only to ask where it is. */
    val compass by lazy { AndroidCompass(this) }

    override fun onCreate() {
        super.onCreate()
        VaultPlace.context = this
        if (!canNotify) return
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(getString(R.string.news_channel_id), getString(R.string.news_channel), NotificationManager.IMPORTANCE_DEFAULT))
        FirebaseApp.initializeApp(
            this,
            FirebaseOptions.Builder().setProjectId(BuildConfig.FCM_PROJECT).setApplicationId(BuildConfig.FCM_APP)
                .setApiKey(BuildConfig.FCM_KEY).setGcmSenderId(BuildConfig.FCM_SENDER).build(),
        )
    }

    companion object {
        /** True when this build was made with the values of a Firebase project. */
        val canNotify: Boolean = listOf(BuildConfig.FCM_PROJECT, BuildConfig.FCM_APP, BuildConfig.FCM_KEY, BuildConfig.FCM_SENDER).all { it.isNotEmpty() }
    }
}
