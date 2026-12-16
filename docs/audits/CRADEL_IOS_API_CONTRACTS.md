# CRADEL iOS API Contracts

**Companion to:** `CRADEL_IOS_ARCHITECTURE.md` · **Data contracts:** `shared/contract/` ·
**Date:** 2026-12-03

This file defines (a) the Swift seam interfaces the iOS CORE is coded against, and
(b) the **Checkpoint 2 technical validation matrix** for every Apple API the prototype
touches or defers — with honest status labels.

**Status labels:** `docs-validated` = confirmed against official Apple documentation
(linked) · `unit-tested` = exercised by automated tests in CI · `compile-validated` =
built for iOS Simulator by CI, never run · `device-required` = runtime behavior needs a
physical device/manual run; **not claimed** · `roadmap` = designed, not implemented.

---

## 1. Layer contracts (Swift)

### 1.1 Observation

```swift
/// A structured snapshot of whatever surface the adapter can legally read.
/// `id` is a content hash: verification compares ids, never screenshots.
public struct ScreenObservation: Equatable, Sendable {
    public let id: String              // stable hash of text+elements (sha256 prefix)
    public let surface: String         // "web:<url>" | "ownui" | "capture" | "fake"
    public let title: String?
    public let text: String            // flat readable text (DOM/a11y equivalent)
    public let elements: [UIElement]   // addressable, actionable only
    public let sensitiveFieldsPresent: Bool   // password-like inputs on this surface
    public let via: String             // adapter id that produced this
    public let capturedAt: Date
    public var isEmpty: Bool { text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
}

public struct UIElement: Equatable, Sendable, Codable {
    public let ref: String       // adapter-stable reference for THIS observation ("e7")
    public let role: String      // button | link | input | textarea | checkbox | text | …
    public let label: String     // accessible name / text / placeholder
    public let value: String?
    public let enabled: Bool
    public let actionable: Bool  // adapter guarantees execute(.tap(ref)) is meaningful
}
```

### 1.2 Actions and results

```swift
public enum ScrollDirection: String, Codable, Sendable { case up, down, left, right }

/// Exactly the union of shared/contract/action-schema.json (+ iosExtensions).
public enum AgentAction: Equatable, Sendable {
    case tap(ref: String)
    case typeText(ref: String, text: String)
    case scroll(direction: ScrollDirection, ref: String?)
    case openURL(url: String)
    case runShortcut(name: String, input: String?)   // ios extension
    case wait(ms: Int)
    case askUser(question: String)
    case done(summary: String)
    case fail(reason: String)
    case requestObservation()                        // ios extension (contract: request_screenshot)
}

/// What the adapter ACTUALLY did. Optimism is a bug: only `.executed` means side effects.
public enum ExecutionResult: Equatable, Sendable {
    case executed(detail: String, changed: Bool?)   // changed: nil = adapter cannot tell
    case failed(reason: String)
    case denied(reason: String)                     // adapter/capability refusal (no side effect)
    case cancelled(reason: String)                  // STOP landed during execution
}
```

### 1.3 Policy and authorization

```swift
public enum RiskTier: String, Sendable { case low, medium, high }
public enum RiskClass: String, Sendable {   // ranks/tiers per shared/contract/policy-vocabulary.v2.json (DEF-2; v1 preserved)
    case benign, sensitive, financial, destructive, install, securitySettings, auth
    public var rank: Int { … }              // 0…6, identical to Android PolicyModels.RiskClass
    public var tier: RiskTier { … }          // benign low; sensitive/destructive/install medium; financial/securitySettings/auth high
    public var label: String { … }           // UI: enum-style name ("FINANCIAL")
    public var auditPhrase: String { … }     // audit vocabulary (DEF-3): Android phrase ("money")
}

public enum PolicyDecision: Equatable, Sendable {
    case allow
    case requireApproval(risk: RiskClass, reason: String, rule: String)
    case deny(reason: String, rule: String)
}

public enum ScreenDecision: Equatable, Sendable {
    case allow
    case deny(reason: String)
}

public protocol PolicyEvaluating: Sendable {
    func checkScreen(_ observation: ScreenObservation) -> ScreenDecision
    func checkAction(_ action: AgentAction,
                     observation: ScreenObservation,
                     task: String) -> PolicyDecision
}

/// MUST default-deny. iOS production impl adds a timeout clock (default 120 s, injectable).
public protocol ApprovalAuthorizing: Sendable {
    func request(risk: RiskClass, reason: String, actionDescription: String) async -> Bool
}
```

### 1.4 Model backend

```swift
public protocol ModelBackend: Sendable {
    func complete(system: String, user: String,
                  temperature: Double, maxTokens: Int) async throws -> ModelReply
}

public struct ModelReply: Equatable, Sendable {
    public let text: String            // raw model text (before JSON extraction)
    public let finishReason: String?
    public let promptTokens: Int?
    public let completionTokens: Int?
}

public enum LlmFailure: Error, Equatable, Sendable {   // mirrors Kotlin LlmFailure
    case unreachable(detail: String)
    case http(code: Int, detail: String)               // "HTTP 404: …" parity
    case malformed(detail: String)
    case policyBlocked(detail: String)
    case timedOut(seconds: Int)
}
```

### 1.5 Session seams

```swift
public protocol AgentSurface: Sendable {
    var id: String { get }
    var capabilities: Set<Capability> { get }
    func observe() async throws -> ScreenObservation
    func execute(_ action: AgentAction) async throws -> ExecutionResult
}

public enum Capability: String, Sendable, Codable {
    case webSurface, ownUI, openURL, runShortcut, screenCapture, notificationApprovals
}

public protocol StopSwitch: AnyObject, Sendable {
    var isStopRequested: Bool { get }
    func requestStop()
    var stopEvents: AsyncStream<Void> { get }   // loop collects to abort promptly
}

public enum AuditEventKind: String, Sendable, Codable {
    case sessionStart, observed, assumed, proposed, approved, denied,
         executed, failed, verified, stopped, error, sessionEnd
}

public struct AuditEvent: Equatable, Sendable, Codable {
    public let seq: Int                 // per-session, gap-free
    public let at: Date
    public let sessionID: String
    public let step: Int
    public let kind: AuditEventKind
    public let payload: [String: String]  // flat, redacted, never credentials
}

public protocol AuditSink: Sendable {
    func append(_ event: AuditEvent) async
}
```

### 1.6 Run taxonomy (mirrors `shared/contract/run-taxonomy.json`)

```swift
public enum RunOutcome: Equatable, Sendable {
    case success(summary: String)
    case failed(reason: String)
    case needsInput(question: String)     // waiting for the human — never "failure"
    case stoppedByUser
    case aborted(reason: String)
    case timedOut(reason: String)
}
public enum RunStatus: String, Sendable {
    case idle, running, awaitingModel, acting, recovering, awaitingApproval,
         done, failed, stopped, timedOut, unverified, interrupted, awaitingInput
}
// statusForOutcome mirrors the Kotlin table, incl. Success→unverified when last executed
// step was not verified.
```

### 1.7 Loop entry point

```swift
public struct LoopConfig: Sendable {
    public let task: String
    public let maxSteps: Int              // default 30 (Android parity)
    public let maxRuntimeMs: Int
    public let maxRetriesPerStep: Int     // default 2 (3 attempts)
    public let unchangedAbortStreak: Int  // default 5
    public let temperature: Double
    public let maxOutputTokens: Int
    public let historyKeepVerbatim: Int   // default 8 (Android parity)
    public let stepDelayMs: UInt64        // settle time after execution
}

public final class AgentLoop: @unchecked Sendable {
    public init(surface: AgentSurface, backend: ModelBackend, policy: PolicyEvaluating,
                approvals: ApprovalAuthorizing, stop: StopSwitch, audit: AuditSink,
                capabilities: Set<Capability>, config: LoopConfig,
                approvalTimeoutSeconds: TimeInterval = 120)
    public func run() async -> RunOutcome
    public private(set) var steps: [StepRecord]   // UI mirrors these; never trusted over audit
}
```

---

## 2. Apple API validation matrix (Checkpoint 2)

| API | Purpose in CRADEL iOS | OS / hardware | Permission / entitlement | Official source | Status in this repo |
|---|---|---|---|---|---|
| **URLSession** (+ `URLProtocol` mock) | OpenAI-compatible backend: chat, errors, metrics | iOS 16+ | ATS (https; loopback exception for `http://127.0.0.1`) | [URLSession](https://developer.apple.com/documentation/foundation/urlsession) | **unit-tested** (mock server tests in CI) + docs-validated |
| **WKWebView / `evaluateJavaScript`** | In-app browser observation + execution (the demonstrable surface) | iOS 14+ / macOS 11+ | none (own content) | [WKWebView](https://developer.apple.com/documentation/webkit/wkwebview) | **docs-validated**; impl **compile-validated** (CI); runtime = simulator/device **not claimed** |
| **UNUserNotificationCenter** categories + actions | Approve/Deny/STOP notification buttons; background handling without foregrounding | iOS 10+ | notification authorization | [Handling notifications](https://developer.apple.com/documentation/usernotifications/handling-notifications-and-notification-related-actions) | **docs-validated**; category construction **unit-tested**; presentation runtime = device-required |
| **`shortcuts://run-shortcut`** | `run_shortcut` action bridge | iOS 12+ (Shortcuts installed) | none to *send*; target scheme must exist | community-documented URL scheme; Shortcuts docs for user-side setup | **docs-validated**; URL construction **unit-tested**; **headless-run behavior = device-required UNKNOWN** (M0 spike) |
| **App Intents / App Shortcuts** | Expose "Start/Stop CRADEL task" to Siri/Shortcuts (post-prototype) | iOS 16+ | none | [Getting started with App Intents](https://developer.apple.com/documentation/appintents/getting-started-with-the-app-intents-framework) | **roadmap** (not implemented in prototype) |
| **ScreenCaptureKit `SCContentSharingPicker`** | Consent-based full-display observation (iOS 27 path) | **iOS 27+** | `NSScreenCaptureUsageDescription`; user picker; `screen-capture` background mode if background | [Capturing screen content on iOS](https://developer.apple.com/documentation/screencapturekit/capturing-screen-content-on-ios) (Apple sample) | **docs-validated** (sample fetched during discovery); skeleton **compile-guarded** (`#if os(iOS) && canImport(ScreenCaptureKit)`, `@available(iOS 27, *)`); **runtime device-required — NOT IMPLEMENTED as working** |
| **ReplayKit Broadcast Upload Extension** | Whole-screen frames on iOS ≤ 26 | iOS 12–26 | user starts broadcast from Control Center; 50 MB extension cap | [ReplayKit](https://developer.apple.com/documentation/replaykit) | **roadmap** (alternative to SCK; not implemented) |
| **SwiftUI accessibility (own app)** | Future own-UI surface (act on CRADEL's own controls) | iOS 13+ | none | [Accessibility](https://developer.apple.com/documentation/accessibility) | **roadmap** (protocol supports it via `Capability.ownUI`; no adapter yet) |
| **Keychain (`kSecClass`)** | API-key storage | iOS 2+ | app keychain access group (default) | [Keychain services](https://developer.apple.com/documentation/security/keychain_services) | impl **compile-validated**; behind `KeySecretStoring` protocol so tests use in-memory fake — keychain runtime **device/simulator-required** |
| **Speech framework** | Voice input (post-prototype) | iOS 10+ (`SpeechAnalyzer` iOS 26+) | mic + speech-recognition prompts | [SFSpeechRecognizer](https://developer.apple.com/documentation/speech/sfspeechrecognizer) | **roadmap** (discovery §6.6) |
| **FoundationModels** | Keyless local model rung (post-prototype) | iOS 26+, Apple Intelligence hardware | Apple Intelligence enabled | [FoundationModels](https://developer.apple.com/documentation/foundationmodels) | **roadmap** (discovery §6.11) |
| **FamilyControls / ManagedSettings** | Shield-based denylist analogue | iOS 15+ | **restricted entitlement** (request to Apple) | [FamilyControls](https://developer.apple.com/documentation/familycontrols) | **roadmap / deferred** — entitlement friction documented in discovery §6.10 |
| **UIKit `UIApplication.open`** | `open_url` / scheme launches | iOS 2+ | scheme registered by target app; `LSApplicationQueriesSchemes` only for *querying* | [open(_:options:completionHandler:)](https://developer.apple.com/documentation/uikit/uiapplication/1649533-open) | impl **compile-validated**; runtime device-required |

### 2.1 Isolated experiments (`ios/App/Spikes/`)

Each spike is a small, self-contained Swift file compiled with the app target (so CI
proves it builds) but **never auto-executed**. Status is stated inside each file.

| Spike | Question it answers | Expected observation | Status |
|---|---|---|---|
| `ScreenObservationSpike.swift` | Does the SCK picker yield full-display frames on iOS 27? | system picker → `SCStream` frames while other apps visible; indicator shown | **not run — device-required** |
| `AppIntentsSpike.swift` | Can the app's own intents be invoked from Shortcuts/Siri? | intent appears in Shortcuts; perform() runs | **not run — device-required** |
| `ShortcutsSpike.swift` | Does `shortcuts://run-shortcut?name=` run headlessly with input? | shortcut runs; returns to app; input received | **not run — device-required (UNKNOWN #1)** |
| `NotificationApprovalSpike.swift` | Background Approve/Deny handling time budget | action handled without foregrounding; default-deny on expiry | **not run — device/simulator manual (UNKNOWN #2)** |
| `ModelIntegrationSpike.swift` | Real endpoint round-trip (user-entered URL/key) | one JSON action reply; 404 maps to readable error | **not run — needs user endpoint; unit tests cover the wire logic instead** |

### 2.2 Compile guards used (so CI never lies)

- `#if os(iOS)` — UIKit/notification-presentation code excluded from macOS `swift test`.
- `#if canImport(WebKit)` — DOM adapter excluded where WebKit is absent.
- `#if os(iOS) && canImport(ScreenCaptureKit)` + `@available(iOS 27, *)` — SCK skeleton
  compiles only when the SDK carries it; empty otherwise.
- No private symbols, no undocumented entitlements, no `dlsym`/`NSClassFromString` tricks
  (Guideline 2.5.1 posture — discovery §7.2).

---

## 3. Error taxonomy mapping (Kotlin → Swift)

| Kotlin `LlmFailure` | Swift `LlmFailure` | Loop behavior (both) |
|---|---|---|
| `Unreachable(detail)` | `.unreachable(detail)` | fail fast — never retried as malformed |
| `Http(code, detail)` → `"HTTP $code: $detail"` | `.http(code:, detail:)` same rendering | fail fast; iOS adds Settings hint text for 404-model (parity with Android PR #22) |
| `Malformed(detail)` | `.malformed(detail)` | fail fast with honest "unusable response" |
| `PolicyBlocked(detail)` | `.policyBlocked(detail)` | fail fast (local-only / ATS violation) |
| timeout (measured, not thrown) | `.timedOut(seconds:)` | counted, then fail fast — same as Android |

Parser failures are **not** `LlmFailure` — they are `ActionParser.ErrorKind` retries with
attempt-tagged corrections (contract: `action-schema.json.errorKinds`).

## 4. Change ritual

Same as `shared/contract/README.md`: behavior changes start in Kotlin (shipping product)
or are added as `iosExtensions`/iOS-only contracts; this file updates in the same PR as
the Swift code it describes; CI (`swift test` + `xcodebuild`) must be green before merge.

---

## §9. Remediation addenda (2026-12 pass) — additive only

Nothing above changed; these entries document behavior added by the remediation pass.

### 9.1 Transport policy (`TransportPolicy`)
- Every network load is validated pre-bytes: `https` allowed; `http` allowed **only**
  for loopback hosts (`localhost`, `127.0.0.1`, `::1` — normalized: lowercase, no
  trailing dot; lookalikes such as `127.0.0.1.evil.com` are not loopback); all other
  schemes refused (`transport.scheme`); local-only mode refuses non-loopback
  (`transport.local-only`). Rules: `transport.cleartext`, `transport.scheme`,
  `transport.local-only`.
- Redirects: https→http public downgrade refused; non-http(s) redirect target refused;
  cross-origin redirects follow **without** `Authorization`/`Cookie`. A refused
  redirect surfaces as `LlmFailure.policyBlocked` (never as a generic HTTP error).
- WKWebView navigations apply the same policy via `decidePolicyFor` (including after
  server redirects); violations are surfaced on the browser overlay.

### 9.2 Response-format rung
- Requests send `response_format: {"type":"json_schema","json_schema":{"name":"agent_action",…}}`
  by default plus `top_p: 0.95`, `Accept: application/json`.
- If the endpoint rejects it with HTTP 400 mentioning `response_format`/`json_schema`/
  `structured output`, the backend retries **once** without `response_format` and
  records `lastResponseFormatRung = "prompt_only"` — the fallback is recorded, never
  hidden. Unrelated 400s never trigger the fallback.
- Read timeout default **180 s** → `LlmFailure.timedOut`; other transport failures →
  `.unreachable` with retries at backoff `[0,500,2000]` ms (timeouts are never retried).

### 9.3 Untrusted content (iOS additive)
- `UntrustedContent.scan` mirrors Android's categories (`instruction_override`,
  `secret_exfiltration`, `agent_directed` = HIGH; `payment_or_destructive` = LOW),
  max 5 findings, dedupe by phrase.
- Audit kind `untrustedInput` (additive, documented in `audit-schema.json → iosProfile`).
- Policy rule `untrusted.content`: a **side-effecting** proposal carrying HIGH-severity
  injection text is denied (control actions are never scanned). iOS-additive defense;
  Android relies on prompt guidance alone.

### 9.4 Risk grounding / confirmRiskyActions (iOS, DEF-1 = Android parity)
- Rule ids `escalation.grounded` and `escalation.grounded.confirm-off`
  (contract v2 `ruleIds`; pattern `<escalation-rule>.confirm-off`).
- Decision flow mirrors Android `PolicyEngine.decide()` exactly:
  - LOW (benign) → allow (step-by-step may still confirm).
  - **HIGH** (`financial`, `securitySettings`, `auth`) → approval required in
    **both** confirm modes; the flag never bypasses a mandatory category and task
    text never covers it (DEF-1 fix).
  - MEDIUM + confirm ON → approval required.
  - MEDIUM + confirm OFF → `destructive`/`install` refused outright
    (fail closed, `escalation.grounded.confirm-off`); ordinary `sensitive` sends allowed.
- Password/scheme/capability/untrusted floors and the always-approval `url.launch` /
  `shortcut.execute` rules apply identically in both modes.
- Cross-platform enforcement: `shared/contract/policy-parity-vectors.json` is executed
  by iOS `PolicyParityTests` **and** Android `PolicyParityVectorsTest` (identical vectors).

### 9.5 Approval evidence
- `approved` audit events carry `observationId` + `action` (grant scope = screen hash +
  exact action line), plus `rule`/`risk`/`source`.
- Audit `risk` field vocabulary (DEF-3): Android phrases (`money`,
  `login / password`, …) via `RiskClass.auditPhrase` — pinned by contract v2
  `auditRiskVocabulary`; older iOS audit lines may carry enum-style names (append-only
  history, readers accept both during migration).
- Approval prompts render the element label: `tap "Submit" (e3)`.

### 9.6 Notification approvals (iOS)
- Pure decision core `ApprovalNotificationPolicy`: id binding (stale/duplicate events
  ignored), STOP precedence, expiry deny, unknown/dismissal → deny.
- Presentation (`UNUserNotificationCenter`) is compile-validated and policy-unit-tested
  only — never executed on simulator/device.

### 9.7 Audit JSONL profile
- See `shared/contract/audit-schema.json → iosProfile`: daily file
  `Documents/audit/audit-yyyy-MM-dd.jsonl`, flat `{seq,timestamp,runId,step,kind,…}`,
  redaction of credential-shaped keys/values before write, malformed lines skipped and
  counted, failures surfaced via `AuditLog.diagnostics()` and in Settings.
