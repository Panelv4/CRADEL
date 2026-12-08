# CRADEL Shared Agent Contract (v1)

Platform-neutral artifacts that both the **Android** (`PhoneAgent/`, Kotlin) and **iOS**
(`ios/`, Swift) implementations conform to. Extracted during the iOS architecture effort
from the existing, tested Android definitions — **no Android code was changed to create
this directory**; the Kotlin sources remain the runtime source of truth on Android, and
each artifact below records the exact shape they already implement.

## Artifacts

| File | Source of truth on Android | Consumers |
|---|---|---|
| `action-schema.json` | `actions/Action.kt` + `agent/PromptBuilder.kt` (ACTIONS block) + `actions/ActionParser.kt` | iOS `ActionParser`; future Android conformance test |
| `policy-vocabulary.json` | `policy/PolicyModels.kt` + `policy/PolicyEngine.kt` rule ids | iOS `PolicyEngine`; audit log consumers |
| `audit-schema.json` | `data/AuditLog.Entry` (field list) | iOS audit writer; any cross-platform audit reader |
| `run-taxonomy.json` | `agent/AgentModels.kt` (`RunStatus`, `RunOutcome`, `statusForOutcome`) | iOS `RunModels`; status displays |
| `prompt-contract.md` | `agent/PromptBuilder.kt` | iOS `PromptBuilder` (byte-shape parity where stated) |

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
