import UIKit
import UserNotifications
import CRADELAdapter

/// P1.1: notification responses land here and are routed to the id-bound presenter.
/// DEVICE HONESTY: compiled and unit-tested at the policy level only — this app-level
/// presentation path has never been run on a simulator or device in this repo.
final class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    func application(_ application: UIApplication,
                     didFinishLaunchingWithOptions launchOptions:
                        [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        // The AppDelegate IS the notification delegate; it routes id-bound events
        // into the presenter (which only ever answers, never presents itself as
        // the system delegate).
        UNUserNotificationCenter.current().delegate = self
        NotificationApprovalPresenter.shared.registerCategories()
        return true
    }

    func userNotificationCenter(_ center: UNUserNotificationCenter,
                               didReceive response: UNNotificationResponse,
                               withCompletionHandler completionHandler: @escaping () -> Void) {
        let presenter = NotificationApprovalPresenter.shared
        if response.actionIdentifier == ApprovalNotifications.stopID {
            // STOP outranks everything: deny the pending approval AND stop the run.
            presenter.cancelForStop()
            presenter.onStopRequested?()
        } else {
            presenter.handle(actionIdentifier: response.actionIdentifier,
                             notificationID: response.notification.request.identifier)
        }
        completionHandler()
    }
}
