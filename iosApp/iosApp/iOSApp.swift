import SwiftUI
import Shared
import UserNotifications

@main
struct iOSApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var delegate

    var body: some Scene {
        WindowGroup {
            // Invitations: vancsplora://join/CODE only fills in the code.
            ContentView().onOpenURL { Arrivals.shared.link(url: $0.absoluteString) }
        }
    }
}

/// Hears from Apple about notifications. It never asks for them: Kotlin registers, and only after someone said yes.
final class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        // Before launching ends, or the tap that started the app would be missed.
        UNUserNotificationCenter.current().delegate = self
        // Only for members who show their crew where they are, also while the app is closed.
        if launchOptions?[.location] != nil { IosCompassKt.wokenByLocation() }
        return true
    }

    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data) {
        Arrivals.shared.pushAddress(value: deviceToken.map { String(format: "%02x", $0) }.joined())
    }

    func application(_ application: UIApplication, didFailToRegisterForRemoteNotificationsWithError error: Error) {
        // No internet, or a build without the push entitlement. It is tried again the next time the app opens.
    }

    /// Also while the app is open.
    func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification,
                                withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void) {
        completionHandler([.banner, .list, .sound])
    }

    func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse,
                                withCompletionHandler completionHandler: @escaping () -> Void) {
        let open = response.notification.request.content.userInfo["open"] as? String
        DispatchQueue.main.async {
            Arrivals.shared.notification(open: open)
            completionHandler()
        }
    }
}
