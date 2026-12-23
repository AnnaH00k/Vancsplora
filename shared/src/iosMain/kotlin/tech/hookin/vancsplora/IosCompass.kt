@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package tech.hookin.vancsplora

import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import platform.CoreLocation.*
import platform.Foundation.NSError
import platform.Foundation.NSURL
import platform.Foundation.timeIntervalSinceNow
import platform.UIKit.*
import platform.darwin.NSObject
import tech.hookin.vancsplora.data.Compass
import tech.hookin.vancsplora.data.Compass.Leave
import tech.hookin.vancsplora.data.Post
import tech.hookin.vancsplora.data.VaultLocked
import tech.hookin.vancsplora.data.deviceVault
import tech.hookin.vancsplora.model.GeoPoint
import tech.hookin.vancsplora.model.Showing

/** Apple's location service. It speaks to the thread that made it, which is the one that draws. */
internal object IosCompass : Compass {
    private val scope = MainScope()

    /** Tells whoever waits for an answer that there is one. */
    private var answer: CompletableDeferred<Unit>? = null
    private val listener = object : NSObject(), CLLocationManagerDelegateProtocol {
        override fun locationManagerDidChangeAuthorization(manager: CLLocationManager) {
            // It also calls once when it is made, before anybody has answered.
            if (manager.authorizationStatus != kCLAuthorizationStatusNotDetermined) answer?.complete(Unit)
        }
    }
    private val asker = CLLocationManager().also { it.delegate = listener }

    override val leave: Leave get() = when (asker.authorizationStatus) {
        kCLAuthorizationStatusAuthorizedAlways -> Leave.Always
        kCLAuthorizationStatusAuthorizedWhenInUse -> Leave.WhileOpen
        else -> Leave.None
    }
    override val precise: Boolean get() = asker.accuracyAuthorization == CLAccuracyAuthorization.CLAccuracyAuthorizationFullAccuracy

    override suspend fun ask(showing: Showing): Leave {
        if (asker.authorizationStatus == kCLAuthorizationStatusNotDetermined) {
            val waiting = CompletableDeferred<Unit>().also { answer = it }
            asker.requestWhenInUseAuthorization()
            waiting.await()
        }
        return leave
    }

    private val inFront get() = UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive

    /** Apple says nothing when it does not ask, nor when the answer is to leave things as they are. But its question puts the app behind it. */
    override suspend fun askAlways(): Leave {
        if (leave != Leave.WhileOpen) return leave
        asker.requestAlwaysAuthorization()
        val shown = withTimeoutOrNull(1.seconds) { while (inFront && leave != Leave.Always) delay(50.milliseconds); true } == true
        if (!shown) openSettings()
        else {
            while (!inFront && leave != Leave.Always) delay(200.milliseconds)
            delay(300.milliseconds)
        }
        return leave
    }

    override fun openSettings() {
        NSURL.URLWithString(UIApplicationOpenSettingsURLString)?.let { UIApplication.sharedApplication.openURL(it, emptyMap<Any?, Any>(), null) }
    }

    override fun follow(showing: Showing): Flow<GeoPoint> = callbackFlow {
        val finder = CLLocationManager()
        val each = Finds { trySend(it) }
        finder.delegate = each
        // For the rough area Apple itself tells us no more, whatever was allowed.
        finder.desiredAccuracy = if (showing == Showing.Exact) kCLLocationAccuracyNearestTenMeters else kCLLocationAccuracyReduced
        finder.distanceFilter = if (showing == Showing.Exact) 30.0 else 200.0
        finder.startUpdatingLocation()
        awaitClose { finder.stopUpdatingLocation(); finder.delegate = null; each.done() }
    }.flowOn(Dispatchers.Main)

    /** Hears about moves of roughly half a kilometre and more, and has iOS start the app for them when it is closed. */
    private val sleeper by lazy { CLLocationManager().also { it.delegate = moves } }
    private val moves = Finds { point -> meanwhile { Post.beacon(this).awake(point) } }
    private var waking = false

    override fun wake(showing: Showing) {
        val wanted = showing != Showing.Off
        // Ending it has to work also for what an earlier run of the app began.
        if (wanted) { if (!waking) sleeper.startMonitoringSignificantLocationChanges() } else sleeper.stopMonitoringSignificantLocationChanges()
        waking = wanted
    }

    /** iOS starts no app for this. But someone who taps stop and closes the app at once is still heard. */
    override fun whenConnected() = meanwhile { Post.beacon(this).settle() }

    /** Asks iOS for a moment to finish, for when the app is not in front. */
    fun meanwhile(work: suspend () -> Unit) {
        val app = UIApplication.sharedApplication
        var task = UIBackgroundTaskInvalid
        fun end() { if (task != UIBackgroundTaskInvalid) app.endBackgroundTask(task); task = UIBackgroundTaskInvalid }
        task = app.beginBackgroundTaskWithExpirationHandler { end() }
        scope.launch { try { work() } finally { end() } }
    }

    private class Finds(private var each: ((GeoPoint) -> Unit)?) : NSObject(), CLLocationManagerDelegateProtocol {
        fun done() { each = null }
        override fun locationManager(manager: CLLocationManager, didUpdateLocations: List<*>) {
            // The first one may be from hours ago, and one without an accuracy is none.
            val at = didUpdateLocations.lastOrNull() as? CLLocation ?: return
            if (at.horizontalAccuracy < 0 || at.timestamp.timeIntervalSinceNow < -300) return
            each?.invoke(at.coordinate.useContents { GeoPoint(latitude, longitude) })
        }
        // Without this the app would end with the first failure. The next find comes by itself.
        override fun locationManager(manager: CLLocationManager, didFailWithError: NSError) {}
    }
}

/**
 * iOS started the app without a screen, because the phone has moved. Called by the app delegate.
 *
 * After a restart the phone may not have been unlocked yet. Then the token cannot be read and the settings look empty, and
 * they may go on looking empty for as long as this process lives. So it ends before it has read or written anything, and
 * iOS starts a new one with the next move or for whoever opens the app.
 */
fun wokenByLocation() {
    try { deviceVault().read() } catch (_: VaultLocked) { exitProcess(0) }
    // This begins to listen again, and then the move that woke the app comes in.
    IosCompass.meanwhile { Post.beacon(IosCompass).settle() }
}
