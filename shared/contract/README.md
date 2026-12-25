# CRADEL Shared Agent Contract

Platform-neutral artifacts that both the **Android** (`PhoneAgent/`, Kotlin) and **iOS**
(`ios/`, Swift) implementations conform to. Extracted during the iOS architecture effort
from the existing, tested Android definitions — **no Android code was changed to create
this directory**; the Kotlin sources remain the runtime source of truth on Android, and
each artifact below records the exact shape they already implement.

## Artifacts

| File | Source of truth on Android | Consumers |
|---|---|---|
| `action-schema.json` | `actions/Action.kt` + `agent/PromptBuilder.kt` (ACTIONS block) + `actions/ActionParser.kt` | iOS `ActionParser`; future Android conformance test |
| `native-tools.v1.json` | `core/agent/.../tools/` (ToolSpec/ToolRouter) + `app/.../tools/AndroidTools.kt` | Tier-1 tool layer: prompt TOOLS section, Ambiguous/PreconditionFailed/FallbackRequired vocabulary, tier routing |
| `policy-vocabulary.json` **(v1 — superseded, preserved byte-identical)** | `policy/PolicyModels.kt` + `policy/PolicyEngine.kt` rule ids | historical reference only; see v2 |
| `policy-vocabulary.v2.json` **(current)** | same, **verified against production source** (DEF-2 correction: 7 risk classes, Android ranks/tiers, permissionCategories, auditRiskVocabulary, per-platform ruleIds) | iOS `RiskClass`/`PolicyEngine` (`PolicyParityTests` reads this file); audit log consumers; spec: `../../DEF2_CONTRACT_V2_SPEC.md` |
| `policy-parity-vectors.json` | both implementations' decision flows | **identical vectors** run by iOS `PolicyParityTests` and Android `PolicyParityVectorsTest` |
| `audit-schema.json` | `data/AuditLog.Entry` (field list) | iOS audit writer; any cross-platform audit reader |
| `run-taxonomy.json` | `agent/AgentModels.kt` (`RunStatus`, `RunOutcome`, `statusForOutcome`) | iOS `RunModels`; status displays |
| `prompt-contract.md` | `agent/PromptBuilder.kt` | iOS `PromptBuilder` (byte-shape parity where stated) |
| `agent-messaging.v1.json` | `PhoneAgent/core/agent/.../collab/` (shared JVM) | Android + desktop `CollabSession` / `CollabNode`; 12 kinds unchanged |

> v1's `riskClasses` block contradicted its own declared Android source (AUTH/SENSITIVE
> tiers inverted, DESTRUCTIVE/INSTALL missing). v2 fixes it **additively** — v1 was left
> untouched and no persisted data was rewritten. Full discrepancy register and migration
> path: `docs/audits/DEF2_CONTRACT_V2_SPEC.md` + `../../docs/audits/DEF2_MIGRATION_REPORT.md`.

## Change process

1. A contract change **starts on Android** (it is the shipping product): change code +
   tests there first, land it green, then update the artifact in the same PR.
2. iOS must never diverge silently: if iOS needs a capability Android does not have, it is
   added as an **iOS-extension** marked `"platform": "ios"` inside the artifact — never by
   editing a shared definition in place.
3. Everything in these files is data/docs only: no secrets, no credentials, no endpoints.

## Honesty labels (used by iOS docs that reference these files)

- **conform**: iOS implementation is unit-tested against this artifact.
- **aligned**: shape copied from Android; iOS behavior tested but not byte-identical.
- **future**: artifact exists for planning; no implementation yet.
