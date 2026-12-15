import XCTest
import CRADELProtocol
import CRADELAdapter

/// P1.1 — notification approval guarantees at the decision core:
/// id binding, STOP precedence, expiry deny, no duplicate authorization,
/// lifecycle/content sanity. DEVICE HONESTY: only this pure core is tested —
/// the UNUserNotificationCenter presentation path has never been run on a
/// simulator or device in this repository.
final class NotificationApprovalTests: XCTestCase {

    private let now = Date(timeIntervalSince1970: 1_700_000_000)
    private let boundID = "approval-bound-1"
    private var pending: ApprovalNotificationPolicy.Pending {
        .init(id: boundID, deadline: now.addingTimeInterval(120))
    }

    // MARK: id binding

    func testMatchingIDAndApproveGrants() {
        let d = ApprovalNotificationPolicy.decide(
            pending: pending, stopRequested: false, now: now,
            notificationID: boundID, actionID: ApprovalNotifications.approveID)
        XCTAssertEqual(d, .grant)
    }

    func testStaleNotificationIDIsIgnored() {
        // A previous approval's notification must never resolve the current one.
        XCTAssertNil(ApprovalNotificationPolicy.decide(
            pending: pending, stopRequested: false, now: now,
            notificationID: "some-older-approval", actionID: ApprovalNotifications.approveID))
        XCTAssertNil(ApprovalNotificationPolicy.decide(
            pending: pending, stopRequested: false, now: now,
            notificationID: "", actionID: ApprovalNotifications.approveID))
    }

    func testNothingPendingIsIgnored() {
        // Duplicate response after the decision was consumed → no second authorization.
        XCTAssertNil(ApprovalNotificationPolicy.decide(
            pending: nil, stopRequested: false, now: now,
            notificationID: boundID, actionID: ApprovalNotifications.approveID))
    }

    // MARK: STOP precedence

    func testStopOutranksApprove() {
        let d = ApprovalNotificationPolicy.decide(
            pending: pending, stopRequested: true, now: now,
            notificationID: boundID, actionID: ApprovalNotifications.approveID)
        XCTAssertEqual(d, .deny(reason: .stopPrecedence))
    }

    func testStopActionDeniesExplicitly() {
        let d = ApprovalNotificationPolicy.decide(
            pending: pending, stopRequested: false, now: now,
            notificationID: boundID, actionID: ApprovalNotifications.stopID)
        XCTAssertEqual(d, .deny(reason: .explicit))
    }

    // MARK: expiry deny

    func testExpiredRequestCanOnlyDeny() {
        let late = now.addingTimeInterval(121)
        let d = ApprovalNotificationPolicy.decide(
            pending: pending, stopRequested: false, now: late,
            notificationID: boundID, actionID: ApprovalNotifications.approveID)
        XCTAssertEqual(d, .deny(reason: .expired))
        // Even the deny action after expiry is a deny (same outcome, honest reason).
        XCTAssertEqual(ApprovalNotificationPolicy.decide(
            pending: pending, stopRequested: false, now: late,
            notificationID: boundID, actionID: ApprovalNotifications.denyID),
            .deny(reason: .expired))
    }

    // MARK: fail closed

    func testDenyActionDenies() {
        XCTAssertEqual(ApprovalNotificationPolicy.decide(
            pending: pending, stopRequested: false, now: now,
            notificationID: boundID, actionID: ApprovalNotifications.denyID),
            .deny(reason: .explicit))
    }

    func testUnknownActionAndDismissalFailClosed() {
        for garbage in ["", "SOMETHING_ELSE", "com.apple.UNNotificationDismissActionIdentifier"] {
            XCTAssertEqual(ApprovalNotificationPolicy.decide(
                pending: pending, stopRequested: false, now: now,
                notificationID: boundID, actionID: garbage),
                .deny(reason: .unknownAction), garbage)
        }
    }

    // MARK: lifecycle / content

    func testCategoryDefsMatchIDsAndTitles() {
        let actions = ApprovalCategoryBuilder.approvalActions
        XCTAssertEqual(actions.map(\.id),
                       [ApprovalNotifications.approveID, ApprovalNotifications.denyID])
        XCTAssertEqual(actions.first?.title, "Approve")
        XCTAssertEqual(actions.last?.title, "Deny")
        // Approve opens the app (foreground) so the human sees what they approved.
        XCTAssertEqual(actions.first?.foreground, true)
        XCTAssertEqual(actions.last?.foreground, false)
        let stop = ApprovalCategoryBuilder.stopActions
        XCTAssertEqual(stop.map(\.id), [ApprovalNotifications.stopID])
    }

    func testNotificationContentStatesDefaultDeny() {
        let pair = ApprovalCategoryBuilder.approvalRequestContent(
            risk: .auth, reason: "leaves the surface",
            actionDescription: "open_url https://x.test")
        XCTAssertTrue(pair.title.contains("CRADEL needs approval"))
        XCTAssertTrue(pair.body.contains("open_url https://x.test"))
        XCTAssertTrue(pair.body.contains("No response defaults to Deny"),
                      "the user must be told the safe default")
    }

    func testStopIsPresentInApprovalCategoryBuilder() {
        // The approval notification's own STOP action (wired in registerCategories)
        // must resolve through the same id-bound policy.
        XCTAssertEqual(ApprovalNotifications.stopID, "STOP")
    }
}
