package tech.hookin.vancsplora

import android.Manifest.permission.ACCESS_BACKGROUND_LOCATION
import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.annotation.SuppressLint
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.nanoseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import tech.hookin.vancsplora.data.Compass
import tech.hookin.vancsplora.data.Compass.Leave
import tech.hookin.vancsplora.data.Post
import tech.hookin.vancsplora.model.GeoPoint
import tech.hookin.vancsplora.model.Showing

/** Asks Android itself where the phone is, without the location service of Google Play. */
class AndroidCompass(private val app: Application) : Compass {
    private val places = app.getSystemService(LocationManager::class.java)

    /** Shows the system's question. An activity lends it, and the next one replaces it when someone turns the phone. */
    var question: ((Array<String>) -> Unit)? = null
    private var answer: CompletableDeferred<Unit>? = null
    fun answered() { answer?.complete(Unit) }

    private fun may(permission: String) = app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private val switchedOn: Boolean get() = if (Build.VERSION.SDK_INT >= 28) places.isLocationEnabled else places.getProviders(true).any { it != LocationManager.PASSIVE_PROVIDER }

    override val leave: Leave get() = when {
        !switchedOn || !may(ACCESS_COARSE_LOCATION) && !may(ACCESS_FINE_LOCATION) -> Leave.None
        // Before Android 10 the first yes covers a closed app too.
        Build.VERSION.SDK_INT < 29 || may(ACCESS_BACKGROUND_LOCATION) -> Leave.Always
        else -> Leave.WhileOpen
    }
    override val precise: Boolean get() = may(ACCESS_FINE_LOCATION)

    /** For the rough area only the rough permission, so that Android itself never tells us more. */
    override suspend fun ask(showing: Showing): Leave {
        val wanted = if (showing == Showing.Exact) arrayOf(ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION) else arrayOf(ACCESS_COARSE_LOCATION)
        if (!wanted.all(::may)) put(wanted)
        return leave
    }

    override suspend fun askAlways(): Leave {
        if (Build.VERSION.SDK_INT >= 29 && !may(ACCESS_BACKGROUND_LOCATION)) {
            val since = SystemClock.elapsedRealtime()
            put(arrayOf(ACCESS_BACKGROUND_LOCATION))
            // Android does not ask a third time and answers by itself. Nobody can read and tap that fast.
            if (!may(ACCESS_BACKGROUND_LOCATION) && SystemClock.elapsedRealtime() - since < 400) openSettings()
        }
        return leave
    }

    private suspend fun put(permissions: Array<String>) {
        val waiting = CompletableDeferred<Unit>().also { answer?.complete(Unit); answer = it }
        question?.invoke(permissions) ?: return
        waiting.await()
    }

    override fun openSettings() {
        val page = if (!switchedOn) Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.packageName, null))
        try { app.startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: ActivityNotFoundException) { }
    }

    @SuppressLint("MissingPermission")
    override fun follow(showing: Showing): Flow<GeoPoint> = callbackFlow {
        var best: Location? = null
        fun found(at: Location) {
            // The network and the satellites may take turns. A much vaguer place right after a good one is not a move.
            best?.let { if (at.accuracy > it.accuracy * 3 && age(it) < 2.minutes) return }
            best = at
            trySend(GeoPoint(at.latitude, at.longitude))
        }
        // All four, because older Androids call them and have nothing to fall back on.
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) = found(location)
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            @Deprecated("Only called before Android 10")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        val exact = showing == Showing.Exact && precise
        val (pause, step) = if (exact) 15_000L to 30f else 60_000L to 200f
        try {
            val all = places.allProviders
            // Without the network's help, which people can switch off, a rough request would wait for ever: Android does not wake
            // the satellites for it. Older Androids only allow them with the exact permission.
            val network = LocationManager.NETWORK_PROVIDER in places.getProviders(true)
            val asked = when {
                !exact && !network -> if (Build.VERSION.SDK_INT >= 31 || precise) listOf(LocationManager.GPS_PROVIDER) else emptyList()
                Build.VERSION.SDK_INT >= 31 && LocationManager.FUSED_PROVIDER in all -> listOf(LocationManager.FUSED_PROVIDER)
                exact -> listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
                else -> listOf(LocationManager.NETWORK_PROVIDER)
            }.filter { it in all }
            asked.mapNotNull(places::getLastKnownLocation).filter { age(it) < 5.minutes }.minByOrNull(::age)?.let(::found)
            for (provider in asked) {
                if (Build.VERSION.SDK_INT >= 31) {
                    val request = LocationRequest.Builder(pause).setMinUpdateDistanceMeters(step)
                        .setQuality(if (exact) LocationRequest.QUALITY_HIGH_ACCURACY else LocationRequest.QUALITY_BALANCED_POWER_ACCURACY).build()
                    places.requestLocationUpdates(provider, request, app.mainExecutor, listener)
                } else places.requestLocationUpdates(provider, pause, step, listener, Looper.getMainLooper())
            }
        } catch (_: SecurityException) {
            // Taken back this very moment. Beacon looks again when the app comes to the front.
        }
        awaitClose { places.removeUpdates(listener) }
    }

    private fun age(of: Location) = (SystemClock.elapsedRealtimeNanos() - of.elapsedRealtimeNanos).nanoseconds

    /** What was last asked of [WorkManager], which remembers it across restarts. This only saves asking again every minute. */
    private var awake: Boolean? = null

    override fun wake(showing: Showing) {
        // With the location switched off there is nothing to tell, but it may be back tomorrow, before anyone opens the app.
        if (showing == Showing.Off && !switchedOn) return
        val wanted = showing != Showing.Off
        if (awake == wanted) return
        awake = wanted
        val work = WorkManager.getInstance(app)
        if (!wanted) { work.cancelUniqueWork(NOW_AND_THEN); return }
        work.enqueueUniquePeriodicWork(NOW_AND_THEN, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<WhereWorker>(20, TimeUnit.MINUTES).setConstraints(online).build())
    }

    override fun whenConnected() {
        WorkManager.getInstance(app).enqueueUniqueWork(ONCE, ExistingWorkPolicy.APPEND_OR_REPLACE, OneTimeWorkRequestBuilder<WhereWorker>().setConstraints(online).build())
    }

    private val online get() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    private companion object {
        const val NOW_AND_THEN = "where"
        const val ONCE = "where-once"
    }
}

/** Runs without a screen: tells the server where the phone is, or that it no longer wants to be shown. */
class WhereWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    // Everything about the crew happens on the thread that draws, whether or not there is something to draw.
    override suspend fun doWork(): Result = withContext(Dispatchers.Main) {
        val beacon = Post.beacon((applicationContext as VancsploraApp).compass)
        beacon.awake()
        if (beacon.untold) Result.retry() else Result.success()
    }
}
