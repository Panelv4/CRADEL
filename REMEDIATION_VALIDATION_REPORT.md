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
| GitHub CI | Yes — but only for **pushed** commits; push is not authorized → new commits have **no CI runs** |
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

## 3. What did NOT run (stated plainly)

- **All Android unit tests (617 + new parity test): NOT RUN** — no JVM locally;
  CI requires push.
- **All CRADELKit tests (190 + updated/new suites): NOT RUN on the new commits** —
  no Swift locally; CI requires push.
- **iOS simulator compilation of the new commits: NOT RUN** — CI requires push.
- **Security regression suites: NOT RUN on the new commits** (same reason).
- **Physical device: never tested (unchanged claim — none exists).**

Evidence classification for the deliverables:
- **unit-tested:** only *baseline* code (runs below) — none of the DEF-1/2 changes
  are unit-tested-executed yet; their tests are written and queued for CI.
- **simulator-tested:** baseline launch smoke on `c707225` (run `48071529816`);
  HEAD-`42192d9` smoke attempts failed on **infrastructure** (destination flake,
  runner-capacity cancellation) — re-confirmation still outstanding from the
  previous campaign.
- **device-tested:** none, ever.

## 4. CI run IDs (existing, baseline — actual execution evidence)

| Run | Workflow | Commit | Result | Relevance |
|---|---|---|---|---|
| `48071529816` | iOS (ios.yml) | `c707225` (code-identical to `42192d9` except docs) | ✅ **success** — swift test (190), xcodebuild, simulator smoke ("stayed alive 8s"), Android build | strongest green baseline for surrounding code |
| `48071529640` | Build debug APK | `c707225` | ✅ success | Android build baseline |
| `48079418991` | iOS (workflow_dispatch) | `42192d9` (validation campaign) | ❌ run failure: swift test ✅, xcodebuild ✅, launch smoke ❌ ×3 (ambiguous liveness, destination-not-found, runner-capacity cancellation — all infra) | HEAD baseline: compile+tests green; smoke unconfirmed |

**No CI run exists for `23f4a06` or `caac81d`** — creating one requires push
authorization (see §6).

## 5. Exact commit hashes (this campaign, local branch `arena/c81ef63b-phone-agent`)

| Commit | Contents |
|---|---|
| **`23f4a06`** | DEF-1: iOS decision-flow parity (7-class RiskClass, Android-aligned RiskGrounder, HIGH-always approval, destructive/install confirm-off deny, DEF-3 audit phrase alignment) + updated/new unit tests (7 files, +313/−84) |
| **`caac81d`** | DEF-2: `policy-vocabulary.v2.json` + `policy-parity-vectors.json` + `PolicyParityTests.swift` + `PolicyParityVectorsTest.kt` + `DEF2_CONTRACT_V2_SPEC.md` + contract README (v1 untouched) |
| docs commit | contract/technical documentation updates (`CRADEL_IOS_API_CONTRACTS.md`, `IOS_CONTRACT_RECONCILIATION.md` §7) + prior validation-campaign deliverables + this report set — hash recorded in the delivery message |

## 6. Deliverables checklist (Checkpoint 5)

1. **DEF-1 remediation report** → `DEF1_REMEDIATION_REPORT.md` ✅
2. **DEF-2 contract v2 specification** → `DEF2_CONTRACT_V2_SPEC.md` +
   `shared/contract/policy-vocabulary.v2.json` ✅
3. **Migration report** → `DEF2_MIGRATION_REPORT.md` ✅
4. **Cross-platform parity test report** → `PARITY_TEST_REPORT.md` ✅
5. **Updated technical documentation** → `shared/contract/README.md`,
   `CRADEL_IOS_API_CONTRACTS.md` (§1.3, §9.4, §9.5),
   `IOS_CONTRACT_RECONCILIATION.md` (§7 resolution status) ✅
6. **Exact commit hashes and CI run IDs** → §4–§5 of this report ✅

## 7. Requested review decisions

1. **Authorize (or deny) push** of `23f4a06` + `caac81d` + docs commit → this is
   the only way to execute the mandated CP4 validation (Android tests, CRADELKit
   tests, simulator compile, security regression, ios.yml + Android workflows).
   Until then every new test status = *written, not run*.
2. Review the two documented platform deltas (V18/V19 openURL, V21/V21i
   destructive-guard) — both keep iOS equal-or-stricter; changing either would be
   a separate decision.
3. Re-confirm the launch smoke on a clean run (still outstanding from the
   validation campaign).
4. DEF-3 audit phrase alignment (iOS-only, append-only history) — accept or revert.

**Stopping here for review. No push, no merge, no release.**
