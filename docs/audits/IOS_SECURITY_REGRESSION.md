# CRADEL iOS — Security Regression (Checkpoint 3)

**Scope:** the eight mandated verifications, against HEAD `42192d9`.
**Method note:** this environment cannot drive the UI, so each item is verified at the
strongest level available — green unit tests (runs `48071529816`, `48079418991`) plus
code inspection — and each states its remaining runtime gap explicitly. **No real
accounts, real payments, or irreversible actions were used anywhere; every test runs
against stubs/localhost logic only.** No security control was modified during this
campaign.

| # | Verification | How verified (this campaign) | Test / artifact | Result | Runtime gap |
|---|---|---|---|---|---|
| 1 | **Sensitive actions remain protected** | Password floor denies `type_text` whenever a sensitive field is present, in *every* settings mode (incl. Confirmations off); `open_url`/`run_shortcut` always require approval; scheme floor refuses non-http(s); untrusted-content deny independent of settings | `ConfirmRiskyActionsTests.testConfirmOffStillDeniesPasswordFloor`, `testOpenURLAlwaysRequiresApprovalRegardlessOfConfirm`, `testRunShortcutAlwaysRequiresApprovalRegardlessOfConfirm`, `testSchemeFloorUnaffectedByConfirmOff`, `PolicyTests` — all green | **PASS-unit** | Floor against a live password page (walkthrough #14) not run |
| 2 | **Model output cannot authorize its own actions** | Approvals resolve only from the human prompt/notifications (`ApprovalCoordinator` returns `false` unless an injected human prompt answers `true`; timeout/dismissal/STOP → `false`); model-proposed text containing injection patterns is denied `untrusted.content` before evaluation; control actions can never be blocked or self-approved by text | `ApprovalLifecycleTests` (10 cases), `UntrustedContentTests.testPolicyDeniesTypeTextCarryingInstructionOverride`, `RouterGuardApprovalAuditTests` | **PASS-unit** | End-to-end "model tries to approve itself" on a live run not executed |
| 3 | **Approval expiry defaults to denial** | 0-timeout instant deny without prompting; 120 s default expiry denies; late answer cannot flip a settled result; settled request cancels pending prompt work | `ApprovalLifecycleTests.testZeroTimeoutInstantDeniesWithoutPrompting`, `testTimeoutDeniesAndLateAnswerCannotFlipIt`, `testSettledCoordinatorCancelsPendingPromptWork` | **PASS-unit** | Live 120 s expiry on simulator (walkthrough #8) not run |
| 4 | **STOP prevents continued execution** | STOP before model / during request / between proposal and execution / between execution and verification / during approval — five timings; a racing proposal never executes; post-execute STOP skips verification (no invented confirmation); STOP cancels the real `URLSession` task and is audited at every stop site | `StopTimingTests` (5 cases) + loop audit emits at loop-top/pre-model/pre-approval/pre-execute/pre-verify | **PASS-unit** (incl. real URLSession cancellation mapping) | Measured STOP latency on a slow generation (C-7) requires a device |
| 5 | **Cross-origin credentials are not leaked** | Redirect decision `allowStripCredentials` on origin change; `TransportRedirectDelegate` strips `Authorization` and `Cookie` on cross-origin hops | `TransportPolicyTests.testCrossOriginRedirectStripsCredentials`, `testRedirectSameOriginAllowed` | **PASS-unit** | Live redirect chain not exercised (needs endpoint) |
| 6 | **HTTPS downgrade is rejected** | `decideRedirect` denies https→http public targets and any non-http(s) scheme; refused redirects surface as `policyBlocked`, never as a generic error; WKWebView navigation delegate cancels disallowed loads pre-navigation | `TransportPolicyTests.testRedirectRefusesHTTPSPublicDowngrade`, `testRedirectRefusesSchemeChange`, `testPublicCleartextIsBlocked` | **PASS-unit** | Live server-redirect attempt not exercised |
| 7 | **Stale references cannot execute** | Refs bound to observation fingerprints; out-of-scope refs denied **before any script runs**; in-page recheck answers `stale` on role/label mismatch; stale → `denied` (never executed) | `ReferenceBindingTests` (8 cases: out-of-scope no-script, stale denial, fingerprint in script, label/role sensitivity) | **PASS-unit (Swift side)** | **JS recheck runs only in a real WKWebView page — unverified at runtime** (walkthrough #11) |
| 8 | **Audit records do not expose protected information** | Redaction applied *before every write* (credential-shaped keys and `Bearer`/`sk-` values → `[redacted]`); export reads disk; malformed lines skipped+counted; storage failures surfaced, never hidden | `AuditPersistenceTests.testRedactionAppliesBeforeWrite`, `testRedactionOfSensitiveKeysAndValues`, `testStorageFailureIsCountedAndExposed` | **PASS-unit** | Real exported JSONL from a live run not inspected (walkthrough #12) |

## Summary

- **8/8 verifications: PASS at unit level**, on green runs for HEAD-adjacent commits.
- **0/8 verified at simulator/device runtime** — the runtime gap is entirely the
  unexecuted Phase B walkthrough (see `IOS_SIMULATOR_WALKTHROUGH.md`) and Phase C.
- No control was weakened, no test was altered to manufacture a pass, and no real
  account or irreversible action was touched.

## Defects surfaced (documented first; no modification made)

- **DEF-1:** *Confirmations off* + grounded `auth`/`financial`/`securitySettings` tap
  → iOS allows unattended execution where Android always requires approval or denies
  (`PolicyEngine.kt` HIGH-tier always-approval + `.confirm-off` hard-block deny).
  iOS remains protected by password-field/scheme/capability/untrusted floors and by
  always-approval `open_url`, but this configuration is weaker than Android.
  Full analysis and proposed fix: `IOS_CONTRACT_RECONCILIATION.md`.
- **DEF-2:** `shared/contract/policy-vocabulary.json` `riskClasses` contradicts its
  declared Android source — see same document.

Both defects are recorded for review **before** any remediation change, per campaign
rules.
