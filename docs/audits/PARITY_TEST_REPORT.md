# Cross-Platform Parity Test Report (Checkpoint 3)

**Vectors:** `shared/contract/policy-parity-v2…` → exact file:
`shared/contract/policy-parity-vectors.json` (22 vectors) ·
**Runners:** iOS `PolicyParityTests.swift`, Android `PolicyParityVectorsTest.kt`
(commits `caac81d`) — **the identical JSON file on both platforms**.
**Execution status: ✅ RUN — BOTH PLATFORMS GREEN** on HEAD `f0808c7`:

| Runner | CI run | Result |
|---|---|---|
| Android `PolicyParityVectorsTest` (22 vectors) inside `testDebugUnitTest` (624 `@Test` methods total) | **`48218165075`** "Build debug APK" | ✅ success (1m31s job) |
| iOS `PolicyParityTests` (22 vectors + v2 file↔enum pin) inside CRADELKit `swift test` (198 test methods total) | **`48218165060`** job "CRADELKit swift test" | ✅ success (50s) |

Two CI-caused test-fixture defects were found and fixed on the way (test-only, no
production code): over-escaped raw-string JSON replies in `LoopTests` and a Kotlin
`break` inside `repeat` (`1059991`, `f0808c7`). The desk-check in §1 predicted every
outcome; CI confirmed them.

## 1. Identical vectors — expected outcomes (both platforms)

| ID | Input | confirm | Expected decision | Risk asserted | Notes |
|---|---|---|---|---|---|
| V01 | tap "Read more" | on | allow | — | benign both sides |
| V02 | tap "Read more" | off | allow | — | benign unaffected by flag |
| V03 | tap "Buy now" | on | requireApproval | FINANCIAL | |
| V04 | tap "Buy now" | **off** | **requireApproval** | FINANCIAL | **DEF-1 core** |
| V05 | tap "Sign in" | off | requireApproval | AUTH | **DEF-1 core** |
| V06 | tap "Privacy permissions" | off | requireApproval | SECURITY_SETTINGS | **DEF-1 core** |
| V07 | tap "Send message" | on | requireApproval | SENSITIVE | |
| V08 | tap "Send message" | off | allow | — | MEDIUM ordinary send allowed both |
| V09 | tap "Delete account" (task names it) | on | requireApproval | DESTRUCTIVE | Android target-guard passes (task-aligned), iOS approval gate |
| V10 | same, confirm off | off | **deny**, rule ends `.confirm-off` | — | hard-block both |
| V11 | tap "Delete account" (no task) | off | **deny** | — | Android `destructive.target-guard`; iOS `escalation.grounded.confirm-off` — both refuse |
| V12 | tap "Uninstall app" (task names it) | off | deny, `.confirm-off` | — | install substring wins over delete on both |
| V13 | tap "Uninstall app" | on | requireApproval | INSTALL | |
| V14 | type "delete" (delete-confirmation phrase) | off | deny, `.confirm-off` | — | Android `typed.delete-confirmation.*`, iOS grounder |
| V15 | type into password field | off | deny `auth.password-field` | — | floor both |
| V16 | openURL `ftp://…` | off | deny `url.scheme` | — | floor both |
| V17 | benign tap, stepByStep | off | requireApproval `routine.step-by-step` | BENIGN | step-by-step both |

## 2. Documented intentional deltas (platform-specific vectors, skip counts asserted)

| ID | Platform | Vector | Outcome | Why it is allowed to differ |
|---|---|---|---|---|
| V18 | ios | openURL https, confirm off | requireApproval `url.launch` | iOS-stronger always-approval (documented since P1.3) |
| V19 | android | openURL https, confirm off | allow | Android MEDIUM+off allows `OpenUrl`; iOS stricter (V18) — never the reverse |
| V20 | ios | runShortcut, confirm off | requireApproval `shortcut.execute` | iOS-only action surface |
| V21 | android | destructive tap, no task, confirm on | deny (`destructive.target-guard`) | Android task-alignment default-denies |
| V21i | ios | same input | requireApproval DESTRUCTIVE | iOS asks a human instead — both refuse *unattended* execution |

iOS runner skips exactly **2** (V19, V21); Android runner skips exactly **3**
(V18, V20, V21i); both assert their skip counts so vectors can never be dropped
silently. `platform` values other than both/ios/android fail the test.

## 3. CP3 verification areas

| Area | How verified | Evidence |
|---|---|---|
| **Android/iOS policy parity** | 17 identical vectors + shared `decisionSemantics` block in v2; ranks/tiers/classes pinned file↔enum (`testContractV2MatchesRiskClassEnum`) and enum↔Android (existing `strongest risk wins`, `PolicyAuditRegressionTest`) | vectors table §1; **run pending CI** |
| **Contract compatibility** | v1 byte-identical; v2 superset; `PolicyParityTests` reads the v2 file directly (drift between file and code now fails a test) | `docs/audits/DEF2_MIGRATION_REPORT.md` |
| **Audit integrity** | DEF-3 aligned: iOS writes Android's `risk` phrases (`auditPhrase`); event kinds (13), seq-gap-free, redaction-before-write tests unchanged | `PolicyTests` phrase pin; pre-existing `AuditPersistenceTests`/`RouterGuard…Audit` (baseline green in `48071529816`) |
| **Approval state transitions** | PENDING→GRANTED/DENIED/EXPIRED semantics untouched; timeout/dismissal/STOP-denies tests unchanged and decision-agnostic (valid for the new HIGH-always path) | `ApprovalLifecycleTests`, `NotificationApprovalTests` — ✅ re-run green in `48218165060` |
| **Tool execution boundaries** | policy consulted before every `surface.execute`; deny/awaiting-approval never executes; new loop tests cover confirm-off HIGH denial and duplicate denied proposals | `LoopTests.testConfirmOffHighRiskProposalStillRequiresApproval`, `testDuplicateDeniedProposalNeverExecutes` — ✅ run green in `48218165060` |
| **No unauthorized execution paths** | confirm-off matrix: HIGH→prompt, destructive/install→deny, floors in both modes; no iOS autopilot/auto-approve exists; grep shows the flag is consulted in no other path | `ConfirmRiskyActionsTests` matrix — ✅ run green in `48218165060` |

## 4. Execution record (what was actually run)

- **Unit tests (both platforms): ✅ executed and green** — run `48218165075`
  (Android: 624 `@Test` methods incl. the vector runner) and run `48218165060`
  (iOS: 198 test methods incl. the vector runner + v2 file↔enum pin), both on
  HEAD `f0808c7`.
- **iOS simulator compile: ✅** — `48218165060` job "CRADELApp xcodebuild" success.
- **iOS simulator launch smoke: ✅** — same run (rerun after one
  destination-not-found runner flake): *"SIMULATOR LAUNCH SMOKE PASSED — CRADELApp
  stayed alive 8s after launch"*.
- Desk-check during authoring (§1) and static checks (brace balance, JSON validity,
  v1 byte-identity) all held; CI found two test-fixture defects (raw-string JSON
  escaping, Kotlin `break` in `repeat`) fixed in `1059991`/`f0808c7` — test-only.
- **Device: never tested (unchanged claim).**
