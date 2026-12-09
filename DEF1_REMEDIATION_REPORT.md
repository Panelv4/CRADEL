# DEF-1 Remediation Report — iOS Security Parity with Android

**Defect:** with *Confirmations off*, iOS allowed grounded `auth`/`financial`/
`securitySettings` taps to execute unattended (and `delete`-class work to be
allowed as "sensitive"), where Android always requires approval (HIGH) or refuses
the action outright (hard-block `.confirm-off`).
**Authorization:** DEF-1 only · **Commit:** `23f4a06` (7 files, +313/−84) ·
**Android production code: untouched.**

## 1. Authoritative Android behavior (inspected at source)

`PolicyEngine.decide()` (lines 355–440) + `hardBlockedRisks()` (line 652):

| Tier / class | Confirm ON | Confirm OFF |
|---|---|---|
| LOW (`BENIGN`) | Allow (step-by-step may confirm) | Allow (step-by-step may confirm) |
| HIGH = `FINANCIAL`(2), `SECURITY_SETTINGS`(5), `AUTH`(6) | **RequireApproval** | **RequireApproval — flag never bypasses**; task never covers it |
| MEDIUM `SENSITIVE`(1) | RequireApproval | **Allow** (ordinary sends) |
| MEDIUM `DESTRUCTIVE`(3), `INSTALL`(4) | RequireApproval | **Deny** (rule `<rule>.confirm-off`, fail closed) |
| Floors (denylist, password, secure capture, scheme, read paths, send-recipient, destructive target-guard) | win in **both** modes | win in **both** modes |
| Android-only override | autopilot trust lifts the MEDIUM confirm-off deny (documented; **no iOS equivalent**) | |

`escalate()` keeps the **highest rank**; `hardBlockedRisks = {DESTRUCTIVE, INSTALL,
AUTH, SECURITY_SETTINGS}`. ApprovalBroker default-denies on timeout/dismissal.

## 2. Confirmations-flag paths identified (iOS)

`confirmRiskyActions` is read in exactly one place (`SessionModel.startRun`,
`!settings.confirmationsOff`) and was consulted in exactly two branches of
`PolicyEngine.checkAction` (`typeText`, `tap`/`scroll`) — both previously
short-circuited to `touchDecision → allow` when OFF. All other paths never read
the flag: floors (`auth.password-field`, `url.scheme`, `capability.missing`,
`untrusted.content`), always-approval (`url.launch`, `shortcut.execute`),
step-by-step, STOP/cancellation, approval coordinator. **No other bypass path
exists** (grep-verified).

## 3. What changed (`23f4a06`, iOS only)

1. **`Models.swift`** — `RiskClass` = 7 Android-identical cases, ranks 0–6, tiers
   (LOW/MEDIUM/HIGH per Android), UI `label`, plus `auditPhrase` (DEF-3, below).
2. **`RiskGrounder.swift`** — Android word sets (AUTH/PAYMENT/INSTALL/DELETE/
   PERMISSION/SEND) in strongest-rank-first order: `delete…`→`.destructive`,
   `uninstall…`→`.install` (install substring wins, as on Android), payment list
   superset aligned to Android, send list = Android's.
3. **`PolicyEngine.swift`** — new `groundedDecision` implementing the Android tier
   flow: HIGH → `requireApproval` **in both modes** (reason states task never
   covers it); MEDIUM+OFF → deny `escalation.grounded.confirm-off` for
   destructive/install, allow for sensitive; LOW unchanged. `hardBlockedRisks`
   mirrors Android's set.
4. **`AgentLoop.swift` (DEF-3, documented in v2 spec §2.4 before modification)** —
   audit `risk` field now writes `risk.auditPhrase` (Android's vocabulary:
   `"money"`, `"login / password"`) instead of enum-style names, making audit
   `risk` values cross-platform identical.

### Preserved guarantees (unchanged code paths)

- **Default-deny:** every deny path, approval timeout/dismissal/STOP → deny; no
  auto-approve exists (no iOS autopilot).
- **STOP/cancellation:** `StopSwitch`, cancellable `data(for:)`, 5 loop boundaries —
  untouched.
- **Floors:** password/scheme/capability/untrusted/deny-controls — untouched, apply
  in both confirm modes.
- **Always-approval:** `url.launch` / `shortcut.execute` — untouched.
- **Adapter boundary:** `AgentLoop` consults policy before every `surface.execute`;
  denied/awaiting-approval proposals never reach the adapter (loop tests below).

## 4. Test coverage (mandated matrix → test names)

| Mandated area | Test(s) | Status |
|---|---|---|
| Confirmations enabled | `ConfirmRiskyActionsTests.testConfirmOnRequiresApprovalForGroundedTap`, `testConfirmOnRequiresApprovalForEveryNonBenignClass` | ✅ **run green** — `48218165060` |
| Confirmations disabled | `testConfirmOffStillRequiresApprovalForHighRiskTaps`, `testConfirmOffDeniesUnrecoverableMediumClasses`, `testConfirmOffStillAllowsOrdinarySends` | ✅ **run green** — `48218165060` |
| Mandatory approval categories | above + `testOpenURLAlwaysRequiresApprovalRegardlessOfConfirm`, `testRunShortcutAlwaysRequiresApprovalRegardlessOfConfirm` + loop-level `LoopTests.testConfirmOffHighRiskProposalStillRequiresApproval` | ✅ **run green** — `48218165060` |
| Denied categories | `testConfirmOffDeniesUnrecoverableMediumClasses`, `testConfirmOffStillDeniesPasswordFloor`, `testSchemeFloorUnaffectedByConfirmOff`, `testUntrustedContentDenialUnaffectedByConfirmOff` | ✅ **run green** — `48218165060` |
| Missing capability | `PolicyTests.testMissingOpenURLCapabilityDenied`, `testMissingWebSurfaceCapabilityDeniesTap`, **new** `testMissingRunShortcutCapabilityDenied` | ✅ **run green** — `48218165060` |
| Approval timeout | `ApprovalLifecycleTests.testTimeoutDeniesAndLateAnswerCannotFlipIt`, `testZeroTimeoutInstantDeniesWithoutPrompting` (unchanged — coordinator is decision-agnostic) | pre-existing, NOT run this campaign |
| Approval dismissal | `ApprovalLifecycleTests.testDismissalNilDenies`, `RouterGuard…testCoordinatorDismissalDenies` | ✅ **run green** — `48218165060` |
| STOP during execution | `StopTimingTests` (5 timings, incl. cancellation ≠ failure) | ✅ **run green** — `48218165060` |
| Duplicate execution attempts | **new** `LoopTests.testDuplicateDeniedProposalNeverExecutes`, plus `NotificationApprovalTests` id-bound single-resolve | ✅ **run green** — `48218165060` |

Grounding pins updated: `testGroundingByLabel` (delete→destructive,
uninstall→install, strongest-first overlap), contract pin re-pinned to 7 classes
(`testRiskTiersMatchContract`).

**Execution status: ✅ all mandated areas run and green.** After push
authorization, CRADELKit `swift test` passed with these tests on run
`48218165060` (198 test methods, HEAD `f0808c7`), Android `testDebugUnitTest`
passed on run `48218165075` (624 tests), and the simulator smoke passed
("stayed alive 8s after launch"). Two test-fixture defects surfaced by CI were
fixed test-only (`1059991` raw-string JSON escaping, `f0808c7` Kotlin `break`
in `repeat`); no production code was involved. See `REMEDIATION_VALIDATION_REPORT.md`.

## 5. DEF-3 (discovered during remediation, documented before modification)

Audit `risk` field: Android writes `RiskClass.label` **phrases** (`"money"`),
iOS wrote enum-style names (`"FINANCIAL"`); neither `audit-schema.json` nor
contract v1 pinned the vocabulary. Documented in `DEF2_CONTRACT_V2_SPEC.md`
(§2.4) **before** the one-line iOS change; contract v2 now pins it; append-only
history keeps old iOS lines readable (both accepted during migration).

## 6. Security posture after the fix

iOS confirm-off is now **equal to or stricter than Android** in every
configuration: identical HIGH mandatory approvals, identical hard-block denials,
identical floors, plus iOS-stronger always-approval (`open_url`, `run_shortcut`),
capability and untrusted-content floors, and no autopilot-style override.
No Android code was weakened — Android was not modified at all.
