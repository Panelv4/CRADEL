import Foundation
import CRADELProtocol

// MARK: - Notification-based approval (categories are pure; presentation is iOS-only)

/// Category identifiers shared with the app shell.
public enum ApprovalNotifications {
    public static let categoryID = "CRADEL_APPROVAL"
    public static let approveID = "APPROVE"
    public static let denyID = "DENY"
    public static let stopCategoryID = "CRADEL_STOP"
    public static let stopID = "STOP"
}

/// Definitions only — building them is pure and unit-testable on any platform.
/// Presentation/authorization lives behind #if os(iOS) so `swift test` runs on macOS.
public enum ApprovalCategoryBuilder {

    public struct ActionDef: Equatable, Sendable {
        public let id: String
        public let title: String
        public let foreground: Bool
    }

    public static var approvalActions: [ActionDef] {
        [
            ActionDef(id: ApprovalNotifications.approveID, title: "Approve", foreground: true),
            ActionDef(id: ApprovalNotifications.denyID, title: "Deny", foreground: false),
        ]
    }

    public static var stopActions: [ActionDef] {
        [ActionDef(id: ApprovalNotifications.stopID, title: "STOP all agent work", foreground: false)]
    }

    /// A notification content sketch for the in-flight approval request.
    public static func approvalRequestContent(risk: RiskClass, reason: String,
                                              actionDescription: String) -> (title: String, body: String) {
        ("CRADEL needs approval (\(risk.label))",
         "\(actionDescription) — \(reason). No response defaults to Deny.")
    }
}

#if os(iOS)
import UserNotifications

/// Production presenter: schedules a user-visible approval notification whose actions
/// resolve an in-flight ApprovalCoordinator request. Default-deny is enforced by the
/// coordinator's timeout — this type can only ever answer; it can never grant on
/// its own.
@MainActor
public final class NotificationApprovalPresenter {
    public typealias Resolver = @MainActor (Bool) -> Void

    private var pendingResolver: Resolver?

    public init() {}

    public func requestAuthorization() async -> Bool {
        do {
            return try await UNUserNotificationCenter.current()
                .requestAuthorization(options: [.alert, .sound, .badge])
        } catch {
            return false
        }
    }

    public func schedule(risk: RiskClass, reason: String, actionDescription: String,
                         resolve: @escaping Resolver) async {
        pendingResolver = resolve
        let content = UNMutableNotificationContent()
        let pair = ApprovalCategoryBuilder.approvalRequestContent(
            risk: risk, reason: reason, actionDescription: actionDescription)
        content.title = pair.title
        content.body = pair.body
        content.categoryIdentifier = ApprovalNotifications.categoryID
        content.interruptionLevel = .active
        let request = UNNotificationRequest(identifier: UUID().uuidString,
                                            content: content, trigger: nil)
        try? await UNUserNotificationCenter.current().add(request)
    }

    public func handle(actionIdentifier: String) {
        guard let resolve = pendingResolver else { return }
        pendingResolver = nil
        switch actionIdentifier {
        case ApprovalNotifications.approveID: resolve(true)
        default: resolve(false)   // deny, dismissal, or anything unknown → false
        }
    }

    public func registerCategories() {
        let approve = UNNotificationAction(
            identifier: ApprovalNotifications.approveID, title: "Approve",
            options: [.foreground])
        let deny = UNNotificationAction(
            identifier: ApprovalNotifications.denyID, title: "Deny", options: [])
        let category = UNNotificationCategory(
            identifier: ApprovalNotifications.categoryID,
            actions: [approve, deny],
            intentIdentifiers: [],
            options: [.customDismissAction])
        let stop = UNNotificationAction(
            identifier: ApprovalNotifications.stopID, title: "STOP all agent work",
            options: [.authenticationRequired])
        let stopCategory = UNNotificationCategory(
            identifier: ApprovalNotifications.stopCategoryID,
            actions: [stop], intentIdentifiers: [], options: [])
        UNUserNotificationCenter.current().setNotificationCategories([category, stopCategory])
    }
}
#endif

// MARK: - ScreenCaptureKit observation (documented, NOT implemented in prototype v1)

/// Consent-based full-display capture is the iOS 27 path (Apple doc: "Capturing screen
/// content on iOS"). Prototype v1 deliberately ships a non-functional stub rather than
/// an untested implementation — the WKWebView surface is the demonstrated observation
/// loop. See CRADEL_IOS_API_CONTRACTS.md §2 for the validation status.
public protocol ScreenCapturing: Sendable {
    func captureConsented() async throws -> ScreenObservation
}

public struct UnimplementedScreenCapture: ScreenCapturing {
    public init() {}

    public func captureConsented() async throws -> ScreenObservation {
        throw DOMSurfaceError.unsupportedAction(
            "ScreenCaptureKit capture is designed for iOS 27+ (SCContentSharingPicker, " +
            "user consent, visible system indicator) but is NOT implemented in prototype v1. " +
            "Use the in-app browser surface, or see the roadmap.")
    }
}
