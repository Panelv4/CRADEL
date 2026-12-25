# DEF-2 — Shared Policy Vocabulary Contract v2 Specification

**Status:** specification for `shared/contract/policy-vocabulary.v2.json`
**Authority:** Android production source (`PolicyModels.kt`, `PolicyEngine.kt`) —
the declared `source` of contract v1 and the shipping product.
**Rule honored:** v1 (`policy-vocabulary.json`) is preserved **byte-identical**;
v2 is an additive new file. Nothing is silently changed.

## 1. Discrepancy register (current JSON vs Kotlin implementation)

| # | Field | v1 JSON | Android source (truth) | Disposition in v2 |
|---|---|---|---|---|
| D1 | AUTH | rank 1, **MEDIUM** | rank 6, **HIGH** | corrected |
| D2 | SENSITIVE | rank 4, **HIGH** | rank 1, **MEDIUM** | corrected |
| D3 | SECURITY_SETTINGS rank | 3 | 5 | corrected |
| D4 | FINANCIAL / BENIGN | 2/HIGH, 0/LOW | identical | unchanged (already correct) |
| D5 | DESTRUCTIVE, INSTALL | **absent** | rank 3/4, MEDIUM | added |
| D6 | permissionCategories | absent | READ/ROUTINE/MODIFY/HIGH_IMPACT + `of()` mapping | added (additive) |
| D7 | ruleIds completeness | 15 ids, mixed platform | Android emits 30 rule ids; iOS emits 12 | restructured (below) |
| **DEF-3** | audit `risk` field vocabulary | not specified | Android writes `RiskClass.label` **phrases** (`"money"`, `"login / password"`) | specified in v2 (`auditRiskVocabulary`); iOS aligned to it (documented before modification) |

Root cause of D1–D5: the v1 `riskClasses` block was hand-summarized at extraction
(`6f8b072`) and never matched its own declared source; iOS then faithfully copied it
(`testRiskTiersMatchContract` pinned the wrong file). D7: v1 `ruleIds` was a partial
list and did not distinguish platforms. DEF-3: neither `audit-schema.json` nor v1
pinned the `risk` vocabulary, so the two audit writers drifted (Android phrases vs
iOS enum-style names).

## 2. v2 schema

```jsonc
{
  "contract": "cadel.policy-vocabulary",
  "version": 2,
  "supersedes": "policy-vocabulary.json (v1 — preserved unchanged)",
  "source": "…PolicyModels.kt + PolicyEngine.kt (verified against production source)",
  "history": [ {v1 note}, {v2 note} ],
  "decisions":            { "action": ["Allow","RequireApproval","Deny"], "screen": ["Allow","Deny"] },
  "riskTiers":            ["LOW","MEDIUM","HIGH"],
  "riskClasses":          [ 7 entries: name/rank/tier — Android-identical, in rank order ],
  "riskClassPhrases":     { NAME → Android RiskClass.label phrase },   // additive
  "permissionCategories": { READ/ROUTINE/MODIFY/HIGH_IMPACT labels + of() mapping }, // additive
  "auditRiskVocabulary":  { field, values, migration note }           // additive (DEF-3)
  "decisionLabels":       [ unchanged from v1 ],
  "approvalStates":       [ unchanged from v1 ],
  "approvalSources":      [ unchanged from v1 ],
  "ruleIds": {
    "shared":  [ unchanged v1 set ],
    "android": [ 30 ids inventoried from PolicyEngine.kt ],
    "ios":     [ 12 ids inventoried from PolicyEngine.swift/AgentLoop, "platform": "ios" ]
  },
  "floors":               [ unchanged from v1 ],
  "iosNotes":             [ unchanged from v1, plus confirm-off parity note ]
}
```

### 2.1 riskClasses (v2, authoritative — identical to `PolicyModels.RiskClass`)

| name | rank | tier | phrase (`riskClassPhrases`) |
|---|---|---|---|
| BENIGN | 0 | LOW | routine |
| SENSITIVE | 1 | MEDIUM | sends something |
| FINANCIAL | 2 | HIGH | money |
| DESTRUCTIVE | 3 | MEDIUM | deletes data |
| INSTALL | 4 | MEDIUM | installs/uninstalls |
| SECURITY_SETTINGS | 5 | HIGH | changes security settings |
| AUTH | 6 | HIGH | login / password |

### 2.2 permissionCategories (v2, additive — identical to `PolicyModels.PermissionCategory`)

`READ("read")`, `ROUTINE("routine")`, `MODIFY("modify")`, `HIGH_IMPACT("high-impact")`;
`of()`: BENIGN→ROUTINE; SENSITIVE/DESTRUCTIVE/INSTALL→MODIFY;
FINANCIAL/SECURITY_SETTINGS/AUTH→HIGH_IMPACT.

### 2.3 Decision semantics pinned by v2 (both platforms, DEF-1)

1. LOW → Allow (step-by-step may still confirm — a platform may be *stricter*, never looser).
2. HIGH (FINANCIAL, SECURITY_SETTINGS, AUTH) → **RequireApproval in both confirm
   modes**; task text never covers it.
3. MEDIUM + confirm ON → RequireApproval.
4. MEDIUM + confirm OFF → hard-blocked classes {DESTRUCTIVE, INSTALL, AUTH,
   SECURITY_SETTINGS} → **Deny** (rule `<rule>.confirm-off`); other MEDIUM (SENSITIVE)
   → Allow.
5. Floors (denylist, password fields, secure capture, scheme, read paths, send
   recipient, destructive target-guard, capability/untrusted on iOS) apply in **both**
   confirm modes and win over everything above.
6. Approvals default-DENY on timeout, dismissal, process death; STOP cancels pending
   approvals and blocks execution. Nothing in either platform can auto-approve except
   Android's documented autopilot trust mode (no iOS equivalent).

### 2.4 auditRiskVocabulary (DEF-3)

- Field: audit entry `risk` (present on approval steps only).
- Vocabulary: the `riskClassPhrases` values (Android `RiskClass.label`), e.g.
  `"money"`, `"login / password"`, `"deletes data"`.
- Migration: iOS previously wrote enum-style names (`"FINANCIAL"`). iOS now writes
  phrases; **append-only audit history keeps old values**, so readers must accept
  both during migration (see `docs/audits/DEF2_MIGRATION_REPORT.md`).

## 3. Consumers inventory (who reads what)

**Code readers of the JSON files: none on either platform** — both platforms embed
the vocabulary in source (`PolicyModels.kt` / `Models.swift`). The contract is
enforced by tests; before v2, iOS's `testRiskTiersMatchContract` hardcoded the (wrong)
v1 values, and no test pinned contract↔Android. v2 closes that gap:

| Consumer | Reads | Change under v2 |
|---|---|---|
| `PhoneAgent …/PolicyModels.kt` | implements truth | none (contract conforms to it) |
| `PhoneAgent` policy tests (617) | Kotlin behavior | none required; **new** `PolicyParityVectorsTest` reads the shared vectors |
| iOS `Models.swift` RiskClass | implements copy | updated to 7 classes / v2 ranks+tiers (DEF-1) |
| iOS `PolicyTests.testRiskTiersMatchContract` | hardcoded mirror | re-pinned to v2 (7 classes) |
| **new** iOS `PolicyParityTests` | **reads v2 JSON + vectors** | enforces file↔enum parity at test time |
| iOS `PolicyEngine`/`RiskGrounder` | implements decision flow | DEF-1 parity update |
| Audit readers (export tooling) | `risk` field | phrases (v2 vocabulary); both values accepted during migration |
| Docs: `docs/audits/CRADEL_IOS_API_CONTRACTS.md`, `shared/contract/README.md`, `IOS_CONTRACT_RECONCILIATION.md` | reference | updated to v2 |

**Affected tests:** iOS `PolicyTests` (contract pin, +shortcut-capability case),
`ConfirmRiskyActionsTests` (grounding + confirm-off matrix), `LoopTests`
(mandatory-approval + duplicate-proposal), new `PolicyParityTests`; Android new
`PolicyParityVectorsTest`. No existing Android test is modified.

## 4. Compatibility with persisted data

| Data | v1 → v2 effect |
|---|---|
| Android audit JSONL | none — Android already wrote v2-compatible phrases |
| iOS audit JSONL (existing runs) | `risk` values `"AUTH"`-style remain valid *history*; new lines write phrases. Append-only, no rewrite. All other fields unchanged. |
| iOS `chat.json` / `run.json` | no risk vocabulary persisted (steps store decision/approval labels only — unchanged) |
| Decision labels, approval states/sources, floors, rule ids | unchanged (v1 set retained as `ruleIds.shared`) |
| New enum cases (`destructive`, `install`) | additive; no existing persisted value maps to them |

**No silent migration occurs:** no file is rewritten, no reader breaks, and the old
contract file remains exactly as it was.
