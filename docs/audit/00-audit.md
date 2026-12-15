# Phase 0 — Repository Audit (before changing anything)

Date: 2026-12-03 · Branch `arena/c81ef63b-phone-agent` (tip `2cec281`) · Base of record: `origin/main` = `8ff50d9`
Labels: **[VERIFIED]** = measured in this session with the command/output shown · **[REPORTED]** = claimed by an
earlier report/CI/PR and not re-measured here · **[ASSUMED]** = inference from code structure · **[UNKNOWN]** = not
yet measured (listed in the risk register or gap analysis). No production code was changed in this phase.

---

## a. Repo map

```
/home/user/Phone-agent-/                       (workspace; branch arena/c81ef63b-phone-agent)
├── PhoneAgent/                                (Android project, single Gradle module `:app`) [VERIFIED]
│   ├── LICENSE                                Apache License 2.0, “Copyright 2026 PhoneAgent contributors” [VERIFIED]
│   ├── gradle/libs.versions.toml              AGP 8.5.2 · Kotlin 2.0.21 · Compose BOM 2024.09.03 ·
│   │                                          OkHttp 4.12.0 · Shizuku 13.1.5 · kotlinx-serialization-json 1.7.3 ·
│   │                                          coroutines 1.8.1 · junit 4.13.2 [VERIFIED]
│   └── app/
│       ├── build.gradle.kts                   appId/namespace `dev.phoneagent` · minSdk 30 · targetSdk 34 ·
│       │                                      versionCode 1 · versionName `0.1.0-phase1` [VERIFIED]
│       └── src/
│           ├── main/java/dev/phoneagent/
│           │   ├── agent/       AgentRuntime (orchestration), AgentLoop (observe→reason→act→verify),
│           │   │                PromptBuilder, LoopGuard, RunMetrics [VERIFIED]
│           │   ├── llm/         OpenAiCompatBackend, EndpointPolicy (cleartext guard), ModelCatalog,
│           │   │                ModelProfiles, TermuxGuide (llama.cpp launcher) [VERIFIED]
│           │   ├── actions/     Action, ActionParser (tolerant JSON), ActionExecutor (a11y),
│           │   │                NodeResolver, CoordinateResolver [VERIFIED]
│           │   ├── policy/      PolicyEngine (risk tiers), PolicyModels, AllowList,
│           │   │                ApprovalHandler → ui/stop/ApprovalBroker (default-DENY, 120 s) [VERIFIED]
│           │   ├── observation/ ScreenshotCapturer, ScreenObserver, ObservationStrategy,
│           │   │                SettleWatcher (a11y-event debounce), UiTree, SetOfMarks [VERIFIED]
│           │   ├── service/     AgentService (foreground, stop), GuardedActionRunner (policy→approval→execute),
│           │   │                PhoneAgentAccessibilityService [VERIFIED]
│           │   ├── data/        AppSettings, KeyStore (AndroidKeyStore), TaskTemplates,
│           │   │                AuditLog (JSONL), RunStatus/StopStore [VERIFIED]
│           │   ├── ui/          task/, voice/, settings/, setup/ (onboarding), stop/ (approval UI) [VERIFIED]
│           │   └── shizuku/     ShizukuExecutor (elevated input path) [VERIFIED]
│           ├── test/           JVM unit tests, 274 @Test across 27 files [VERIFIED]
│           └── (no androidTest/)             no instrumented tests today [VERIFIED]
├── docs/                    LATENCY_BENCHMARK.md · audit-missing-action-investigation.md (prior F1 round) ·
│                            LLAMA_CPP_GUIDE.md · OPTIMIZATION_REPORT.md [VERIFIED]
├── benchmark/               image-payload-benchmark.md · prompt-benchmark.md (CI-published) [VERIFIED]
├── scripts/                 latency_benchmark.sh · lfm25_action_repro.sh [VERIFIED]
├── dist/PhoneAgent-debug.apk committed to the branch by CI [VERIFIED]
└── .github/workflows/       ci.yml + apk.yml (workflow v3) [VERIFIED]
```

Runtime dependency chain (no other backend exists): Phone app ⇄ local/remote OpenAI-compatible endpoint
(default `http://127.0.0.1:8080/v1` = Termux llama.cpp or a PC backend) — **no cloud service of ours, no account
system, no telemetry SDKs** (grep for telemetry/analytics only matches the Settings UI string claiming their
absence) [VERIFIED].

## b. Verification of the claims in master prompt §4

| Claim (as REPORTED) | Status | Evidence |
|---|---|---|
| CI green with test counts | **Updated [VERIFIED]** | Latest full run (CI `47294859929`, head `3cbcd59`): `tests=274 failures=0 errors=0 skipped=0 suites=27` — master prompt’s “265” is stale |
| Commit `f8d10d9` | **[VERIFIED]** | `f8d10d9` exists on `origin/main` (merged as PR #4) |
| PRs #2–#4 merged | **Updated [VERIFIED]** | PRs #1–#6 all merged; latest #6 (latency) → `origin/main` = `8ff50d9` |
| APK 58,412,938 B, sha256 `337f84d9…`, `dist/` | **Updated [VERIFIED]** | `dist/PhoneAgent-debug.apk` = **58,445,706 B**, sha256 `6a00e6a764ad7b9c9125c1233b8f925e6daa7db1cc0aef5d2a3bcd54bacf1f8b` (latency build) |
| Termux flow works | **[VERIFIED device, prior session]** | Device executed `open_app` after PR #5 fix; Termux guide + repro scripts published |
| `gitleaks` secret scan | **[ASSUMED→partially VERIFIED]** | `gitleaks` binary not present in sandbox; manual scan this session: no `sk-`/`AIza`/`ghp_`/API-key literals, no hardcoded secrets [VERIFIED by grep] — full gitleaks run pending Phase 9 |
| Screenshots are the only product evidence | **[VERIFIED]** | This session has no device attached; device-run claims stay [REPORTED] until re-run |

## c. Data-flow call graph (one step per hop, file:line @ tip `2cec281`)

```
[User taps Run]
 → AgentRuntime.start(...)                         agent/AgentRuntime.kt:57
 → ScreenObserver created                          agent/AgentRuntime.kt:80
 → GuardedActionRunner(policy, approvals,          agent/AgentRuntime.kt:193
      execute = ::executeOnDevice)                 service/GuardedActionRunner.kt:22
 → loop.run()                                      agent/AgentRuntime.kt:242
    └─ AgentLoop.run():                            agent/AgentLoop.kt:50
       observe  → observer.observe()               agent/AgentLoop.kt:70  (ScreenObserver.kt:242)
       reason   → PromptBuilder.userPrompt(…)      agent/AgentLoop.kt:109 (PromptBuilder.kt:174)
                  OpenAiCompatBackend.complete     llm/OpenAiCompatBackend.kt:105
                  ActionParser.parse(content)      agent/AgentLoop.kt:219 (ActionParser.kt:56)
       act      → runner.run(action)               agent/AgentLoop.kt:306
                    ├─ PolicyEngine.check(...)     service/GuardedActionRunner.kt:27
                    ├─ ApprovalHandler → Broker    service/GuardedActionRunner.kt:42 (ui/stop/ApprovalBroker.kt:25)
                    └─ execute(action)             service/GuardedActionRunner.kt:59
                       → executeOnDevice(...)      agent/AgentRuntime.kt:317
                          → ActionExecutor.execute actions/ActionExecutor.kt:27
                             → ScreenshotCapturer.capture (verify)  observation/ScreenshotCapturer.kt:24
       verify   → settle+delay(250 ms)             agent/AgentLoop.kt:314-318
       guard    → LoopGuard.record(screenHash,sig) agent/LoopGuard.kt:27  (abort @ agent/AgentLoop.kt:296)
       audit    → AuditLog.append(StepRecord)      agent/AgentRuntime.kt:153,261,288 → data/AuditLog.kt:95
       finish   → RunOutcome + AuditLog summary    agent/AgentLoop.kt:408
```

## d. Raw → parse → validate → execute locations, and the gaps vs master prompt §19.1

| Stage | Where | Status |
|---|---|---|
| Raw model output kept byte-for-byte | `AuditLog.StepRecord.rawModelOutput` → JSON `raw` (`data/AuditLog.kt:35,103`) | **[VERIFIED]** present (fixed in the F1 round) |
| Parsed object stored separately | `parsedJson` → `parsed` (`data/AuditLog.kt:37,104`) | **[VERIFIED]** |
| finish_reason stored | `finishReason` → `finish` (`data/AuditLog.kt:39,105`) | **[VERIFIED]** (added in F1 round) |
| `response_format` flag stored | `constraintsSent` → `schema` (`data/AuditLog.kt:40,106`) | **[VERIFIED]** — boolean only |
| `raw_request_body` / request snapshot | — | **GAP [VERIFIED absent]**: request payload is never captured (grep `rawRequest\|requestBody` empty). The F1 round had to reconstruct the wire payload by hand. |
| **Enforcement rung recorded** (none / prompt-only / grammar / json-schema / native-tool / provider-guard) | — | **GAP [VERIFIED absent]**: only `constraintsSent: bool`; today `schema=…, grammar=…` are sent together when grammar mode is on → two constraints on the wire at once, which master prompt §9.2 forbids unless tested |
| Policy decision recorded per action | `ActionDecision` + `audit` entries `policy_decision` | **[VERIFIED]** |
| Approval timeout default-DENY | `ApprovalBroker.kt:25,51-53` (120 s → DENY) | **[VERIFIED]** matches §25.3 |
| Native tool-calls API | — | **GAP**: OpenAI `tools` path never exercised on-device; llama.cpp `--jinja` path documented in `docs/LLAMA_CPP_GUIDE.md` but not adopted as default [VERIFIED absent from backend] |

## e. Dead code / TODO / hardcoded values / manifest surface

- `TODO|FIXME|XXX` in `app/src/main`: **none** [VERIFIED].
- No obviously unreferenced files found in a structural pass; `VoiceInput` is referenced from `TaskScreen` [VERIFIED].
- Hardcoded URLs: only `DEFAULT_BASE_URL = "http://127.0.0.1:8080/v1"` (`data/AppSettings.kt:51`, user-configurable)
  and a localhost example in `docs/LLAMA_CPP_GUIDE.md` [VERIFIED]. `EndpointPolicy` refuses `http://` to any
  non-loopback host (`llm/EndpointPolicy.kt:104`) [VERIFIED].
- Secrets: no API-key literals, no tokens, no credentials in code or config [VERIFIED by grep; full gitleaks pending].
- Telemetry: none [VERIFIED] (string in `SettingsScreen` only).
- Manifest exports: `MainActivity` (LAUNCHER) ✓, `AccessibilityService` (BIND_ACCESSIBILITY_SERVICE) ✓,
  `ShizukuProvider` (INTERACT_ACROSS_USERS_FULL) ✓ standard, `ApprovalReceiver` exported=false ✓,
  `FileProvider` exported=false ✓, `AgentService` exported=false ✓ — no unexpected attack surface found [VERIFIED].
- **Conflict with master prompt rule 3.1:** CI workflow commits `dist/*.apk` into the repo [VERIFIED] while §3.1
  says never commit APKs → decision **D13** below.

## f. Test inventory [VERIFIED — 274 tests / 27 files, matches CI]

| Group | Files (tests) |
|---|---|
| Actions | ActionParserTest (35), NodeResolverTest (6), CoordinateResolverTest (9), UntrustedContentTest (7) |
| Agent loop | AgentLoopTest (28), LoopGuardTest (5), PromptBuilderTest (17), TokenBudgetTest (5), VisionPayloadTest (5), ObsStrategyTest (5), ImagePayloadBenchmarkTest (1), PromptBenchmarkTest (1) |
| Policy/approvals | PolicyEngineTest (24), AllowListTest (6), GuardedActionRunnerTest (7) |
| Data/settings | AppSettingsTest (6), TaskTemplatesTest (10), KeyStore not unit-tested (Android-only) |
| LLM | OpenAiCompatTest (13), EndpointPolicyTest (10), ModelCatalogTest (9), ModelProfilesTest (7) |
| UI/observation | UiTreeTest (12), SetOfMarksTest (10), AppClassifierTest (8) |
| Infra/guide | TermuxGuideTest (11), ThroughputTest (7), ShizukuInputTest (10), PromptBench … (see above) |

Coverage gates: **none configured** [VERIFIED] (master prompt §13 wants ≥80% on core). No `androidTest/` [VERIFIED]
→ executor/gesture behavior (F4 class bugs) currently has **no automated on-device proof**.

## g. Risk register (ranked by potential user harm)

| # | Risk | Evidence | Disposition |
|---|---|---|---|
| R1 | **Context overflow silently truncating the system prompt** — TermuxGuide/LocalModelSettings default `-c 4096` (`TermuxGuide.kt:49`, `LocalModelSettings.kt:137`) while the F1 device run reported `prompt_tokens=4121` (> 4096 incl. completion) | [VERIFIED config + [REPORTED device tokens] | P0: pre-flight token guard + raise default ctx to 8192 (Phase 1 task P1-6) |
| R2 | Task-adherence (F2-class): policy gates *risk*, not *relevance* — `open_url` is SENSITIVE→approval only (`PolicyEngine.kt:156`); an unrelated `example.com` is never rejected by contract | [VERIFIED] | P0: task contract + relevance rejection in Phase 1 |
| R3 | No raw request capture / no rung recording → future diagnosability weaker than §19.1 | [VERIFIED absent] | P0: Phase 1 task P1-7 |
| R4 | Vision screenshots leave the device when user switches `localOnly` off; per-provider cloud consent doesn’t exist yet (master prompt §7.3) | [ASSUMED from settings model] | P1: Phase 2 consent UI; default stays local-only |
| R5 | Interruption: no persistence (no Room), task state lost if service dies; only audit JSONL survives | [VERIFIED absent] | P1: Phase 3 |
| R6 | LoopGuard aborts only (no recovery ladder T1–T4) — wastes a step but safe | `agent/LoopGuard.kt:27-56` [VERIFIED] | P1: Phase 1 recovery ladder |
| R7 | Approval fatigue: confirmations-off allows all non-hard-blocked risks (`PolicyEngine.kt:170-184`) | [VERIFIED] | Keep hard-block set; decision D6 on strictness |
| R8 | Dual constraints (grammar + response_format) both sent when grammar mode on | `OpenAiCompatBackend.kt:190-206` [VERIFIED] | Decision D14: test or split before enabling grammar |
| R9 | No instrumented tests → F4-class gesture regressions only caught by hand | [VERIFIED absent] | Phase 1: pure `scrollToGesture` + JVM tests; Phase 9: emulator suite |
| R10 | APK committed to git (rule 3.1 conflict) | [VERIFIED] | Decision D13 |

## h. Phone-only mission gap analysis (Pillar “Private” / P0 phone-only)

| # | Gap vs master prompt | Current state | Phase |
|---|---|---|---|
| G1 | On-device inference | **Absent**: local model = Termux llama.cpp sidecar (power-user path, documented + tested). No in-app engine | Phase 6 |
| G2 | Provider config from the phone | **Present**: `ModelEndpointCard` + `KeyStore` (AndroidKeyStore) + Test-connection button [VERIFIED]. Single endpoint slot — no provider registry, no multi-key/quota | Phase 2 |
| G3 | No cloud/account/telemetry | **Conformant** [VERIFIED] | — |
| G4 | Multi-benchmark suite with medians/p90 | **Partial**: image-payload + prompt benchmarks published [VERIFIED]; throughput suite exists as JVM tests; **no YAML suite, no device export** (avg-only device metrics) | Phase 1 (suite) / Phase 9 (publish) |
| G5 | State machine (§6: CREATED…RESUMED, INTERRUPTED) | **Partial**: `RunStatus` enum exists; no persistence, no RECOVERING/RESUME transitions | Phase 3 |
| G6 | Task/state persistence | **Absent** (JSONL audit only) | Phase 3 |
| G7 | Action vocabulary drift vs master prompt §17.1 | `press` includes `lock/notifications/quick_settings` but **no `enter`**; scroll uses `node_id` (not `target_node_id`); `wait` clamps to 10 s (spec says ≤5 s); no `request_screenshot` | Phase 1 decision (D16) |
| G8 | Performance screen with p50/p90/ETA | **Partial**: `RunScreen` shows step + duration only (`RunScreen.kt:14`) | Phase 5 |
| G9 | Coverage gates, multi-module `:core:*` | **Absent** (single `:app`, no gates) | Phase 9 |
| G10 | Native tool-calls as first-class rung | **Absent** (content-JSON only) | Phase 2/4 (benchmark-gated) |

**Bottom line:** the phone-only *control* path (start, speak, approve, stop, export audit, local endpoint config) is
real and tested [VERIFIED]; the phone-only *local intelligence* path still requires Termux [VERIFIED]; everything
above is small, reversible, interface-guarded work — no rewrites proposed (rule R7).
