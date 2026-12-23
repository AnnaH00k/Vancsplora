package tech.hookin.vancsplora

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Turning the phone, or picking the app from the recent ones, brings the same intent again. It was dealt with the first time.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) arrive(intent)
        val phone = AndroidPhone(this)
        setContent { App(phone) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        arrive(intent)
    }

    /** From an invitation or a notification. Any app can send this, so it only ever opens a page. */
    private fun arrive(intent: Intent) {
        if (intent.action == Intent.ACTION_VIEW) intent.dataString?.let(Arrivals::link)
        else Arrivals.notification(intent.getStringExtra(NewsService.OPEN))
    }
}
