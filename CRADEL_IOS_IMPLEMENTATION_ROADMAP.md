# CRADEL iOS Implementation Roadmap

**Status legend:** ✅ done (CI-validated) · 🚧 next · ⏳ later · ⛔ blocked-by-OS
(kept only with a supported alternative)

Date: 2026-12-08 · Contract: `shared/contract/` · Architecture: `CRADEL_IOS_ARCHITECTURE.md`

---

## M0 — Shared contract ✅

Written specs extracted from the shipping Kotlin sources: action schema, policy
vocabulary + floors, audit schema, run taxonomy, prompt contract. Zero Android code
changes; iOS conforms to the document, not to a copy of Kotlin. *(Commits `6f8b072`.)*

## M1 — Intelligence core (CRADELKit package) ✅

`ios/Packages/CRADELKit` with CRADELProtocol / CRADELCore / CRADELAdapter and
**89 XCTests** covering contract shapes, loop behavior, policy floors, approvals,
STOP, audit integrity, wire errors. CI: `swift test` on macos-15, green run
**48020717860**. *(Commits `4055af6`…`d604f2d`.)*

## M2 — Prototype app shell ✅ (compile-validated)

XcodeGen project + SwiftUI Chat/Run/Settings, WKWebView browser surface,
Keychain key storage, approval sheet, STOP, six-state step chips, JSONL audit
export, five documented spikes. CI: `xcodebuild` for iOS Simulator, green run
**48020717860**. **Runtime on a simulator is NOT yet exercised — first M3 item.**

## M3 — Runtime validation (simulator + device) 🚧 — next

1. Local simulator pass: launch, load a page, run `task: …` end-to-end on the DOM
   surface; confirm approval sheet, STOP, audit export. Record results here and in
   the test report (T5).
2. Device: `ShortcutsSpike` (UNKNOWN #1 — headless input behavior), then
   `NotificationApprovalSpike` (UNKNOWN #2 — background budget), then
   `ModelIntegrationSpike` against a live endpoint.
3. Update `CRADEL_IOS_API_CONTRACTS.md` statuses from `device-required` to measured.

**Exit criteria:** one full observe→propose→approve→execute→verify loop observed on
a physical device, with audit JSONL showing all six states.

## M4 — Own-UI surface + App Intents 🚧

- `Capability.ownUI` adapter: act on CRADEL's own SwiftUI controls via accessibility
  identifiers (fully supported, own app only) — gives a second real surface beyond
  the web view.
- `StartCRADELTaskIntent: AppIntent` + `AppShortcutsProvider` so tasks can start from
  Shortcuts/Siri. **No headless background claims** — an intent run is user-initiated.

## M5 — Screen observation for non-DOM content ⏳ (iOS 27 path)

Implement `ScreenCapturing` with `SCContentSharingPicker` + `SCStream`
(`@available(iOS 27.0, *)`), NSScreenCaptureUsageDescription already declared in
project.yml. Requirements: user picker every time, visible OS indicator, foreground
session. ReplayKit broadcast extension remains the ≤iOS 26 fallback study.
**Never** a hidden capture; vision analysis keeps the password-field deny floor.

## M6 — Voice & speech ⏳

SFSpeechRecognizer (or SpeechAnalyzer on iOS 26+) with mic permission strings,
on-device recognition preferred; AVSpeechSynthesizer for read-out. Background mic
not requested.

## M7 — Keyless model rung ⏳

FoundationModels (`SystemLanguageModel.availability`) behind the same `ModelBackend`
seam — zero API key, ~4096-token session documented as a hard budget. Falls back to
the OpenAI-compatible backend when unavailable.

## M8 — Screen-Time denylist analogue ⏳ (entitlement-gated)

FamilyControls/ManagedSettings can only **shield** app usage (opaque tokens,
restricted entitlement request to Apple). Design: settings-driven shield list as a
supported alternative to Android's package denylist. No promise of parity.

## M9 — Release engineering ⏳

CI matrix (unit on every push, device farm later), TestFlight internal track,
App Review posture review against Guidelines 2.5.1/2.5.4/2.5.14 using the
discovery report's checklist, privacy nutrition labels for screen/mic usage.

---

## Won't do (architectural constraints — supported alternatives only)

| Android capability | iOS stance |
|---|---|
| AccessibilityService cross-app observation | ⛔ no API — consent-based SCK capture (M5) or own surfaces only |
| Cross-app gesture injection | ⛔ impossible — App Intents/Shortcuts (M4) |
| Floating overlay | ⛔ no window overlay — in-app Run tab / widgets |
| Persistent Autopilot | ⛔ no background execution — user-initiated runs |
| Global STOP overlay | ⛔ in-app STOP + notification STOP category |

Every line above is enforced by the capability gate in `PolicyEngine`: if the
platform cannot back an action, the action is **denied before the adapter**, so the
system can never pretend a feature exists.
