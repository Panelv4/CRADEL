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

/// P1.1 — pure decision core for notification approvals (unit-tested on any
/// platform). Guarantees: id binding (a stale notification can never resolve the
/// current request), STOP precedence (stop beats any approve), expiry deny (an
/// expired request can only ever deny), and single-shot decisions (nil = ignore).
public enum ApprovalNotificationPolicy {

    public struct Pending: Equatable, Sendable {
        public let id: String
        public let deadline: Date
        public init(id: String, deadline: Date) {
            self.id = id
            self.deadline = deadline
        }
    }

    public enum Decision: Equatable, Sendable {
        case grant
        case deny(reason: Reason)

        public enum Reason: String, Equatable, Sendable {
            case explicit            // Deny tapped (or dismissal)
            case stopPrecedence      // STOP outranks a simultaneous Approve
            case expired             // response arrived after the deadline
            case unknownAction       // unrecognized identifier → fail closed
        }
    }

    /// Returns nil when the event must be IGNORED: nothing pending, or the
    /// notification id does not match the bound request (stale/duplicate).
    public static func decide(pending: Pending?, stopRequested: Bool, now: Date,
                              notificationID: String, actionID: String) -> Decision? {
        guard let pending, pending.id == notificationID else { return nil }
        if stopRequested { return .deny(reason: .stopPrecedence) }
        if now > pending.deadline { return .deny(reason: .expired) }
        if actionID == ApprovalNotifications.approveID { return .grant }
        if actionID == ApprovalNotifications.denyID || actionID == ApprovalNotifications.stopID {
            return .deny(reason: .explicit)
        }
        return .deny(reason: .unknownAction)   // dismissal or garbage → fail closed
    }
}

#if os(iOS)
import UserNotifications

/// Production presenter: schedules a user-visible approval notification whose actions
/// resolve an in-flight ApprovalCoordinator request. Default-deny is enforced by the
/// coordinator's timeout — this type can only ever answer; it can never grant on
/// its own.
/// Production presenter — P1.1 wiring with id-bound, expiry-aware, STOP-precedence
/// decisions delegated to ApprovalNotificationPolicy.
///
/// DEVICE HONESTY: this presentation path has NOT been exercised on a simulator or
/// device in this repository (no simulator/device runs exist). Only its decision
/// core is unit-tested; see docs/audits/CRADEl_IOS_RELEASE_READINESS.md before claiming more.
@MainActor
public final class NotificationApprovalPresenter {
    public typealias Resolver = @MainActor (Bool) -> Void

    /// App-injected STOP probe — a stop must beat any Approve action.
    public var stopCheck: () -> Bool = { false }
    /// App-injected: fired when the user taps the notification's STOP action.
    public var onStopRequested: (() -> Void)?

    private var pending: (meta: ApprovalNotificationPolicy.Pending, resolve: Resolver)?

    public static let shared = NotificationApprovalPresenter()
    public init() {}

    public func requestAuthorization() async -> Bool {
        do {
            return try await UNUserNotificationCenter.current()
                .requestAuthorization(options: [.alert, .sound, .badge])
        } catch {
            return false
        }
    }

    /// Schedules an id-bound approval notification. The notification's identifier IS
    /// the approval id — responses only ever resolve the request they belong to.
    public func schedule(risk: RiskClass, reason: String, actionDescription: String,
                         timeout: TimeInterval, resolve: @escaping Resolver) async {
        // Best-effort: without authorization the sheet still works (never fake success).
        let center = UNUserNotificationCenter.current()
        let settings = await center.notificationSettings()
        if settings.authorizationStatus == .notDetermined {
            _ = await requestAuthorization()
        }
        let id = UUID().uuidString
        let deadline = Date().addingTimeInterval(timeout)
        pending = (ApprovalNotificationPolicy.Pending(id: id, deadline: deadline), resolve)
        let content = UNMutableNotificationContent()
        let pair = ApprovalCategoryBuilder.approvalRequestContent(
            risk: risk, reason: reason, actionDescription: actionDescription)
        content.title = pair.title
        content.body = pair.body
        content.categoryIdentifier = ApprovalNotifications.categoryID
        content.interruptionLevel = .active
        let request = UNNotificationRequest(identifier: id, content: content, trigger: nil)
        try? await center.add(request)
        if pending?.meta.id != id {
            // Resolved/abandoned while we were scheduling — never leave it dangling.
            center.removeDeliveredNotifications(withIdentifiers: [id])
        }
    }

    /// Single entry for UNNotificationResponse. Ignores stale or duplicate events
    /// (policy returns nil), applies STOP precedence and expiry deny, and resolves
    /// AT MOST ONCE.
    public func handle(actionIdentifier: String, notificationID: String) {
        let decision = ApprovalNotificationPolicy.decide(
            pending: pending?.meta, stopRequested: stopCheck(), now: Date(),
            notificationID: notificationID, actionID: actionIdentifier)
        guard let decision, let current = pending else { return }   // stale/dup → ignore
        pending = nil
        UNUserNotificationCenter.current()
            .removeDeliveredNotifications(withIdentifiers: [current.meta.id])
        switch decision {
        case .grant: current.resolve(true)
        case .deny: current.resolve(false)
        }
    }

    /// The sheet (or the loop) already answered — drop the notification side so it
    /// can never issue a second, conflicting decision.
    public func abandon() {
        guard let current = pending else { return }
        pending = nil
        UNUserNotificationCenter.current()
            .removeDeliveredNotifications(withIdentifiers: [current.meta.id])
    }

    /// STOP: deny any still-pending request and clear the notification.
    public func cancelForStop() {
        guard let current = pending else { return }
        pending = nil
        UNUserNotificationCenter.current()
            .removeDeliveredNotifications(withIdentifiers: [current.meta.id])
        current.resolve(false)
    }

    public func registerCategories() {
        let approve = UNNotificationAction(
            identifier: ApprovalNotifications.approveID, title: "Approve",
            options: [.foreground])
        let deny = UNNotificationAction(
            identifier: ApprovalNotifications.denyID, title: "Deny", options: [])
        let stop = UNNotificationAction(
            identifier: ApprovalNotifications.stopID, title: "STOP all agent work",
            options: [.authenticationRequired])
        // Approve / Deny / STOP on the approval notification itself — STOP must be
        // reachable from the same surface, and it always wins (policy stopPrecedence).
        let category = UNNotificationCategory(
            identifier: ApprovalNotifications.categoryID,
            actions: [approve, deny, stop],
            intentIdentifiers: [],
            options: [.customDismissAction])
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
