# CRADEL iOS — Release Readiness

**Status: NOT READY FOR RELEASE.** Green CI ≠ release ready. This document is the
single source of truth for what has been validated, how, and what remains. It is
updated only with evidence; statuses are never upgraded without a artifact behind them.

Remediation base: post-prototype audit `CRADEl_IOS_POST_PROTOTYPE_AUDIT.md` (§11 holds
the per-finding disposition). This pass implements P0.1–P0.6 and P1.1–P1.4 of the
mission plan; P2 phases are in progress/roadmap as marked.

---

## 1. Purpose and scope

Scope: iOS only (`ios/`, `shared/contract/` additive notes). No Android production
code was changed in this pass. No feature work beyond what the remediation plan
mandates (notification approvals, risk grounding and session resume are remediation
of audit findings B6/B7/B2, not new product features).

## 2. Status vocabulary (normative)

| Status | Meaning | Evidence required |
|---|---|---|
| `docs-validated` | Correctness argued from reviewed source/docs only | this document + cited files |
| `unit-tested` | Exercised by package unit tests in CI | green `swift test` run on the commit |
| `compile-validated` | Compiles for its declared destination | green `xcodebuild` for that destination |
| `simulator-tested` | Actually executed on an iOS simulator | simulator run log (job, timestamp, result) |
| `device-tested` | Actually executed on physical hardware | device run log — **none exists** |
| `roadmap` | Intentionally deferred with rationale | section 10 |
| `blocked` | Cannot proceed without external input | section 10 |

Rules: a status may only move rightward in this table when its evidence artifact is
linked here. `compile-validated` never implies `simulator-tested`; `unit-tested` never
implies any runtime status.

## 3. Release decision (one of four)

1. ~~RELEASE-READY~~
2. ~~READY FOR DEVICE VALIDATION~~
3. **CONDITIONALLY READY FOR VALIDATION** ← current: all code-level remediation is in,
   CI is the gate, and simulator/device validation is the outstanding work.
4. ~~NOT READY — remediation incomplete~~ (code remediation is complete; this flips
   back from (3) only if CI or validation fails)

The release itself remains **blocked on Phase B/C evidence** (sections 8–10).

## 4. Finding disposition summary

Full table: `CRADEl_IOS_POST_PROTOTYPE_AUDIT.md` §11. Headline:

- **Resolved (code + tests):** B3 audit persistence, B4 prompt security, B5 backend
  parity + cleartext + redirects + STOP cancellation, B7 dead confirmations toggle,
  S1/S2/S4/S6/S7, §3.1, §3.8, §3.9 (cancellation part).
- **Partial (documented remainder):** B2 (multi-turn chat in prompt still absent),
  §3.6 (no Android-style single-use approval ledger — sequential loop + DOM binding
  covers the identified exposure), §3.7 (contract fields `rung`, `requestHash`,
  `latenciesMs`, `relevance`, `policyExplain` not yet emitted).
- **Open-runtime:** B1/B6 presentation (notification UI never executed on a
  simulator/device), extra-settle verification beat.
- **Open-roadmap:** Gemini adapter, recovery ladder T1, SCK/App Intents/Speech,
  `INTERRUPTED` vs service-teardown event (no service on iOS).

## 5. Test evidence (split by kind)

**Evidence run (release candidate for this pass):**
GitHub Actions run `48071529816` on `c707225fce6ab47c6a5c512aaa01795535eda3ea`
(2026-12-08, conclusion **success**):

| Job | Result | Kind |
|---|---|---|
| `CRADELKit swift test (macOS runner)` | ✅ success | unit-tested |
| `CRADELApp xcodebuild (iOS Simulator)` | ✅ success | compile-validated |
| `CRADELApp simulator launch smoke` | ✅ success — annotation: *"SIMULATOR LAUNCH SMOKE PASSED — CRADELApp stayed alive 8s after launch (first runtime execution in this repo)"* | simulator-tested (launch-level) |
| `Build debug APK` (Android, same SHA) | ✅ success | no Android regressions |

**Unit tests:** 190 test methods across 17 test files (10 new suites in this pass:
`AuditPersistenceTests`, `SessionContinuityTests`, `UntrustedContentTests`,
`TransportPolicyTests`, `BackendParityTests`, `StopTimingTests`,
`NotificationApprovalTests`, `ReferenceBindingTests`, `ConfirmRiskyActionsTests`,
`ApprovalLifecycleTests` — plus the pre-existing 89). Command:
`swift test --package-path ios/Packages/CRADELKit`.

**Compile-validated:** `xcodebuild -project CRADELApp.xcodeproj -scheme CRADELApp
-destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO build`
(green on the run above).

**Simulator-tested:** launch smoke on the run above — iPhone 16 simulator, install,
launch, process alive after 8 s. **Launch-level only.** Deeper scripted walkthrough:
roadmap (section 10).

**Device-tested:** **NONE. No physical device has ever run this app.**

**Commands to reproduce:** the three commands above, on a macOS host with Xcode 16+.

## 6. Security invariants and regression coverage

| Invariant | Enforced by | Regression test |
|---|---|---|
| Audit is durable, append-only, redacted, schema-compatible | `AuditStore`/`AuditLog` | `AuditPersistenceTests` |
| Session restore never replays actions; resume = fresh observation | `SessionRestorer` | `SessionContinuityTests` |
| Screen content is data, never instructions | `PromptBuilder` SECURITY + `UntrustedContent` + policy deny | `UntrustedContentTests` |
| Public cleartext blocked; loopback is the only documented exception; no https→http downgrade; credentials stripped cross-origin | `TransportPolicy` + redirect delegate + WKNavigationDelegate | `TransportPolicyTests` |
| Password fields never typed; scheme floor; capability gates; untrusted-content deny hold **regardless of any setting** | `PolicyEngine` floors | `ConfirmRiskyActionsTests`, `PolicyTests` |
| STOP cancels the real network request; cancellation ≠ network failure; stop is audited at every exit | cancellable `perform` + loop catches | `StopTimingTests` (5 timings) |
| Approvals: default-deny, instant-deny at 0, expiry deny, STOP precedence, exactly-once | `ApprovalCoordinator` | `ApprovalLifecycleTests` |
| Notification approvals: id-bound, expiry deny, fail-closed, no duplicate authorization | `ApprovalNotificationPolicy` | `NotificationApprovalTests` |
| DOM refs bound to the observation; stale refs denied before touching the page | `DOMSurface` fingerprints | `ReferenceBindingTests` (8 cases) |
| `confirmRiskyActions` is real and only ever adds confirmations | `RiskGrounder` | `ConfirmRiskyActionsTests` |
| Backend: top_p 0.95, json_schema rung with honest fallback, 180 s, taxonomy, retries | `OpenAICompatBackend` | `BackendParityTests` |

No test mocks a production implementation to manufacture a pass; stubs are
URLProtocol/wire-level or injected doubles at declared seams only.

## 7. Contract and Android parity

Additive contract changes this pass (all documented in the contract files themselves):
`audit-schema.json` → `iosProfile`; `policy-vocabulary.json` → `escalation.grounded`
rule id. No existing shared key, spelling, or semantic was changed.

| Area | Android | iOS now | Parity |
|---|---|---|---|
| Audit storage | daily JSONL, append-only | daily JSONL, append-only, redacted, tolerant reader | ✅ profile-documented |
| Prompt SECURITY | present | present (P0.3) | ✅ |
| Injection scan | `UntrustedContent` | ported, same categories/cap | ✅ (+ iOS additive action-level deny) |
| top_p / read timeout | 0.95 / 180 s | 0.95 / 180 s | ✅ |
| json_schema rung + fallback | capability detect | capability detect, rung recorded | ✅ (audit `rung` field not yet emitted — §4) |
| Timeout taxonomy | `.timedOut` distinct | `.timedOut` distinct | ✅ |
| Transport retries | 0/500/2000, timeouts not retried | same | ✅ |
| Cleartext public | blocked (platform default) | blocked (+ATS, app-layer) | ✅ |
| STOP cancels request | OkHttp cancel | URLSession cancel via Swift concurrency | ✅ |
| Session persistence | DataStore chat + run row | JSON chat + run row + classification | ✅ (prompt multi-turn: gap) |
| ask_user resume | resume re-issues task | answer + fresh-observation resume | ✅ semantics |
| Background approvals | notification actions | notification actions (id-bound) | ✅ code / ⚠ runtime-untested |
| confirmRiskyActions | real (contract `.confirm-off`) | real (grounded, iOS-stronger floors) | ⚠ semantics differ by design — documented |
| Approval fingerprint ledger | `ActionFingerprint` claim() | observationId+action in audit; sequential loop | ⚠ partial — roadmap |
| DOM ref staleness | tree re-read | fingerprint recheck in execute scripts | ✅ |
| Element label in approval | yes | yes (P1.3/S7) | ✅ |

Platform differences that are **deliberate and documented** (never silently merged):
iOS has no cross-app surface (no package denylist, no FLAG_SECURE equivalent);
`open_url`/`run_shortcut` always require approval on iOS regardless of settings;
WKWebView ≠ unrestricted iPhone automation.

## 8. Validation performed vs not performed

**Performed (all on run `48071529816` / `c707225`, 2026-12-08):** package unit
tests (190 methods green), simulator-destination app compile (green), simulator
launch smoke (green — install + launch + 8 s survival). **Not performed:** any device run; any scripted multi-step walkthrough;
live-endpoint runs from a simulator/device; notification UI interaction; speech,
Shortcuts, ScreenCaptureKit spikes (all roadmap with device-first spikes).

## 9. Known limitations (honesty list)

1. Observation is the in-app WKWebView only — never other apps' UI.
2. Multi-turn conversation context is not sent to the model (single-shot prompts).
3. Audit does not yet emit `rung`/`requestHash`/`latenciesMs`/`relevance`/
   `policyExplain` contract fields.
4. Notification approval presentation is compile- and policy-tested only.
5. No background execution: iOS suspension rules apply (documented in
   `docs/audits/CRADEL_IOS_ARCHITECTURE.md`).
6. Verification settle-timing (extra re-observe beat) not yet exercised at runtime.
7. `Phone-agent-complete.zip` in the workspace is untracked and must never be committed.
8. **Known contract discrepancy (not silently fixed):** `shared/contract/
   policy-vocabulary.json` lists AUTH as MEDIUM and SENSITIVE as HIGH and omits the
   Android source's DESTRUCTIVE/INSTALL classes; the Android implementation ranks
   AUTH HIGH and SENSITIVE MEDIUM. iOS follows the contract file as written (its
   five-class enum matches it). Correcting the contract to Android source truth is a
   coordinated, documented change deferred to a dedicated pass — flagged here so no
   one mistakes the file for verified Android-source parity.

## 10. Device-required / roadmap items (with pass criteria)

| Item | Phase | Pass criteria |
|---|---|---|
| Scripted simulator walkthrough (task → approval → action → verify) | B | recorded run: screenshot/log per step, zero crashes |
| Notification approval taps on simulator | B | Approve/Deny/STOP each observed end-to-end |
| Live endpoint same-run parity (iOS vs Android, one endpoint) | D | both platforms complete the same task; request shapes compared |
| Physical iPhone install + run | C | device log of a full run; Keychain, ATS, suspension behavior checked |
| Approval ledger (single-use fingerprint grants) | roadmap | design review when parallel execution exists |
| Multi-turn chat context in prompts | roadmap | contract update + tests |
| Recovery ladder T1, Gemini adapter, SCK/App Intents/Speech | roadmap | each starts with a device spike |

## 11. CI

`.github/workflows/ios.yml`: `package-tests` (swift test, `::error` annotations for
both compile and assertion failures) → `app-compile` (simulator destination) →
`simulator-smoke` (launch-level runtime). Android workflows unchanged. Reproduce
locally with the commands in section 5. **A green run proves only what each job's
name says — nothing more.**

## 12. Change log of this pass and sign-off rules

P0.1 audit persistence · P0.2 session continuity · P0.3 prompt security +
untrusted-content port · P0.4 cleartext/redirect guard · P0.5 backend parity ·
P0.6 STOP cancellation · P1.1 notification approvals · P1.2 DOM reference binding ·
P1.3 real confirmRiskyActions · P1.4 approval lifecycle invariants · P2 Phase A
(existing CI) + Phase B step-1 launch smoke · audit §11 disposition.

**Sign-off rules:** (1) release requires Phase B walkthrough + Phase C device evidence
attached here; (2) any status upgrade needs its artifact; (3) a red CI blocks, a green
CI permits validation to continue — it never by itself permits release; (4) if a claim
cannot be evidenced, it is downgraded, not deleted.
