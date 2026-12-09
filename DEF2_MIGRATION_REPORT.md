# DEF-2 Migration Report — policy-vocabulary v1 → v2

**Defect:** `shared/contract/policy-vocabulary.json` (v1) contradicted its own
declared Android source (AUTH listed MEDIUM/high inverted vs SENSITIVE, ranks
wrong, DESTRUCTIVE/INSTALL missing); iOS copied the error.
**Authorization:** DEF-2 only · **Commits:** `caac81d` (contract + vectors +
parity tests + spec), docs commit for README/API-contract updates.
**Rule honored: no silent change — v1 preserved byte-identical; v2 is a new file.**

## 1. What was preserved

- `policy-vocabulary.json` — **unchanged, byte-identical to `42192d9`** (verified:
  not in the change set of either commit).
- All v1 sections carried into v2 unchanged: `decisions`, `riskTiers`,
  `decisionLabels`, `approvalStates`, `approvalSources`, `floors`, and the
  v1 `ruleIds` set (now the `ruleIds.shared` sub-array).
- `iosNotes` carried over with two additive entries (always-approval delta,
  destructive-guard delta).

## 2. What v2 adds (`shared/contract/policy-vocabulary.v2.json`)

| Block | Content |
|---|---|
| `riskClasses` | **corrected** 7 classes = Android `PolicyModels.RiskClass` exactly (D1–D5 fixed) |
| `riskClassPhrases` | Android label phrases per class (audit vocabulary) |
| `permissionCategories` | READ/ROUTINE/MODIFY/HIGH_IMPACT labels + `of()` mapping (D6) |
| `auditRiskVocabulary` | DEF-3: the `risk` field vocabulary + migration note |
| `ruleIds` | restructured: `shared` (v1 set) + `android` (17 inventoried ids) + `ios` (8 ids, platform-marked) (D7) |
| `decisionSemantics` | the six-point tier/confirm/floor flow both platforms must implement |
| `history` | v1 error note + v2 correction note |

Full discrepancy register: `DEF2_CONTRACT_V2_SPEC.md` §1.

## 3. Consumers identified (every Kotlin and Swift consumer)

**Runtime code readers of the JSON: none on either platform** (both embed the
vocabulary in source). Inventory:

| Consumer | Kind | v2 action |
|---|---|---|
| `PolicyModels.kt` (RiskClass, PermissionCategory) | Kotlin implements truth | none — contract conforms to it |
| `PolicyEngine.kt` (decision flow, rules) | Kotlin implements truth | none |
| Android policy test suites (617 tests, incl. `PolicyEngineTest`, `PolicyAuditRegressionTest`) | Kotlin verifies behavior | none modified; **new** `PolicyParityVectorsTest` added |
| iOS `Models.swift` `RiskClass` | Swift copy | updated to v2 (commit `23f4a06`) |
| iOS `PolicyEngine.swift`/`RiskGrounder.swift` | Swift copy | DEF-1 parity (commit `23f4a06`) |
| iOS `PolicyTests.testRiskTiersMatchContract` | hardcoded mirror (pinned the wrong file) | re-pinned to v2 (7 classes, ranks, tiers, phrases) |
| iOS `PolicyParityTests` (new) | **reads v2 JSON + vectors** | file↔enum enforcement at test time |
| iOS `AgentLoop` audit writer | writes `risk` field | switched to `auditPhrase` (DEF-3) |
| Audit/export readers (any tooling) | read `risk` | now phrases; both accepted during migration |
| `shared/contract/README.md`, `CRADEL_IOS_API_CONTRACTS.md` §1.3/§9.4–9.5, `IOS_CONTRACT_RECONCILIATION.md` §7 | docs | updated |

## 4. Affected tests and documentation

- **iOS:** `PolicyTests` (contract pin + new shortcut-capability case),
  `ConfirmRiskyActionsTests` (grounding + confirm-off matrix),
  `LoopTests` (mandatory-approval + duplicate-proposal), new `PolicyParityTests`.
- **Android:** new `PolicyParityVectorsTest` only — **zero existing Android tests
  modified**.
- **Docs:** listed in §3; prior campaign deliverables
  (`IOS_VALIDATION_MATRIX.md`, …, `IOS_VALIDATION_FINAL_REPORT.md`) committed
  alongside as documentation history.

## 5. Compatibility with existing persisted data

| Data | Effect | Migration needed |
|---|---|---|
| Android audit JSONL | none — Android already wrote phrases (v2 vocabulary) | no |
| iOS audit JSONL (historical) | old lines carry enum-style `risk` names; new lines carry phrases | **no rewrite** (append-only); readers accept both — documented in v2 `auditRiskVocabulary.note` |
| iOS `chat.json` / `run.json` | no risk vocabulary persisted (decision/approval labels only, unchanged) | no |
| Decision/approval labels, floors, rule ids | unchanged | no |
| New enum cases | additive; no existing value maps to them | no |

## 6. Explicit migration path (for adopters)

1. **Now (this campaign):** v2 published alongside v1; iOS implementation moved to
   v2 semantics; both platforms' parity tests run the shared vectors.
2. **Push + CI validation (DONE, authorization granted):** runs `48218165075`
   (Android, 624 tests) and `48218165060` (iOS, 198 tests + compile + smoke) are
   green on `f0808c7`; `PARITY_TEST_REPORT.md` carries the run ids.
3. **Downstream audit readers:** switch `risk` parsing to the phrase vocabulary
   (`riskClassPhrases`) with a fallback for legacy enum-style values.
4. **Later (separate decision, not authorized here):** archive/mark v1 as
   historical in the README table — requires its own review; v1 file itself stays
   byte-identical until then.

**No file was rewritten, no reader breaks, no contract change is silent.**
