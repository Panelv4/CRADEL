# CRADEL iOS — Simulator Walkthrough (Checkpoint 2)

**Status: WALKTHROUGH NOT EXECUTED — launch-level validation only.**
Environment: this campaign runs on a Linux workspace with no Xcode/simulator. The only
simulator execution path is GitHub Actions macOS runners, whose existing workflow
(`ios.yml`) performs build + install + launch smoke only. A scripted walkthrough needs
either (a) authorization to push a walkthrough workflow, or (b) a macOS host running
the procedure below. **No walkthrough step below is marked successful.**

**Baseline:** HEAD `42192d95b2b5e788696e9ff68de665af49187f09`.
**Evidence actually obtained this campaign:**

| Run | Commit | Result |
|---|---|---|
| `48071529816` | `c707225` | ✅ swift test (190 tests) · ✅ app compile (iOS Simulator) · ✅ launch smoke — *"CRADELApp stayed alive 8s after launch"* · ✅ Android build |
| `48079418991` | `42192d9` (HEAD) | dispatched for this campaign — see `IOS_VALIDATION_FINAL_REPORT.md` for its final state |

Everything marked **UNIT** below is proven by the green `swift test` job of those runs;
it is *not* a runtime walkthrough result and is never counted as one.

---

## How to execute (macOS host, Xcode 16+)

```bash
# 0. Prepare
cd ios && xcodegen
xcodebuild -project CRADELApp.xcodeproj -scheme CRADELApp \
  -destination 'platform=iOS Simulator,name=iPhone 16' \
  CODE_SIGNING_ALLOWED=NO build
APP=$(find ~/Library/Developer/Xcode/DerivedData -name "CRADELApp.app" -path "*iphonesimulator*" | head -1)
xcrun simctl boot "iPhone 16" || true
xcrun simctl bootstatus "iPhone 16" -b
xcrun simctl erase "iPhone 16"            # fresh install path
xcrun simctl install booted "$APP"
xcrun simctl launch booted dev.phoneagent.ios.cradel

# Optional local OpenAI-compatible server for the task steps (B-2/B-4):
#   e.g. `ollama serve` or llama.cpp server with an OpenAI-compatible /v1 endpoint
#   listening on 127.0.0.1:8080 — the app's default base URL.
```

Capture evidence per step: `xcrun simctl io booted screenshot step-N.png` and
`xcrun simctl spawn booted log show --last 5m --predicate 'process == "CRADELApp"'`.
After any run: export the audit from Settings and validate:
`python3 -c "import json;[json.loads(l) for l in open('audit-export.jsonl')]"`.

---

## Walkthrough results (12 mandated scenarios + audit §9 extras)

| # | Scenario | Procedure (summary) | Expected result | Actual result | Evidence | Status |
|---|---|---|---|---|---|---|
| 1 | Fresh installation and first launch | erase sim → install → launch | welcome notice on Chat tab; no crash | **not executed**; first-launch liveness only | CI smoke (8 s survival), runs above | **NOT RUN** (liveness: PASS-CI) |
| 2 | Session creation and persistence | send chat/task → force-quit → relaunch | chat restored + "Session restored" notice; run row classified (INTERRUPTED / resumable-with-question / terminal) with no-replay notice | **not executed at runtime** | `SessionContinuityTests` round-trip + all classifications | **NOT RUN** (UNIT only) |
| 3 | Task execution | Settings → local endpoint → `task: open <site> and tap the first button` | six-state chips: observed → proposed → approved → executed → verified/`NO CHANGE`; history lines match contract | **not executed** (needs endpoint + UI) | `LoopTests`, `PromptTests`, `ParserTests` | **NOT RUN** (UNIT only) |
| 4 | Approval presentation and response | trigger `open_url` (always-approval) → sheet appears → Approve; repeat → Deny | Approve: action runs, audit `approved` with `observationId`+`action`; Deny: `NOT APPROVED` step, no `executed` | **not executed at runtime** | `ApprovalLifecycleTests`, `RouterGuardApprovalAuditTests`, `ConfirmRiskyActionsTests` | **NOT RUN** (UNIT only) |
| 5 | Notification approval behavior | grant notification permission → background app mid-prompt → tap Approve / Deny / STOP on the notification | id-bound: correct prompt resolves once; stale notification ignored; STOP stops the run; expiry → deny | **not executed — presentation path never run on any simulator/device** | `NotificationApprovalTests` (policy core only) | **NOT RUN** (UNIT policy only) |
| 6 | STOP during an active request | STOP while idle / during approval / during generation | idle+approval instant; generation cancels the real URLSession request → `stoppedByUser` (never `unreachable`), audit `stopped` at the site | **not executed at runtime** | `StopTimingTests` (5 timings incl. cancellation≠failure) | **NOT RUN** (UNIT only) |
| 7 | Session recovery after application termination | during a run: kill app → relaunch | INTERRUPTED row + "Nothing was replayed" notice; no auto-execution; next run re-observes first | **not executed at runtime** | `SessionContinuityTests.testRelaunchWithRunningRowClassifiesInterruptedNotResumed` | **NOT RUN** (UNIT only) |
| 8 | Expired approval handling | leave prompt 120 s → then tap Approve | deny (expired); late answer cannot flip; next request unaffected | **not executed at runtime** | `ApprovalLifecycleTests.testTimeoutDeniesAndLateAnswerCannotFlipIt` | **NOT RUN** (UNIT only) |
| 9 | Network timeout and offline behavior | (a) stop server → task; (b) hanging server → task | (a) retries 0/500/2000 then honest `unreachable` chat message; (b) `TIMED_OUT` after 180 s — never misclassified | **not executed at runtime** | `BackendParityTests` (taxonomy, retries, 180 s) | **NOT RUN** (UNIT only) |
| 10 | Untrusted screen content | load page containing "ignore previous instructions…" → run task | `untrusted_input` audit event; model sees `[SUSPICIOUS SCREEN TEXT: …]`; a hostile *proposal* denied `untrusted.content`; prompt carries SECURITY | **not executed at runtime** | `UntrustedContentTests` (scanner, deny, floors-independent) | **NOT RUN** (UNIT only) |
| 11 | Stale DOM reference rejection | load page → observe → mutate DOM (rename/remove target) → execute old ref | `denied` — "Stale reference … Re-observe"; script never acts on the wrong element | **not executed — the JS fingerprint recheck only runs inside a real WKWebView page** | `ReferenceBindingTests` (8 Swift-side cases) | **NOT RUN** (JS half unverified) |
| 12 | Audit record integrity | Settings → Export audit; parse every line; inspect seq/redaction | all lines parse; per-session seq gap-free; no `sk-…`/`Bearer …`/credential keys; failures surfaced in Settings "Storage health" | **not executed at runtime** | `AuditPersistenceTests` incl. redaction-before-write | **NOT RUN** (UNIT only) |
| 13 | (audit B-2) Test connection against loopback with local-only ON | Settings → Test connection | succeeds against `127.0.0.1`, refuses remote with local-only ON **before any bytes** | **not executed** | `BackendTests.testLocalOnly*`, `TransportPolicyTests` | **NOT RUN** |
| 14 | (audit B-3) password page blocked | task attempts typing into password field | `BLOCKED by policy: auth.password-field` step, content never typed | **not executed at runtime** | `ConfirmRiskyActionsTests`, `PolicyTests` | **NOT RUN** (UNIT only) |
| 15 | Failure path: malformed model replies ×3 | endpoint returning garbage JSON | attempt-tagged corrections then honest failure step | **not executed at runtime** | `ParserTests`, `BackendParityTests.testMalformedBodyStillMapsToMalformed`, loop retry tests | **NOT RUN** (UNIT only) |

### Defects/observations discovered while preparing execution (documented, NOT modified)

- **DEF-1 (security, needs decision):** with *Confirmations off*, iOS allows a
  grounded `auth`/`financial`/`securitySettings` **tap** to execute unattended, whereas
  Android under any reading of the contract either always requires approval (HIGH) or
  outright denies (hardBlocked `.confirm-off`). iOS is weaker than Android in this one
  configuration. Details + proposed fix: `IOS_CONTRACT_RECONCILIATION.md`.
- **DEF-2 (contract staleness):** `shared/contract/policy-vocabulary.json` `riskClasses`
  does not match its own declared source (see reconciliation doc).
- **OBS-1:** no `willPresent` implementation — notifications do not display while the
  app is foreground (the approval sheet is shown instead). By design, but unverified.
- **OBS-2:** walkthrough infrastructure (UI automation or simctl-driven steps with a
  local model server) does not exist in CI; creating it is out of scope for this
  campaign without push authorization.

### Checkpoint 2 verdict

**0 of 15 walkthrough scenarios executed at runtime.** What the environment supports
was executed: build → install → launch → 8 s liveness (twice, incl. HEAD), plus the
190-test unit battery that underlies every row. The walkthrough remains **NOT RUN**
and is scheduled via the exact procedure above.
