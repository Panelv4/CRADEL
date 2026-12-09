# CRADEL iOS — Post-Remediation Validation: Final Report

**Campaign:** Checkpoints 1–5 · **Date:** 2026-12-03 (UTC) ·
**Baseline HEAD:** `42192d95b2b5e788696e9ff68de665af49187f09` (branch
`arena/c81ef63b-phone-agent`, pushed = origin, **no push/merge performed by this
campaign**) · **Rules honored:** no implementation rewrites, no security weakening,
no untested scenario marked successful, no invented device evidence, defects
documented before any modification, no push/merge without authorization.

## Deliverables

| # | Checkpoint | Deliverable | Status |
|---|---|---|---|
| 1 | Release-criteria review | `IOS_VALIDATION_MATRIX.md` | **DONE** — requirements extracted from audit §9 Phases B–E + release §10; 25 rows with preconditions/procedure/expected/status/evidence |
| 2 | Simulator walkthrough | `IOS_SIMULATOR_WALKTHROUGH.md` | **EXECUTION LIMITATION** — 0/15 scenarios runnable here; launch-level only (see below) |
| 3 | Security regression (8 items) | `IOS_SECURITY_REGRESSION.md` | **DONE at unit level** — 8/8 PASS-unit, 0/8 runtime-verified, gaps stated per item |
| 4 | Contract reconciliation | `IOS_CONTRACT_RECONCILIATION.md` | **DONE** — D1–D7 divergences + DEF-1/DEF-2 documented; resolution proposed, **not applied** |
| 5 | Physical-device plan | `IOS_DEVICE_TEST_PLAN.md` | **PREPARED** — Phase C = **UNVERIFIED** (no device ever available); C1–C7 + evidence template |
| 6 | This report | `IOS_VALIDATION_FINAL_REPORT.md` | DONE |

## A. What was actually validated (evidence)

**CI run `48079418991` (workflow_dispatch on HEAD `42192d9`):**

| Job | Result |
|---|---|
| `CRADELKit swift test` (macOS) | ✅ **success** — 190 tests, 17 suites |
| `CRADELApp xcodebuild` (iOS Simulator) | ✅ **success** — compile + link on HEAD |
| `CRADELApp simulator launch smoke` | ⚠️ **flake history — see section D** |

**Prior CI run `48071529816` (code-identical to HEAD except docs-only commit
`42192d9`):** all four jobs green — swift test ✅, xcodebuild ✅, **simulator smoke
✅** ("CRADELApp stayed alive 8s after launch"), Android build ✅.

**Local static evidence:** 190 test methods enumerated from source across the 17
CRADELKit suites; policy/transport/audit/stop/approval/reference behavior verified
through those suites (per-item mapping in `IOS_SECURITY_REGRESSION.md`).

## B. What was NOT validated (explicitly)

1. **Phase B walkthrough: 0/15 scenarios executed.** No Xcode/simulator exists in
   this Linux workspace; pushing a walkthrough workflow requires authorization that
   this campaign does not have. Every walkthrough row = **NOT RUN** with its unit
   evidence clearly labeled as *unit*, never as runtime.
2. **Phase C (physical device): UNVERIFIED** — no device, no UDID, no provisioning
   profile, ever. Plan prepared only.
3. **Notification approval presentation path: never executed on any platform**
   (presenter exists, is wired, but presentation itself is untested at runtime).
4. **WKWebView in-page fingerprint recheck: never executed** — the JS half of stale-
   reference protection runs only inside a real page.
5. **Phase D endpoint matrix: NOT RUN** (unchanged from the previous campaign).
6. **Runtime walkthrough of any security item** — all 8 security verifications are
   unit-level only this campaign.

## C. Defects discovered (documented BEFORE any modification; none modified)

| ID | Severity | Summary | Status |
|---|---|---|---|
| **DEF-1** | **High (security)** | With *Confirmations off*, iOS allows grounded `auth`/`financial`/`securitySettings` **taps to execute unattended**, where Android always requires approval (HIGH) or denies (`.confirm-off` hard-block). iOS is weaker than Android under either reading of the contract. iOS floors (password/scheme/capability/untrusted) and always-approval `open_url`/`run_shortcut` still hold. | Documented in `IOS_CONTRACT_RECONCILIATION.md` §4 with a fix proposal (adopt Android decision flow) — **awaiting review** |
| **DEF-2** | Medium (contract) | `policy-vocabulary.json` `riskClasses` contradicts its own declared Android source: AUTH listed MEDIUM (actual HIGH), SENSITIVE listed HIGH (actual MEDIUM), ranks wrong, DESTRUCTIVE/INSTALL missing. iOS faithfully copied the error (`testRiskTiersMatchContract` pins the wrong file). | Documented; contract v2 proposal in reconciliation doc §5 — **awaiting review** |
| OBS-1 | Info | No `willPresent` → notifications don't display in foreground (sheet instead) — by design, unverified | Recorded |
| OBS-2 | Info | No CI infrastructure for scripted walkthroughs | Recorded |

## D. Infrastructure flake log (run `48079418991` smoke job)

| Attempt | Job | Outcome | Diagnosis |
|---|---|---|---|
| 1 | 147524798975 | ❌ build OK → launch OK → *"process not running 8s after launch"* | ambiguous (sim state or intermittent startup) — job log channel unreachable, only annotation retrievable |
| 2 | 147533875258 | ❌ *"Unable to find a device matching the provided destination specifier"* at build | **pure infra flake** — same destination succeeded in the sibling `xcodebuild` job on the same run |
| 3 | 147541075555 | ❌ **cancelled — "job was not acquired by Runner of type hosted even after multiple attempts"** | **pure infra** (macOS capacity) — never executed |

**Run-level conclusion: `failure`** — driven entirely by the smoke job's three
infra-attributable attempts; `swift test` and `xcodebuild` stayed ✅ green on HEAD
across all attempts. **Context:** the identical binary (HEAD = docs-only delta from
`c707225`) passed smoke on run `48071529816`, and swift test + xcodebuild are green
on HEAD in this run. The smoke flake is therefore attributed to runner/simulator
infrastructure, not to a code regression — **but the launch-smoke signal for HEAD is
officially unconfirmed and must be re-established on a clean run before release.**

## E. Validation status vs release-readiness criteria (audit §9 Phases B–E)

| Phase | Requirement | Status |
|---|---|---|
| B (simulator) | scripted walkthrough incl. audit §9 B-1..B-6 | **NOT RUN** (unit evidence only; launch-level ✅ historically) |
| C (device) | physical-device validation | **UNVERIFIED** — plan prepared (`IOS_DEVICE_TEST_PLAN.md`) |
| D (endpoint matrix) | real OpenAI-compatible server behavior | **NOT RUN** (unchanged) |
| E (evidence) | tests + audit + export validation | unit-level ✅ on HEAD; runtime export validation **NOT RUN** |
| Contract | shared vocabulary consistent across platforms | **FAILED v1 (DEF-2)**; v2 proposal ready |

## F. Decisions recommended for review (campaign stops here)

1. **Accept DEF-1/DEF-2 analysis** → approve the contract v2 + iOS decision-flow
   migration (reconciliation doc §5, rollout order 1→2→3). This is a *remediation
   change* and is **not started**.
2. **Authorize or defer** a pushed CI walkthrough workflow (the only path to
   executing Phase B from this environment).
3. **Re-confirm the launch smoke** with a clean rerun of `48079418991` (attempt 3)
   or a fresh dispatch before treating HEAD as smoke-green.
4. **Schedule Phase C** on a physical iPhone using the prepared plan.

## G. Rule-compliance statement

- No implementation file was modified; workspace changes = 6 new `.md` deliverables
  only (plus pre-existing untracked zip, never committed).
- No push, no merge, no PR was created during this campaign.
- No security policy was altered; no test expectation was changed; no scenario was
  marked successful without execution; no device or walkthrough evidence was
  fabricated.
- Repository state preserved; changes are small, docs-only, independently
  reviewable.
