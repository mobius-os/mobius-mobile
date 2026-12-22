import UIKit
import UserNotifications
import Shared
#if canImport(FirebaseMessaging)
import FirebaseCore
import FirebaseMessaging
#endif

/// Push notifications: permission and token for the workspace page (through `PushBridge`), and
/// opening a notification's page when it's tapped.
final class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    /// The page asked for push and waits for APNs to give this device its token, which Firebase needs first.
    private var awaitingAPNsToken = false

    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        UNUserNotificationCenter.current().delegate = self
        #if canImport(FirebaseMessaging)
        // GoogleService-Info.plist comes from the Firebase console. Without it there's no push,
        // and PushBridge tells the page so.
        if Bundle.main.path(forResource: "GoogleService-Info", ofType: "plist") != nil {
            FirebaseApp.configure()
            Messaging.messaging().delegate = self
            PushBridge.shared.registrationHandler = { [weak self] in self?.registerForPush() }
            PushBridge.shared.tokenDeletionHandler = {
                // Stops notifications on the phone itself, so also while Firebase can't be reached.
                UIApplication.shared.unregisterForRemoteNotifications()
                Messaging.messaging().deleteToken { error in
                    DispatchQueue.main.async { PushBridge.shared.tokenDeletionFinished(deleted: error == nil) }
                }
            }
        }
        #endif
        return true
    }

    // Show notifications while the app is open too, like Android does; not those of an account that signed out.
    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification,
        withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void
    ) {
        completionHandler(PushBridge.shared.tokenDeletionPending ? [] : [.banner, .list, .sound])
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse,
        withCompletionHandler completionHandler: @escaping () -> Void
    ) {
        if let url = response.notification.request.content.userInfo["url"] as? String {
            PushBridge.shared.openFromNotification(url: url)
        }
        completionHandler()
    }
}

#if canImport(FirebaseMessaging)
extension AppDelegate: MessagingDelegate {
    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data) {
        Messaging.messaging().apnsToken = deviceToken
        if awaitingAPNsToken {
            awaitingAPNsToken = false
            fetchToken()
        }
    }

    func application(_ application: UIApplication, didFailToRegisterForRemoteNotificationsWithError error: Error) {
        if awaitingAPNsToken {
            awaitingAPNsToken = false
            PushBridge.shared.registrationFinished(token: nil)
        }
    }

    func messaging(_ messaging: Messaging, didReceiveRegistrationToken fcmToken: String?) {
        guard let fcmToken else { return }
        DispatchQueue.main.async { PushBridge.shared.updateToken(token: fcmToken) }
    }

    private func registerForPush() {
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .badge, .sound]) { granted, _ in
            DispatchQueue.main.async {
                if !granted {
                    PushBridge.shared.registrationFinished(token: nil)
                } else {
                    // On every request, so one after a failure tries again. Once registered, iOS answers right away.
                    self.awaitingAPNsToken = true
                    UIApplication.shared.registerForRemoteNotifications()
                }
            }
        }
    }

    private func fetchToken() {
        Messaging.messaging().token { token, _ in
            DispatchQueue.main.async { PushBridge.shared.registrationFinished(token: token) }
        }
    }
}
#endif
