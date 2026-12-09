# Cross-Platform Parity Test Report (Checkpoint 3)

**Vectors:** `shared/contract/policy-parity-v2…` → exact file:
`shared/contract/policy-parity-vectors.json` (22 vectors) ·
**Runners:** iOS `PolicyParityTests.swift`, Android `PolicyParityVectorsTest.kt`
(commits `caac81d`) — **the identical JSON file on both platforms**.
**Execution status: WRITTEN, NOT YET RUN** — no JVM/Swift toolchain exists in this
workspace and CI only runs pushed commits (push not authorized). Outcomes below are
**desk-checked** against both source implementations during this campaign; they are
NOT marked as test passes. Baseline runs for unchanged code: `48071529816` (all
green), `48079418991` (swift test ✅ / xcodebuild ✅ on `42192d9`).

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
| **Contract compatibility** | v1 byte-identical; v2 superset; `PolicyParityTests` reads the v2 file directly (drift between file and code now fails a test) | `DEF2_MIGRATION_REPORT.md` |
| **Audit integrity** | DEF-3 aligned: iOS writes Android's `risk` phrases (`auditPhrase`); event kinds (13), seq-gap-free, redaction-before-write tests unchanged | `PolicyTests` phrase pin; pre-existing `AuditPersistenceTests`/`RouterGuard…Audit` (baseline green in `48071529816`) |
| **Approval state transitions** | PENDING→GRANTED/DENIED/EXPIRED semantics untouched; timeout/dismissal/STOP-denies tests unchanged and decision-agnostic (valid for the new HIGH-always path) | `ApprovalLifecycleTests`, `NotificationApprovalTests` (baseline green; re-run pending) |
| **Tool execution boundaries** | policy consulted before every `surface.execute`; deny/awaiting-approval never executes; new loop tests cover confirm-off HIGH denial and duplicate denied proposals | `LoopTests.testConfirmOffHighRiskProposalStillRequiresApproval`, `testDuplicateDeniedProposalNeverExecutes` (**written, not run**) |
| **No unauthorized execution paths** | confirm-off matrix: HIGH→prompt, destructive/install→deny, floors in both modes; no iOS autopilot/auto-approve exists; grep shows the flag is consulted in no other path | `ConfirmRiskyActionsTests` matrix (**written, not run**) |

## 4. Desk-check record (what was actually executed here)

- Each of the 22 vectors was hand-traced through `PolicyEngine.swift` +
  `RiskGrounder.swift` **and** `PolicyEngine.kt` (escalate chain, gates,
  hard-block) during authoring; expected outcomes in §1 are the trace results.
- Static checks executed: brace/paren balance on all 9 edited Swift/Kotlin files
  (all OK), JSON validity of both contract files (OK), v1 byte-identity vs `42192d9`
  (OK — file absent from both commits' change sets).
- **No unit test, simulator, or device execution was performed in this campaign.**

## 5. What flips this report to "run"

Push authorization for `23f4a06`+`caac81d` → `ios.yml` (CRADELKit tests incl.
`PolicyParityTests`) and the Android test workflow (incl.
`PolicyParityVectorsTest`) supply the run ids; this file and
`REMEDIATION_VALIDATION_REPORT.md` will be updated with the actual results.
