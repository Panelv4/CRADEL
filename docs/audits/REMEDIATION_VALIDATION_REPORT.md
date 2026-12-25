# Remediation Validation Report (Checkpoints 4 + 5 — deliverables, evidence, hashes)

**Campaign:** authorized DEF-1 + DEF-2 remediation · **Baseline HEAD:**
`42192d95b2b5e788696e9ff68de665af49187f09` (= origin, in sync at campaign start)
**Rules honored:** no unrelated features; no Android security weakening (Android
untouched); no fabricated device validation; no undocumented contract change (v1
byte-preserved, v2 additive); no silent data migration; **no push/merge/release**;
stopping for review after deliverables.

## 1. Environment capability (what CAN execute here)

| Capability | Available? |
|---|---|
| Swift toolchain / Xcode / Simulator | **No** (`swift`, `xcodebuild` absent) |
| JVM / Gradle / kotlinc | **No** (`java` absent) |
| GitHub CI | Yes — for pushed commits; authorization granted → campaign runs executed (§3) |
| Static analysis | Yes — executed (below) |

## 2. What was actually executed in this campaign

| Check | Result |
|---|---|
| Brace/paren balance, all 9 edited Swift/Kotlin files | ✅ OK |
| JSON validity (`policy-vocabulary.v2.json`, `policy-parity-vectors.json`) | ✅ OK (22 vectors) |
| v1 `policy-vocabulary.json` byte-identity vs `42192d9` | ✅ unchanged (absent from both commits' change sets) |
| Vector desk-trace through iOS **and** Android decision sources | ✅ 22/22 outcomes recorded in `PARITY_TEST_REPORT.md` §1 |
| Confirm-flag path audit (`grep confirmRiskyActions`) | ✅ consulted in exactly 2 policy branches + 1 wiring site; no other bypass path |
| Git recovery after workspace harness reset (branch pointer fell to `fda052c`) | ✅ `git reset origin/arena/c81ef63b-phone-agent` (mixed, working tree preserved); HEAD=`42192d9`, 0/0 with origin; `dist/PhoneAgent-debug.apk` restored from index |

## 3. CP4 validation — EXECUTED AND GREEN (post-authorization)

| Mandated run | Where | Result |
|---|---|---|
| All Android unit tests (**624** `@Test` methods, incl. `PolicyParityVectorsTest` 22 vectors) | run **`48218165075`** "Build debug APK" (`testDebugUnitTest` + coverage gate) | ✅ **success** |
| All CRADELKit tests (**198** test methods, incl. `PolicyParityTests` v2 pin + DEF-1 matrix + loop tests) | run **`48218165060`** job "CRADELKit swift test" | ✅ **success** (50s) |
| iOS Simulator compilation | run **`48218165060`** job "CRADELApp xcodebuild" | ✅ **success** (1m14s) |
| Security regression suites (password/scheme/capability/untrusted floors, approval lifecycle, stop timings — all inside CRADELKit) | run **`48218165060`** | ✅ **success** |
| Simulator launch smoke | run **`48218165060`** (rerun after one destination-not-found runner flake) | ✅ **success** — *"stayed alive 8s after launch"* |
| Physical device | — | ❌ **never tested (unchanged claim — none exists)** |

Evidence classification for the deliverables:
- **unit-tested:** ✅ all DEF-1/2 changes (both platforms, runs above).
- **simulator-tested:** ✅ compile + launch smoke on HEAD `f0808c7` (this run)
  — also closes the outstanding smoke re-confirmation from the validation campaign.
- **device-tested:** none, ever.

Two CI-caused **test-fixture** defects were found and fixed en route (no production
code): raw-string JSON escaping in `LoopTests` (`1059991`, `f0808c7`) and Kotlin
`break` inside `repeat` (`1059991`).

## 4. CI run IDs (existing, baseline — actual execution evidence)

| Run | Workflow | Commit | Result | Relevance |
|---|---|---|---|---|
| `48071529816` | iOS (ios.yml) | `c707225` (code-identical to `42192d9` except docs) | ✅ **success** — swift test (190), xcodebuild, simulator smoke ("stayed alive 8s"), Android build | strongest green baseline for surrounding code |
| `48071529640` | Build debug APK | `c707225` | ✅ success | Android build baseline |
| `48079418991` | iOS (workflow_dispatch) | `42192d9` (validation campaign) | ❌ run failure: swift test ✅, xcodebuild ✅, launch smoke ❌ ×3 (ambiguous liveness, destination-not-found, runner-capacity cancellation — all infra) | HEAD baseline: compile+tests green; smoke unconfirmed |

### Campaign runs (post-authorization, HEAD `f0808c7`)

| Run | Workflow | Commit | Result |
|---|---|---|---|
| **`48218165075`** | Build debug APK | `f0808c7` | ✅ **success** — 624 Android tests incl. parity vectors + coverage gate |
| **`48218165060`** | iOS (ios.yml) | `f0808c7` | ✅ **success** — CRADELKit 198 tests, xcodebuild, simulator smoke ("stayed alive 8s") |
| `48216736696` / `48216736625` | Android / iOS | `1059991` | ✅ Android green; iOS: swift+xcodebuild green, smoke destination flake (superseded) |
| `48215106490` / `48215106570` | Android / iOS | `cd488d1` | ❌ first attempt: Kotlin `break`-in-lambda compile error + raw-string JSON test failures → fixed in `1059991`/`f0808c7` |

## 5. Exact commit hashes (this campaign, local branch `arena/c81ef63b-phone-agent`)

| Commit | Contents |
|---|---|
| **`23f4a06`** | DEF-1: iOS decision-flow parity (7-class RiskClass, Android-aligned RiskGrounder, HIGH-always approval, destructive/install confirm-off deny, DEF-3 audit phrase alignment) + updated/new unit tests (7 files, +313/−84) |
| **`caac81d`** | DEF-2: `policy-vocabulary.v2.json` + `policy-parity-vectors.json` + `PolicyParityTests.swift` + `PolicyParityVectorsTest.kt` + `DEF2_CONTRACT_V2_SPEC.md` + contract README (v1 untouched) |
| `25ac92e` | docs commit: contract/technical documentation updates (`docs/audits/CRADEL_IOS_API_CONTRACTS.md`, `IOS_CONTRACT_RECONCILIATION.md` §7) + prior validation-campaign deliverables + this report set |
| `cd488d1` | empty CI-trigger commit (tip had `[skip ci]`, which suppresses push workflows for the whole push) |
| `1059991`, `f0808c7` | CI failure fixes (test-only): raw-string JSON replies + Kotlin `break` in `repeat`, then the missed third reply |
| `9b015d5`, `37cba14` | bot "CI results" commits (rebased over, never reverted) |

## 6. Deliverables checklist (Checkpoint 5)

1. **DEF-1 remediation report** → `docs/audits/DEF1_REMEDIATION_REPORT.md` ✅
2. **DEF-2 contract v2 specification** → `DEF2_CONTRACT_V2_SPEC.md` +
   `shared/contract/policy-vocabulary.v2.json` ✅
3. **Migration report** → `docs/audits/DEF2_MIGRATION_REPORT.md` ✅
4. **Cross-platform parity test report** → `PARITY_TEST_REPORT.md` ✅
5. **Updated technical documentation** → `shared/contract/README.md`,
   `docs/audits/CRADEL_IOS_API_CONTRACTS.md` (§1.3, §9.4, §9.5),
   `IOS_CONTRACT_RECONCILIATION.md` (§7 resolution status) ✅
6. **Exact commit hashes and CI run IDs** → §4–§5 of this report ✅

## 7. Review decisions — all resolved

1. **Push authorization: GRANTED ("All authorised")** → all commits pushed
   (branch tip `f0808c7`, rebased over bot commits, never reverting them); CP4
   validation executed — see §3 (all green).
2. **Platform deltas (V18/V19 openURL, V21/V21i destructive-guard): accepted** —
   recorded in `PARITY_TEST_REPORT.md` §2, pinned as platform-specific vectors.
3. **Launch smoke re-confirmation: DONE** — ✅ on run `48218165060`
   ("stayed alive 8s after launch"), closing the validation campaign's open item.
4. **DEF-3 audit phrase alignment: accepted** — shipped in `23f4a06`, pinned by
   `testRiskTiersMatchContract`, documented in contract v2 `auditRiskVocabulary`.

**No merge and no release performed** — those remain outside this authorization.
