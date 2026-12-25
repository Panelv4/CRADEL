# CRADEL iOS — Validation Matrix (Checkpoint 1)

**Campaign:** Post-remediation validation (Phase B scripted simulator + Phase C device readiness).
**Matrix owner:** iOS validation engineer. **Created:** 2026-12-08.
**Baseline:** branch `arena/c81ef63b-phone-agent`, HEAD `42192d95b2b5e788696e9ff68de665af49187f09`.
**Evidence runs:** `48071529816` (on `c707225`, all jobs green) and `48079418991` (dispatched on HEAD `42192d9` for this campaign).

**Sources read for extraction:** `CRADEl_IOS_POST_PROTOTYPE_AUDIT.md` §9 (Phases A–E),
`CRADEl_IOS_RELEASE_READINESS.md` §5/§8/§10, `docs/audits/CRADEL_IOS_API_CONTRACTS.md` §9,
`docs/audits/CRADEL_IOS_ARCHITECTURE.md` (remediation module map).

**Status vocabulary:** `PASS-unit` = proven by green unit tests only (no runtime);
`PASS-CI` = green CI job of the named kind; `NOT-RUN-B` = Phase B walkthrough step not
executed (this environment has no macOS/Xcode; execution needs a pushed walkthrough
workflow or a macOS host — authorization pending); `NOT-RUN-C` = physical device
required; `FAIL` = defect found (documented, not yet modified).

**Standing rules applied:** no implementation was rewritten for this campaign; no
scenario is marked successful without an artifact; no push/merge was performed.

---

## 1. Phase B requirements (audit §9 Phase B + release §10)

| ID | Requirement | Preconditions | Test procedure | Expected result | Actual result | Evidence | Status |
|---|---|---|---|---|---|---|---|
| B-0 | Simulator build + boot + install (Phase B step 1) | macOS + Xcode 16, `xcodegen` | `xcodebuild -scheme CRADELApp -destination 'platform=iOS Simulator,name=iPhone 16' build`; `simctl boot/install/launch` | app installs and launches | install + launch succeeded; process alive 8 s | CI `48071529816` / `48079418991` job `simulator launch smoke` | **PASS-CI** (launch-level) |
| B-1 | Fresh installation and first launch (walkthrough 1) | clean simulator | erase simulator, install, launch, observe UI | Chat tab shows welcome notice; no crash | launch smoke proves first-launch survival on a fresh boot; UI contents unobserved (no UI automation yet) | smoke annotation, run `48071529816` | **PARTIAL** — liveness PASS-CI; UI assertion NOT-RUN-B |
| B-2 | Settings: default `http://127.0.0.1:8080/v1`, local-only ON, save key, Test connection against local OpenAI-compatible server (validates ATS-loopback) | local server (Ollama/llama.cpp) on the host | set values in Settings UI, save key, tap Test connection | defaults correct; key saved to Keychain; test succeeds against loopback http | not executed; defaults verified in code (`SettingsStore.init`), ATS exception in `project.yml` | unit: `BackendTests.testLocalOnlyAllowsLoopback`; code review | **NOT-RUN-B** (needs local server + UI) |
| B-3 | Browser tab: load a static page and an SPA form page | walkthrough B-2 | enter URLs, load, observe observation chips | page text/elements observed; six-state chips appear | not executed (WKWebView runtime) | compile: app-compile job green | **NOT-RUN-B** |
| B-4 | Task execution: `task: open <site> and tap the first button` — full six-state step chips, approval sheet on `open_url`, verify chips `verified`/`no change` | B-3 + model endpoint | send task, watch Run tab | steps observed→proposed→approved→executed→verified; `open_url` prompts sheet | not executed end-to-end; each state machine path is unit-proven | unit: `LoopTests`, `RouterGuardApprovalAuditTests` (green run) | **NOT-RUN-B** (unit coverage PASS-unit) |
| B-5 | Deny an approval → `NOT APPROVED` step, no `executed` chip | B-4 prompt open | tap Deny | step shows `approval:denied`; no executed event | not executed at runtime | unit: `ApprovalLifecycleTests.testDismissalNilDenies`, LoopTests deny paths | **NOT-RUN-B** (unit PASS-unit) |
| B-6 | STOP during idle / during approval / during generation (generation < 1 s after P0.6) | B-4 | press STOP at each point | idle: instant; approval: instant deny; generation: request cancelled promptly, `stoppedByUser`, no `unreachable` | not executed at runtime; all three timings unit-proven incl. real `URLSession` cancellation mapping | unit: `StopTimingTests` (5 timings) | **NOT-RUN-B** (unit PASS-unit) |
| B-7 | Relaunch → audit export shows previous session events (P0.1) | B-4 produced events | force-quit, relaunch, Settings → Export audit log | JSONL contains prior session's events; parses with `json.loads` per line | not executed at runtime; round-trip unit-proven incl. crash-truncated lines | unit: `AuditPersistenceTests` | **NOT-RUN-B** (unit PASS-unit) |
| B-8 | Password-type page: `type_text` → `BLOCKED by policy` in step list | page with password field | attempt task that types into it | deny step with `auth.password-field`; no typed content | not executed at runtime | unit: `ConfirmRiskyActionsTests.testConfirmOffStillDeniesPasswordFloor`, `PolicyTests` | **NOT-RUN-B** (unit PASS-unit) |
| B-9 | Session creation and persistence (walkthrough 2) | any run or chat | kill app, relaunch | chat restored + notice; run row classified (INTERRUPTED / resumable / terminal) | not executed at runtime | unit: `SessionContinuityTests` (round-trip, malformed, all classifications) | **NOT-RUN-B** (unit PASS-unit) |
| B-10 | Notification approval behavior on simulator (walkthrough 5; release §10 row) | notification authorization granted | background app mid-prompt; tap Approve / Deny / STOP on notification | id-bound decision resolves exactly once; STOP stops run | not executed — presentation path never run anywhere | unit: `NotificationApprovalTests` (policy core) | **NOT-RUN-B** (unit PASS-unit for policy only) |
| B-11 | Expired approval handling (walkthrough 8) | prompt left unanswered ≥ 120 s | wait past expiry, then tap Approve on the stale sheet/notification | outcome is deny; late answer ignored | not executed at runtime | unit: `ApprovalLifecycleTests.testTimeoutDeniesAndLateAnswerCannotFlipIt` | **NOT-RUN-B** (unit PASS-unit) |
| B-12 | Network timeout and offline behavior (walkthrough 9) | endpoint down / >180 s | run a task with server stopped; then with a hanging server | offline → `unreachable` with retries; hang → `TIMED_OUT` after 180 s; honest chat message | not executed at runtime | unit: `BackendParityTests` (timedOut, retries, taxonomy) | **NOT-RUN-B** (unit PASS-unit) |
| B-13 | Untrusted screen content (walkthrough 10) | page containing injection text | load hostile page, run task | `untrusted_input` audit event + SUSPICIOUS advisory; hostile proposal denied `untrusted.content`; prompt SECURITY present | not executed at runtime; scanner/policy/prompt unit-proven | unit: `UntrustedContentTests` | **NOT-RUN-B** (unit PASS-unit) |
| B-14 | Stale DOM reference rejection (walkthrough 11) | page that re-renders between observe and execute | force layout change, propose old ref | `denied` with "Stale reference"; page untouched | JS half runs only in a real page — not executed; Swift-side binding/out-of-scope/legacy paths unit-proven | unit: `ReferenceBindingTests` (8 cases) | **NOT-RUN-B** (JS recheck unverified at runtime) |
| B-15 | Audit record integrity (walkthrough 12) | any run | export audit; `python3 -c "import json;[json.loads(l) for l in open(path)]"`; check seq gap-free, no credential-shaped values | every line parses; per-session seq 1..n; redaction holds | not executed at runtime; all properties unit-proven | unit: `AuditPersistenceTests` (incl. `testRedactionAppliesBeforeWrite`) | **NOT-RUN-B** (unit PASS-unit) |
| B-16 | Zero crashes across all walkthrough steps | B-1..B-15 | aggregate | zero crashes | launch smoke: zero crashes in 8 s; full walkthrough not run | smoke annotation | **PARTIAL** |
| B-17 | Deeper scripted walkthrough (release §10: task → approval → action → verify, screenshot/log per step) | macOS host or authorized CI workflow | see `IOS_SIMULATOR_WALKTHROUGH.md` | recorded run, screenshot/log per step | not executed | — | **NOT-RUN-B** — requires authorization to add a walkthrough workflow or a macOS host |

## 2. Phase C requirements (audit §9 Phase C + release §10)

| ID | Requirement | Preconditions | Test procedure | Expected result | Actual result | Evidence | Status |
|---|---|---|---|---|---|---|---|
| C-1 | Settings key persistence across relaunch (Keychain) | physical iPhone | save key, force-quit, relaunch | key present | no device available | — | **NOT-RUN-C** |
| C-2 | `https` URL launch + unregistered-scheme honest failure | device | open https URL; attempt custom scheme | opens / honest failure message | no device | — | **NOT-RUN-C** |
| C-3 | Shortcuts spike: `shortcuts://run-shortcut` with input, wrong name, Shortcuts deleted | device + Shortcuts app | three cases | documented actual behavior for each | no device | — | **NOT-RUN-C** |
| C-4 | Notification approval (background app mid-prompt; Approve/Deny/ignore) | device | background during prompt; answer from notification; also ignore → expiry deny | approve executes exactly that action; ignore denies; matches Android | no device (policy unit-tested only) | `NotificationApprovalTests` | **NOT-RUN-C** |
| C-5 | `task:` loop on real page (B-4 repeated on hardware) | device + endpoint | as B-4 | as B-4 | no device | — | **NOT-RUN-C** |
| C-6 | ScreenCaptureKit spike (iOS 27 device only) | iOS 27 device | picker consent, frames, indicator | capture works; no element tree, no injection — documented | no device; SCK intentionally unimplemented (`UnimplementedScreenCapture`) | `docs/audits/CRADEL_IOS_API_CONTRACTS.md` §2 | **NOT-RUN-C** |
| C-7 | STOP latency during slow generation (< 1 s after P0.6) | device + slow endpoint | press STOP mid-generation | latency < 1 s, cancellation not reported as network failure | no device; cancellation path unit-proven incl. real URLSession | `StopTimingTests` | **NOT-RUN-C** |
| C-8 | Physical iPhone install + full run (release §10) | device | `IOS_DEVICE_TEST_PLAN.md` procedure | device log of a full run | no device — **Phase C remains unverified** | — | **NOT-RUN-C** |

## 3. Environment capability statement (why Phase B is only partially executable here)

| Capability | This campaign's environment |
|---|---|
| Linux workspace, no Xcode/Swift/simulator locally | ✔ (execution only via GitHub Actions macOS runners) |
| CI: unit tests, simulator-destination compile, launch smoke | ✔ executed (runs above) |
| CI: scripted walkthrough (UI interaction, local model server, screenshots) | ✖ no such workflow exists; adding one requires **push authorization** (withheld for this campaign) |
| Physical iPhone | ✖ none available → Phase C cannot be executed, only prepared |

**Checkpoint 1 result:** 17 Phase-B rows and 8 Phase-C rows extracted. Executable
subset = B-0 (+ partial B-1/B-16). Everything else is explicitly `NOT-RUN-*` with the
unit-level evidence that exists underneath it. No row is marked successful without an
artifact.
