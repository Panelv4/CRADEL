import SwiftUI
import CRADELProtocol
import UserNotifications
import CRADELAdapter

/// P1.1: notification responses land here and are routed to the id-bound presenter.
/// DEVICE HONESTY: compiled and unit-tested at the policy level only — this app-level
/// presentation path has never been run on a simulator or device in this repo.
final class AppDelegate: NSObject, UIApplicationDelegate, UNNotificationDelegate {
    func application(_ application: UIApplication,
                     didFinishLaunchingWithOptions launchOptions:
                        [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        UNUserNotificationCenter.current().delegate = NotificationApprovalPresenter.shared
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

@main
struct CRADELApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
    @StateObject private var settings: SettingsStore
    @StateObject private var session: SessionModel

    init() {
        let s = SettingsStore()
        _settings = StateObject(wrappedValue: s)
        _session = StateObject(wrappedValue: SessionModel(settings: s))
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(settings)
                .environmentObject(session)
        }
    }
}

struct RootView: View {
    var body: some View {
        TabView {
            ChatView()
                .tabItem { Label("Chat", systemImage: "bubble.left.and.bubble.right") }
            RunView()
                .tabItem { Label("Run", systemImage: "list.bullet.rectangle") }
            SettingsView()
                .tabItem { Label("Settings", systemImage: "gearshape") }
        }
    }
}
