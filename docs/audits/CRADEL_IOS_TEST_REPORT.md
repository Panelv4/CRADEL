# CRADEL iOS Test Report

**Scope:** honest record of what was actually executed, where, and what was not.
**Date:** 2026-12-08 · **Branch:** `arena/c81ef63b-phone-agent` · **Head:** `d604f2d`

> **Device-testing status: NOT DEVICE-TESTED.** No physical iPhone or iOS simulator
> session has been run from this repository. Everything below is CI-executed on
> GitHub-hosted macOS runners. Nothing here claims device or simulator *runtime*
> results.

---

## 1. Validation tiers — what ran

| Tier | What it proves | Where | Result |
|---|---|---|---|
| T1 contract tests | Swift CORE conforms to `shared/contract/` shapes (action vocabulary, error kinds, risk tiers, run taxonomy, history/correction formats, audit kinds) | `swift test` on macos-15 | ✅ passed |
| T2 behavior tests | loop, policy floors, approval default-deny, STOP, six-state audit integrity, failure/recovery, DOM surface | `swift test` on macos-15 | ✅ passed |
| T3 wire tests | OpenAI-compatible request shape, 404/malformed/unreachable mapping, local-only floor (URLProtocol mock) | `swift test` on macos-15 | ✅ passed |
| T4 compile validation | Full CRADELApp target (SwiftUI shell, spikes, Keychain) built for iOS Simulator | `xcodebuild -destination 'generic/platform=iOS Simulator'` on macos-15 | ✅ passed |
| T5 simulator runtime | UI tap-through, WKWebView loop on a simulator | — | ⛔ **not run** |
| T6 device runtime | SCK picker, Shortcuts headless run, notification background budget | — | ⛔ **not run — UNVALIDATED** |

**Green run (both workflows, same commit `d604f2d`):**

- iOS workflow run **48020717860** — `CRADELKit swift test` ✅ + `CRADELApp xcodebuild (iOS Simulator)` ✅
- Android workflow run **48020717799** — 617 Kotlin tests, coverage gate, benchmark gate ✅ (proves zero Android regression from this work)

## 2. The Swift suite

**89 XCTest methods across 7 classes** in `ios/Packages/CRADELKit/Tests/CRADELKitTests/`:

| Class | Count (approx.) | Covers |
|---|---|---|
| `LoopTests` | 16 | happy path, approval grant/deny, STOP (before/during approval), screen-gate denial, policy-floor denial, parser retries, exhausted retries, HTTP failure honesty, unchanged-streak abort, ask_user taxonomy, step limit, observe failure, audit sequence invariants, session-end status |
| `ParserTests` | 14 | every `errorKinds` value, prose-wrapped JSON, brace balancing in strings, markdown fences, iOS-specific raw-coordinate refusal, clamp rules |
| `PromptTests` | 8 | capability-gated ACTIONS, screen delimiters, history/summary line formats, attempt-tagged corrections, sensitive-field warning, REJECTED block |
| `PolicyTests` | 13 | empty-screen deny, password floor, URL scheme floor, capability gate, openURL/shortcut approvals, step-by-step, control-action allow, risk-tier contract table |
| `BackendTests` | 7 | request shape (model/messages/temperature/max_tokens/Authorization), 404→`HTTP 404: …`, malformed, unreachable, local-only block (no bytes leave), loopback allow, endpoint classifier |
| `DOMSurfaceTests` | 9 | snapshot parsing, ref addressing, sensitive flag, JS error surfacing, tap/type scripts (incl. password refusal), unsupported-action throw, observation hash stability |
| `RouterGuardApprovalAuditTests` | 14 | task:/profile routing, LoopGuard ladder/reset, ApprovalCoordinator default-deny paths (instant/pass/dismiss/timeout/STOP), audit sequencing + JSONL shape, shortcuts URL encoding, notification content, RoutingSurface delegation |

Every test asserts **behavioral contracts**, not implementation details: a denied or
timed-out approval must produce `false`; `executed` audit events may only appear after
`approved`; `needsInput` must map to `AWAITING_INPUT`, never `FAILED`; the model must
never see a screen the policy denied.

## 3. Iteration history (what CI caught — fixed in sequence)

macOS runners are the only Swift compiler available here; each fix came back from CI:

1. workflow parse error — `hashFiles()` moved from job-level to step-level `if`
2. `case requestObservation()` — empty-tuple enum cases rejected by Swift 6 toolchain
3. `data(for:)` helper shadowed by a local `Data` binding; `ScreenDecision.deny` arity;
   `String.truncated` visibility
4. stale `changed` reference outside its switch binding
5. `DispatchQueue.async(work)` resolving to the `DispatchWorkItem` overload
6. `ScreenDecision` tuple pattern in tests; missing `throws` on a throwing test
7. `httpBody` nil under `URLProtocol` (body lives in `httpBodyStream`) — SIGTRAP crash
8. `RunStatus` raw values aligned to contract spellings; mock `"true"` string vs `Bool`
9. app target: continuation variable shadowing `resume(returning:)`; double-backslash
   string artifacts

## 4. Explicitly NOT validated (blocked or deferred, never claimed)

| Item | Status | How it gets validated |
|---|---|---|
| App UI end-to-end on simulator | not run | local Xcode: `xcodegen && xcodebuild -scheme CRADELApp -destination 'platform=iOS Simulator,name=iPhone 16' run` |
| WKWebView observe→act→verify on live pages | compile-validated only | simulator run of the Browser sheet + `task:` run |
| ScreenCaptureKit (iOS 27 picker) | docs-validated, **not implemented** | `Spikes/ScreenObservationSpike.swift` on an iOS 27 device |
| `shortcuts://run-shortcut` headless behavior | URL unit-tested, **runtime UNKNOWN** | `Spikes/ShortcutsSpike.swift` on device (UNKNOWN #1) |
| Notification Approve/Deny background budget | categories unit-tested, **runtime UNKNOWN** | `Spikes/NotificationApprovalSpike.swift` (UNKNOWN #2) |
| Keychain round-trip | compile-validated; tests use in-memory fallback | device/simulator run of Settings → Save API key |
| Live model endpoint | wire logic unit-tested against mock | user-provided endpoint via Settings → Test connection |
| App Intents / Speech / FoundationModels / Screen Time | not implemented | roadmap M4–M7 |

## 5. Regression posture

- **Android:** unchanged sources; run 48020717799 green (617 tests, coverage ≥80%,
  benchmark baselines intact) — including the P8 cache-hit fix (`need0a55`) that
  restored the gate's reliability on docs-only pushes.
- **No secrets** in any test or fixture; mock Authorization header uses a literal
  `sk-test` against a local URLProtocol stub that never opens a socket.
