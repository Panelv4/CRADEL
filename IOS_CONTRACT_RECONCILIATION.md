# CRADEL iOS — Shared Policy Contract Reconciliation (Checkpoint 4)

**Question:** does the documented AUTH/SENSITIVE policy vocabulary match the actual
implementation, and if not, what is the intended contract?
**Rule honored:** nothing below has been changed — this document is the analysis and
proposal only.

## 1. The four artifacts

### 1a. Contract file — `shared/contract/policy-vocabulary.json` (v1)
```json
"riskClasses": [
  {"name":"BENIGN","rank":0,"tier":"LOW","label":"routine"},
  {"name":"AUTH","rank":1,"tier":"MEDIUM","label":"login / password"},
  {"name":"FINANCIAL","rank":2,"tier":"HIGH","label":"money"},
  {"name":"SECURITY_SETTINGS","rank":3,"tier":"HIGH","label":"changes security settings"},
  {"name":"SENSITIVE","rank":4,"tier":"HIGH","label":"sends something"}
]
```
Self-declared `source`: *"Android PolicyModels.kt risk classes"* (plus
`PolicyEngine.kt`/`PolicyAuditRegressionTest.kt` rule ids and floors).
`shared/contract/README.md` row: policy-vocabulary.json ← `PolicyModels.kt` +
`PolicyEngine.kt`; consumers = iOS `PolicyEngine` + audit-log consumers.

### 1b. Android implementation — `PolicyModels.kt` (the declared source; contract was
extracted in `6f8b072` "to record the exact … vocabulary that the existing tested
Kotlin sources implement")
```kotlin
enum class RiskClass(val rank: Int, val label: String, val tier: RiskTier) {
    BENIGN(0, "routine", LOW),
    SENSITIVE(1, "sends something", MEDIUM),
    FINANCIAL(2, "money", HIGH),
    DESTRUCTIVE(3, "deletes data", MEDIUM),
    INSTALL(4, "installs / uninstalls", MEDIUM),
    SECURITY_SETTINGS(5, "changes security settings", HIGH),
    AUTH(6, "login / password", HIGH),
}
```
`strongest()` = highest rank; `PermissionCategory`:
BENIGN→ROUTINE; SENSITIVE/DESTRUCTIVE/INSTALL→MODIFY;
FINANCIAL/SECURITY_SETTINGS/AUTH→HIGH_IMPACT.

### 1c. iOS implementation — `CRADELKit` `Models.swift` RiskClass (5 cases) and
`RiskGrounder`/`PolicyEngine` (P1.3)
Ranks/tiers **exactly as the contract file** (1c mirrors 1a, not 1b);
`testRiskTiersMatchContract` pins 1a. Confirm-off → `.allow` for every grounded class.

### 1d. Android behavior — `PolicyEngine.decide()` (observed directly this campaign)
- `LOW` → Allow (step-by-step still may route to approval).
- `HIGH` (FINANCIAL, SECURITY_SETTINGS, **AUTH**) → **RequireApproval always** —
  not exempted by confirm-off, not task-covered, broker default-deny; autopilot trust
  can auto-grant (`source=autopilot`).
- `MEDIUM` + confirm-off → `hardBlockedRisks = {DESTRUCTIVE, INSTALL, AUTH,
  SECURITY_SETTINGS}` ∩ current risk → **Deny(rule:`<rule>.confirm-off`)**;
  else Allow.
- `MEDIUM` + confirm-on → RequireApproval (contextual; task scope may cover).

## 2. Divergences found (D-numbered)

| # | Field | Contract (1a) | Android source (1b) | Verdict |
|---|---|---|---|---|
| D1 | **AUTH** | rank 1, **MEDIUM** | rank 6, **HIGH** | **WRONG in contract** (and therefore in iOS) |
| D2 | **SENSITIVE** | rank 4, **HIGH** | rank 1, **MEDIUM** | **WRONG in contract** (and therefore in iOS) |
| D3 | SECURITY_SETTINGS | rank 3, HIGH | rank 5, HIGH | rank wrong; tier right |
| D4 | FINANCIAL | 2, HIGH | 2, HIGH | ✅ |
| D5 | BENIGN | 0, LOW | 0, LOW | ✅ |
| D6 | **DESTRUCTIVE, INSTALL** | **absent** | rank 3/4, MEDIUM | **missing from contract** |
| D7 | Confirm-off behavior | (not specified in contract) | HIGH always-approval; MEDIUM hard-block deny | iOS `.allow` for all grounded classes → **weaker than Android** → **DEF-1** |

Additional notes: iOS has no `PermissionCategory` (contract doesn't record it either —
optional additive add for v2); contract `ruleIds` and `floors` match Android
(`.confirm-off` exists; password/scheme/capability floors present).

## 3. Which is the intended contract?

**The Android implementation (1b/1d) is authoritative.** Evidence:

1. The contract **declares Android as its source** in its own `source` field and in
   `shared/contract/README.md` — its stated purpose was to be "a copy of Kotlin
   sources" turned into a written spec.
2. Git history: Android's seven-class set predates the contract extraction
   (`6f8b072`); no post-extraction Android commit changed risk classes — the contract
   block did not drift *from* Android later; **it never matched** (hand-summarization
   error at extraction).
3. Android has 617 tests exercising these classes (`strongest risk wins` pins
   SECURITY_SETTINGS; `PolicyAuditRegressionTest` pins
   PermissionCategory.HIGH_IMPACT/READ).
4. The iOS test pins the contract *file*, not Android — so the chain is
   contract-handwritten ← Android (broken once) → iOS (faithfully copied, faithfully
   wrong). No test currently pins contract ↔ Android; that gap is part of the fix.

**Rejected alternative:** declare the contract a "platform-neutral iOS profile" with
different tiers. It contradicts the file's own `source` field, would leave iOS weaker
than Android with no written justification, and silently splits the shared contract —
exactly what the standing rule forbids.

## 4. DEF-1 explained (same root cause, behavioral effect)

Under D1/D2 + iOS P1.3 semantics, with **Confirmations off**:

| Proposal | Android (1d) | iOS today | iOS weaker? |
|---|---|---|---|
| Grounded **auth** tap (e.g. "sign in") | HIGH → **RequireApproval** (hardBlocked also denies `.confirm-off`) | `.allow` → **executes unattended** | **YES** |
| Grounded **financial** tap ("buy now") | HIGH → **RequireApproval** | `.allow` | **YES** |
| Grounded **securitySettings** tap ("privacy permissions") | HIGH → **RequireApproval** | `.allow` | **YES** |
| Grounded **sensitive** tap ("share", "send") | MEDIUM, not hard-blocked → Allow | `.allow` | equal |
| **destructive** ("delete account") | MEDIUM, **hard-blocked** → Deny `.confirm-off` | — (class doesn't exist; currently lands on `.sensitive` → `.allow`) | **YES** |
| password-field / scheme / capability / untrusted floors | deny | deny | equal (iOS floors hold in both modes) |
| `open_url` / `run_shortcut` | n/a (iOS-only actions) | always RequireApproval | iOS stronger |

No security control was weakened during this campaign; DEF-1 is reported as found.

## 5. Proposed resolution (NOT applied — awaits review)

**Contract `policy-vocabulary.json` v1 → v2, corrected to mirror Android exactly:**

1. `riskClasses` replaced by the seven Android entries (D1–D6 fixed); add
   `"source": "Android PolicyModels.kt (RiskClass), corrected in v2 — see
   IOS_CONTRACT_RECONCILIATION.md"` and a `history`/changelog note recording that v1
   was wrong. `ruleIds`/`floors` unchanged (already correct).
2. Additive: `permissionCategories` block mirroring PermissionCategory (ROUTINE /
   MODIFY / HIGH_IMPACT) — optional, documented additive.
3. Additive: `iosProfile` note documenting iOS's *stronger* always-approval actions
   (`open_url`, `run_shortcut`) and the local-only loopback exception, so the
   "platform-neutral" spec stays honest about platform deltas.
4. Keep `riskTiers` (LOW/MEDIUM/HIGH) as-is — correct in both.

**iOS migration (coordinated, after contract v2 is agreed):**

1. `Models.swift` `RiskClass`: add `.destructive` (rank 3, MEDIUM), `.install`
   (rank 4, MEDIUM); re-rank `.securitySettings`→5, `.auth`→6; `.sensitive`→rank 1
   MEDIUM; `.financial` stays 2 HIGH; `.benign` unchanged.
2. `RiskGrounder`: delete/erase/wipe/reset keywords → `.destructive`;
   install/uninstall keywords → `.install`; "send/submit/share" → `.sensitive`;
   auth/financial/securitySettings keywords unchanged in class.
3. `PolicyEngine` adopt Android decision flow: **HIGH (financial, securitySettings,
   auth) → RequireApproval regardless of the confirm flag**; MEDIUM + confirm-off →
   hardBlocked {destructive, install} → Deny `.confirm-off`, else Allow; MEDIUM +
   confirm-on → RequireApproval. **This closes DEF-1.** Floors and always-approval
   actions untouched.
4. Test impact (must be updated in the same change, none weakened):
   - `PolicyTests.testRiskTiersMatchContract` → seven classes, Android ranks/tiers.
   - `ConfirmRiskyActionsTests`: `testConfirmOffAllowsGroundedTap` ("Buy now" =
     financial = HIGH) → expectation flips to **requireApproval** (new behavior);
     password/scheme/capability/untrusted floors-under-off tests unchanged.
   - `RiskGrounderTests.testGroundingByLabel`: "Delete account" → `.destructive`
     (was `.sensitive`); others unchanged.
   - `SpyApprovals`: shortcut/tap risk *class* assertions unchanged (`.sensitive`,
     `.auth`, `.securitySettings` classes all still exist); tier/rank assertions, if
     any, follow v2.
   - Android: **zero changes** (contract conforms to it).
   - Audit consumers: persisted audit payloads record risk *labels* ("financial",
     "auth", …) — all v1 labels survive; only DESTRUCTIVE/INSTALL labels are new →
     additive, no audit rewrite.

**Rollout order (each independently reviewable):** (1) contract v2 doc commit
`[skip ci]` + this proposal referenced in PR; (2) iOS grounder+tiers+decision-flow
change with the test updates above as one small PR; (3) add a CI check pinning
contract ↔ Android `riskClasses` (parse Kotlin enum vs JSON) to prevent recurrence.

## 6. Impact summary

| Area | Change |
|---|---|
| Android runtime | none |
| Contract | v2 correction of `riskClasses` (+2 additive blocks) — **the only place the shared contract changes** |
| iOS runtime | risk tiers/ranks, 2 new classes, confirm-off decision flow (**stricter**, closes DEF-1) |
| Floors / always-approval / STOP / audit redaction | untouched |
| Audit schema | untouched (labels additive) |
| Silent contract change? | **No** — documented here first; nothing applied without approval |

## 7. Resolution status (authorized remediation campaign)

**APPLIED as specified** (authorization covers DEF-1 + DEF-2 only):

- Contract: `policy-vocabulary.v2.json` created per §5; v1 preserved byte-identical.
- iOS: 7-class `RiskClass`, Android-aligned `RiskGrounder`, Android-parity decision
  flow (HIGH always-approval; destructive/install confirm-off deny), DEF-3 audit
  phrase alignment.
- Enforcement: iOS `PolicyParityTests` (reads v2 + shared vectors) + Android
  `PolicyParityVectorsTest` (same vectors).
- Full evidence, commit hashes and CI run ids: `docs/audits/DEF1_REMEDIATION_REPORT.md`,
  `docs/audits/DEF2_MIGRATION_REPORT.md`, `PARITY_TEST_REPORT.md`,
  `REMEDIATION_VALIDATION_REPORT.md`.
