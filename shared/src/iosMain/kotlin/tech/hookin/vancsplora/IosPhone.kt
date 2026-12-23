@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package tech.hookin.vancsplora

import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.*
import platform.UIKit.*
import platform.UserNotifications.*
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import tech.hookin.vancsplora.model.InviteCode
import tech.hookin.vancsplora.model.Platform

/** What Kotlin can do by itself. What only Apple's app delegate hears comes in through [Arrivals]. */
internal object IosPhone : Phone {
    override val platform = Platform.Ios
    override val device: String get() = UIDevice.currentDevice.model
    override val compass get() = IosCompass
    /** The build setting VANCSPLORA_FAMILY, handed on by Info.plist. */
    override val family: String? get() = (NSBundle.mainBundle.objectForInfoDictionaryKey("VancsploraFamily") as? String)?.let(InviteCode::read)

    /** The build setting VANCSPLORA_ENTITLEMENTS, handed on by Info.plist. Without the entitlement Apple gives out no address. */
    override val canNotify: Boolean get() = (NSBundle.mainBundle.objectForInfoDictionaryKey("VancsploraPush") as? String).orEmpty().isNotBlank()

    private val center get() = UNUserNotificationCenter.currentNotificationCenter()

    override suspend fun allowsNotifications(): Boolean = suspendCancellableCoroutine { waiting ->
        center.getNotificationSettingsWithCompletionHandler { settings ->
            val status = settings?.authorizationStatus
            waiting.resume(status == UNAuthorizationStatusAuthorized || status == UNAuthorizationStatusProvisional || status == UNAuthorizationStatusEphemeral)
        }
    }

    override suspend fun askForNotifications(): Boolean = suspendCancellableCoroutine { waiting ->
        center.requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionSound or UNAuthorizationOptionBadge) { yes, _ -> waiting.resume(yes) }
    }

    override fun listen() = onScreen { UIApplication.sharedApplication.registerForRemoteNotifications() }
    override fun stopListening() = onScreen { UIApplication.sharedApplication.unregisterForRemoteNotifications() }

    override fun openNotificationSettings() {
        NSURL.URLWithString(UIApplicationOpenNotificationSettingsURLString)?.let { UIApplication.sharedApplication.openURL(it, emptyMap<Any?, Any>(), null) }
    }

    override fun copy(text: String) { UIPasteboard.generalPasteboard.string = text }
    override fun share(text: String) = offer(text) {}

    override fun save(name: String, text: String) {
        val file = NSURL.fileURLWithPath(NSTemporaryDirectory()).URLByAppendingPathComponent(name) ?: return
        val written = NSString.create(string = text).writeToURL(file, atomically = true, encoding = NSUTF8StringEncoding, error = null)
        // The copy in between holds a whole logbook, so it goes as soon as it was handed over.
        if (written) offer(file) { NSFileManager.defaultManager.removeItemAtURL(file, null) }
    }

    /** The system's sheet, where "Save to Files" is one of the choices. */
    private fun offer(what: Any, onDone: () -> Unit) = onScreen {
        var top = UIApplication.sharedApplication.connectedScenes.filterIsInstance<UIWindowScene>().firstNotNullOfOrNull { it.keyWindow }?.rootViewController
        while (true) top = top?.presentedViewController ?: break
        val sheet = UIActivityViewController(listOf(what), null)
        sheet.setCompletionWithItemsHandler { _, _, _, _ -> onDone() }
        // An iPad shows it as a bubble and wants to know where that points.
        sheet.popoverPresentationController?.let { bubble -> bubble.sourceView = top?.view; top?.view?.let { bubble.sourceRect = it.bounds } }
        top?.presentViewController(sheet, animated = true, completion = null) ?: onDone()
    }

    private fun onScreen(work: () -> Unit) = dispatch_async(dispatch_get_main_queue()) { work() }
}
