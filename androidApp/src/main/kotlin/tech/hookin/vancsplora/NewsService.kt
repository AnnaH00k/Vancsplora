package tech.hookin.vancsplora

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/** Messages from our server by way of Google. */
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
class NewsService : FirebaseMessagingService() {
    override fun onNewToken(token: String) = Arrivals.pushAddress(token)

    /** Android shows a message by itself while the app is closed. This is for when it is open, and for messages that are only data. */
    override fun onMessageReceived(message: RemoteMessage) {
        val open = message.data[OPEN]
        val title = message.notification?.title ?: message.data["title"] ?: getString(R.string.app_name)
        val text = message.notification?.body ?: message.data["body"] ?: return
        val tap = PendingIntent.getActivity(
            this, open.hashCode(), Intent(this, MainActivity::class.java).putExtra(OPEN, open), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val note = Notification.Builder(this, getString(R.string.news_channel_id)).setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(tap).setAutoCancel(true).build()
        // Does nothing when notifications are turned off.
        getSystemService(NotificationManager::class.java).notify(open, 1, note)
    }

    companion object { const val OPEN = "open" }
}
