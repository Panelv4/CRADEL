import Foundation
import CRADELProtocol
import CRADELCore
import CRADELAdapter

// All spikes live in one file-group for simple compilation with the app target.
// Each entry documents what to do and what is still UNKNOWN. See Spikes.md.

enum Spikes {

    // MARK: 1. ScreenCaptureKit (iOS 27) — NOT RUN, device-required

    static func screenObservationSpikeInstructions() -> String {
        """
        SPIKE: consent-based full-display observation (ScreenCaptureKit, iOS 27+)
        ------------------------------------------------------------
        1. On a device with iOS 27: add SCContentSharingPicker.present() to a debug
           affordance in the Run tab (Apple sample: "Capturing screen content on iOS").
        2. Observe: system picker appears (user consent, app-store-visible purpose);
           after selection an SCStream yields frames of the FULL display including
           other apps; the system recording indicator stays visible.
        3. Confirm NON-goals: no UI element tree of other apps, no input injection —
           capture is observation only.
        Status: Apple documentation validated; NOT implemented in prototype v1;
        runtime UNVALIDATED on device.
        """
    }

    // MARK: 2. App Intents — NOT RUN, device-required

    static func appIntentsSpikeInstructions() -> String {
        """
        SPIKE: App Intents / App Shortcuts
        ------------------------------------------------------------
        1. Define `StartCRADELTaskIntent: AppIntent` (iOS 16+) with a `task` parameter.
        2. Build an AppShortcutsProvider so the intent appears in Shortcuts/Siri.
        3. Observe: perform() runs without opening the UI (headless) — confirm the
           FGS-equivalent semantics do NOT exist: iOS may suspend the app instead.
        Status: official docs validated; NOT implemented in prototype v1.
        """
    }

    // MARK: 3. Shortcuts bridge — NOT RUN (UNKNOWN #1: headless input behavior)

    static func shortcutsSpikeInstructions() -> String {
        """
        SPIKE: shortcuts://run-shortcut with input-as-text (UNKNOWN #1)
        ------------------------------------------------------------
        1. Create a user Shortcut "CRADEL Echo" that accepts text input and shows it.
        2. From CRADEL: URLLaunchShortcutRunner.run(name: "CRADEL Echo", input: "hi").
        3. Observe: does the shortcut run headlessly (app returned to foreground,
           no Shortcuts UI)? Is `input-as-text` honored? What happens if the name
           is wrong or Shortcuts was deleted (open fails vs no-op)?
        Status: URL construction unit-tested; runtime BEHAVIOR UNKNOWN — this is
        the single most important device experiment for run_shortcut.
        """
    }

    // MARK: 4. Notification approval — NOT RUN (UNKNOWN #2: background budget)

    static func notificationApprovalSpikeInstructions() -> String {
        """
        SPIKE: notification-based approval (UNKNOWN #2: background time budget)
        ------------------------------------------------------------
        1. Register ApprovalCategoryBuilder categories (Approve/Deny with
           .foreground on Approve, customDismissAction on the category).
        2. Schedule an approval while backgrounding the app; tap Approve from the
           notification: confirm the action handler runs without foregrounding and
           how long the system gives it.
        3. Confirm default-deny: dismissing or ignoring expires the approval.
        Status: category construction unit-tested; presentation/runtime NOT RUN.
        """
    }

    // MARK: 5. Model integration — NOT RUN (wire logic unit-tested instead)

    static func modelIntegrationSpikeInstructions() -> String {
        """
        SPIKE: real endpoint round-trip
        ------------------------------------------------------------
        1. Settings → Base URL/Model/API key (e.g. a local llama.cpp / Ollama
           server, or a hosted OpenAI-compatible endpoint with local-only OFF).
        2. Tap "Test connection" — expect one short completion.
        3. Start `task: tap the first button` and watch a full loop.
        Status: request/response/error mapping are unit-tested against a mocked
        URLProtocol in CI; a live run needs YOUR endpoint and has not been
        performed from this repository.
        """
    }
}
