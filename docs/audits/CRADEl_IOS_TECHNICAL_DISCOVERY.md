# CRADEL iOS Technical Discovery

**Repository:** `github.com/Panelv4/CRADEL` · **Branch researched:** `arena/c81ef63b-phone-agent` (head at time of writing: `66f1e86` + CI commits) · **Date:** 2026-12-03 · **Status:** Research & discovery only — no application code was modified in producing this document.

> **Naming note:** CRADEL and PhoneAgent are the same product (repo `Panelv4/CRADEL`, Android package `dev.phoneagent`, app label "PhoneAgent"/"CRADEL"). This report treats them as one product throughout, as instructed.

**Labeling legend** — used on every non-obvious claim:

| Label | Meaning |
|---|---|
| **[FACT]** | Verified in this repository (file path given) or in official Apple documentation / primary sources fetched during this research. |
| **[ASSUMPTION]** | Reasonable inference not directly verified; must be validated before it is relied upon. |
| **[RECOMMENDATION]** | A judgment call by the author of this report. |
| **[UNKNOWN]** | Open question requiring device testing, Apple clarification, or further research. |

---

## 1. Executive Summary

CRADEL ("PhoneAgent") is a **feature-complete, sideload-only Android agent app** that lets a user-configured LLM observe and control the phone it runs on: a pure-Kotlin agent loop observes the screen through the Android Accessibility API, asks a model for exactly one JSON action per step, passes every proposed action through a code-resident policy engine (allow / ask / deny), executes it, verifies the screen changed, and writes every step to an append-only audit log. It ships as a single APK with no server, no telemetry, and 615 green unit tests (CI run `47768731504`, coverage gate ≥80% on parser/policy/loop/backend). **[FACT]**

An iOS version is **feasible, but with a fundamentally smaller capability envelope**. Three walls bound it, and none of them is an engineering problem:

1. **No cross-app control surface exists on iOS.** An ordinary third-party iOS app cannot inspect another app's UI hierarchy, cannot inject taps/typing into another app, and cannot register as a system accessibility service. Android's `AccessibilityService` (read tree + `dispatchGesture` + `performGlobalAction`) — the control surface the entire CRADEL agent loop is built on — has **no iOS equivalent, public or private-that-you-may-use**. **[FACT]** (evidence in §6.1, §7.1)
2. **No persistent background execution.** Android's foreground-service + wake-lock model (which hosts the agent loop, the Autopilot survey loop, and the floating orb) does not exist on iOS. Background execution is opportunistic, budgeted (~30 s refresh, minutes for processing tasks), and killed when the user returns to the device. **[FACT]** (§6.9)
3. **App Review treats "one app driving another app" as a misuse of public APIs.** Guideline 2.5.1 requires APIs to be used for their intended purpose; Apple has rejected automation apps on exactly this basis (precedent in §7.2). A CRADEL-like app positioned as "controls your whole phone" carries real rejection risk; positioned as "an assistant that runs *its own* actions and your shortcuts," it is ordinary. **[FACT + RECOMMENDATION]**

What *is* new in iOS's favor (as of iOS 27, released 2026-09-14): **ScreenCaptureKit now runs on iPhone/iPad**, letting an app stream the *entire display* (other apps included) after the user picks it in a system content-sharing picker — this restores **observation** (pixels for a vision model) but **not actuation** (still no way to tap what you see). **[FACT]** (Apple sample: "Capturing screen content on iOS", iOS 27.0+, fetched during this research)

**What survives the port intact:** the product identity (local-first, BYO model, policy-before-device, approvals, STOP, audit, honest limits), the **backend contract** (OpenAI-compatible + Gemini HTTP, tool-calling rungs, vision payloads), and the **architecture seams** the repo already maintains — `AgentLoop` has no Android imports (it talks to injected `ScreenObserver` / `ActionRunner`), `PromptBuilder`, `ActionParser`, the `Action` vocabulary, `PolicyEngine` tiers, `LoopGuard`, `TokenBudget`, and the audit schema are all pure Kotlin/JVM and unit-tested. **[FACT]**

**What must be re-architected on iOS:** the device adapter (what an "action" can even be), the execution host (foreground app session instead of a background service), the Autopilot model (no equivalent — see §15), and local-model hosting (no Termux/llama.cpp server loop on iOS; options are in-app llama.cpp, Apple's FoundationModels framework, or cloud only). **[FACT/RECOMMENDATION]**

**Verdict preview (§15):** an iOS **MVP** that is genuinely useful — CRADEL chat cockpit + provider settings + policy/approval/audit core + an agent loop that can act *inside CRADEL itself*, *inside an in-app WKWebView*, via *URL-scheme app launches*, and via *user-installed Shortcuts* — is achievable and reviewable. **Full Android parity (drive arbitrary third-party apps, Autopilot survey, floating orb over other apps) is impossible on iOS** and should not be promised. **[RECOMMENDATION]**

---

## 2. Complete Existing Architecture

### 2.1 Repository layout

```
Panelv4/CRADEL/
├─ README.md                     # product manual: build from phone, safety model, limits
├─ PhoneAgent/                   # the Gradle project (rootProject.name = "PhoneAgent")
│  ├─ settings.gradle.kts        # includes :app and :core:geometry
│  ├─ build.gradle.kts           # AGP 8.5.2 / Kotlin / Compose / serialization (version catalog)
│  ├─ gradle/libs.versions.toml
│  ├─ app/                       # single Android application module
│  │  └─ src/main/java/dev/phoneagent/   # 96 Kotlin files, 17,396 lines
│  │  └─ src/test/java/dev/phoneagent/   # 60 test suites, 615 tests (all green on CI)
│  ├─ core/geometry/             # pure-Kotlin module (no Android): ScrollGeometry,
│  │                              #   CoordinateMapper, Rect2 — the "first :core:* module" pattern
│  └─ docs/PHASE0-PLAN.md, PHASE1-NOTES.md
├─ .github/workflows/build.yml   # assembleDebug + tests + JaCoCo ≥80% gate + prompt/image
│                                #   benchmark regression gates + APK artifact (P8)
│   ├─ emulator.yml, native-engine.yml
├─ benchmark/                    # prompt-benchmark.md, image-payload-benchmark.md (frozen baselines)
├─ benchmarks/                   # baseline/, fixtures/, suites.json
├─ ci/                           # captured gate outputs (coverage.txt, benchmark-regression.txt…)
├─ scripts/                      # coverage_gate.py etc.
├─ docs/, demo/
└─ Phone-agent-complete.zip      # untracked; never committed
```

**Build facts [FACT]:** `minSdk 30`, `compileSdk/targetSdk 34` (`app/build.gradle.kts:40-47`); Kotlin + Jetpack Compose + DataStore + OkHttp + kotlinx.serialization + Shizuku (optional) — no DI framework (manual singletons in `PhoneAgentApp.kt`); tests are pure JVM (no emulator required for the main suite).

### 2.2 Component map — how things communicate

```
                    ┌───────────────────────────── user surfaces ─────────────────────────────┐
                    │  AssistantScreen (chat)   TaskScreen   RunScreen   FloatingOrb (overlay) │
                    │  VoiceInput (system ASR)  Settings/Setup/Logs   ApprovalDialog           │
                    └───────┬──────────────────────────┬──────────────────────────┬───────────┘
                            │ ChatRouter               │ Intent(EXTRA_TASK)       │ tap/STOP
                            ▼                          ▼                          │
                 ConversationRepository        AgentService (FGS specialUse) ◄────┘
                 (DataStore, 80 msgs)           │  sticky-restart, Autopilot scheduler,
                                                │  notification+STOP, wakelock refresh
                                                ▼
                                       AgentRuntime.start()                 [agent/AgentRuntime.kt]
                                       ├─ TaskAuthorizationTracker.grant(runId, task)
                                       ├─ AuditLog (JSONL, daily files)
                                       ├─ createBackend(protocol from baseUrl)  → LlmBackend
                                       ├─ GuardedActionRunner(gate, approvals, execute)
                                       └─ AgentLoop(...)  ──────────────┐
                                                                       │
      ┌──────────────── AgentLoop [pure Kotlin, zero android.* imports] │
      │  observe → reason → act → verify → repeat                      │
      │   │                 │            │             │               │
      │   ▼                 ▼            ▼             ▼               │
      │ ScreenObserver   PromptBuilder  ActionParser  LoopGuard        │
      │ (injected)       + TokenBudget  + retries     TaskState        │
      └───────┬────────────────────────────────────────────────────────┘
              │ (production wiring lives in AgentRuntime)
              ▼
   gatedObserver: SettleWatcher → UiTreeBuilder.snapshot (Accessibility tree)
                → ObservationStrategy (TEXT_ONLY / ADAPTIVE / VISION)
                → VisionGate (LOCAL or per-provider screenshot consent)
                → ScreenshotCapturer (takeScreenshot API30+, downscale, set-of-marks, JPEG)
                → policy.checkScreen()  ── Deny ⇒ audit + null (run ends, model never sees it)
              │
              ▼
   GuardedActionRunner.run(action)                [service/GuardedActionRunner.kt]
     order: authorizationActive → currentObservation → gate.checkAction
          → Deny?            : return "BLOCKED by policy…"  (model reads the refusal)
          → RequireApproval? : ApprovalLedger begin→decide→claim (fingerprint-bound,
                               single-use, 120 s default-DENY; trust mode grants with
                               source="autopilot", still audited)
          → STOP check → execute
              │
              ├─ Action.ReadFile  → FileAccessService (SAF/app dirs, read-only)
              └─ everything else  → ActionExecutor (Main thread)
                     ├ GestureController.dispatchGesture (tap/swipe/long-press)
                     ├ node ACTION_CLICK / scroll / set-text (via UiTreeBuilder.lastIndex)
                     ├ TextInput (ime/commit) ; performGlobalAction (back/home/recents/…)
                     ├ AppLauncher (launch/openUrl via package manager)
                     └ ShizukuSupport (optional closed argv allow-list: svc wifi, settings put…)
              │
              ▼
   verify: delay → re-observe → hash/package/activity diff → ScreenDiff line summary
        → StepRecord (executed ⊇ settled ⊇ verified) → audit.append
```

### 2.3 Package inventory (96 files) and their Android coupling

| Package | Key files (LOC) | Responsibility | Android imports? |
|---|---|---|---|
| `agent/` | `AgentLoop` (667), `AgentRuntime` (482), `AgentModels` (393), `PromptBuilder` (235), `Autopilot`, `ConversationIntent` (212), `LoopGuard`, `TaskState` (242), `TokenBudget`, `PerfStats` | The brain: loop, wiring, prompts, chat/task routing, loop detection, budgets | **Loop/Prompt/routing: none (pure)** — `AgentRuntime` is the Android binder |
| `actions/` | `ActionParser` (808), `ActionExecutor` (244), `Action` (90), `GestureController`, `TextInput`, `AppLauncher` | Action vocabulary, JSON parsing/validation, device execution | Parser/Action **pure**; Executor/Gestures Android |
| `observation/` | `UiTreeBuilder` (199), `ScreenshotCapturer` (226), `UiTreeFormatter`, `SetOfMarks`, `VisionGate`, `ObservationStrategy`, `ScreenDiff`, `SettleWatcher`, `NodeResolver`, `TreeValidator`, `VisionMessages` | Screen understanding: tree snapshot, hashing, vision capture, consent gate | Builder/Capturer Android; formatter/strategy/gate/marks **pure** |
| `policy/` | `PolicyEngine` (714), `AppPolicyEngine`, `AppClassification`, `ApprovalLedger` (208), `TaskAuthorization`, `FileInspection` (261), `UntrustedContent`, `PolicyExplainer`, `PolicyModels` | The safety layer: screen gate, action gate, risk tiers, approvals, injection scan | **Pure** (takes `Observation` as data) |
| `llm/` | `OpenAiCompatBackend` (508), `GeminiBackend` (567), `BackendFactory`, `ChatModels`, `ActionGrammar`, `EndpointPolicy`, `EndpointTester`, `ModelProfiles`, `ModelCatalog`, `ModelStore`, `Throughput`, `VisionMessages`, `TermuxGuide` | Model integration: two wire protocols, constraint rungs (prompt/json_schema/grammar/tools), endpoint classification | **Pure** (OkHttp only) |
| `service/` | `AgentService` (557), `PhoneAgentAccessibilityService` (~100), `FloatingOrbService/Controller`, `OverlayController`, `GuardedActionRunner` (244), `FileAccessService` (247) | Execution hosts: foreground services, accessibility control surface, the guarded choke point | Android (by nature) — `GuardedActionRunner` itself is Android-free |
| `data/` | `SettingsRepository` (229), `AppSettings`, `ProviderRegistry`, `ConversationRepository`, `ProfileStore`, `AuditLog` (283), `KeyStore`, `RunStateStore`, `AllowListRepository`, `TaskTemplates`, `ProviderTemplates` | Persistence: DataStore prefs, provider profiles, chat transcript, profile facts, JSONL audit, Keystore keys | Android DataStore/Keystore; codecs/models **pure** |
| `ui/` | `SettingsScreen` (982), `AssistantScreen` (778), `RunScreen`, `TaskScreen`, `OnboardingScreen`, `ApprovalBroker/Dialog/Receiver`, `StopStore`, `VoiceInput`, `LogsScreen`, `TestActionsScreen`, `PermissionChecks` | Compose UI: cockpit, setup gates, approvals, STOP, voice, logs | Android/Compose |
| `shizuku/` | `ShizukuSupport` (269) | Optional shell transport with closed allow-list (`ShizukuPolicy` argv-only) | Android |
| `core/geometry` | `ScrollGeometry`, `CoordinateMapper`, `Rect2` | Pure geometry shared by loop and tests | **none (JVM module)** |

### 2.4 Entry points **[FACT]**

| Component | Manifest line | Role |
|---|---|---|
| `PhoneAgentApp` | `android:name=".PhoneAgentApp"` | Application; lazy singletons (`settings`, `keys`, `conversation`); seeds `AppContextHolder` for notification approvals |
| `MainActivity` | launcher activity, `singleTop` | Compose host (`PhoneAgentRoot`); notification permission; orb `ACTION_TALK` deep entry to voice |
| `service.AgentService` | `foregroundServiceType="specialUse"` | Hosts the agent loop; notification with STOP; sticky restart; Autopilot scheduler; wake lock while running |
| `service.FloatingOrbService` | `specialUse`, `stopWithTask=false` | User-enabled overlay pill above apps; tap-to-talk; never keeps the mic open |
| `service.PhoneAgentAccessibilityService` | `BIND_ACCESSIBILITY_SERVICE` + `res/xml/accessibility_service_config.xml` | The control surface: `canRetrieveWindowContent`, `canPerformGestures`, `canTakeScreenshot`, `flagReportViewIds` |
| `ui.stop.ApprovalReceiver` | `APPROVE`/`DENY` actions | Heads-up-notification approval buttons |
| `ShizukuProvider`, `FileProvider` | providers | Optional privileged transport; audit-log share export |

### 2.5 Permissions & security architecture **[FACT]**

- **Manifest:** `INTERNET`, `FOREGROUND_SERVICE(+SPECIAL_USE)`, `POST_NOTIFICATIONS`, `SYSTEM_ALERT_WINDOW` (floating STOP/orb), `WAKE_LOCK`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `QUERY_ALL_PACKAGES` (app list for `open_app`), optional `READ_CONTACTS`/`READ_CALENDAR` (counts only, per-permission consent), Shizuku queries.
- **Network:** `network_security_config.xml` allows cleartext **loopback only**; `localOnly` setting (default ON) makes `EndpointPolicy` refuse any non-loopback base URL before a request is built; API keys live in the Android Keystore (`data/KeyStore.kt`); `allowBackup=false`, no logcat logging of results (screen text never leaves the audit file).
- **Policy floors (never bypassed by settings):** deny-list apps; password fields never read and never typed into (`UiTreeBuilder` drops password text; `PolicyEngine` denies `TypeText` when `passwordFieldPresent`); `FLAG_SECURE`/secure-capture failure denies *all* actions on that screen; destructive actions require task-grounded authorization (delete verb in the original task + named target visible); send/commit requires exactly one recipient named in the task and visible on screen (group/mass sends hard-denied); non-http(s) URLs denied; `read_file` path-normalized and sensitive-path denied.
- **Approvals:** `ApprovalBroker` — in-app dialog when visible, heads-up notification otherwise; **120 s = denied** (default-deny on timeout, dismissal, or process death); `ApprovalLedger` binds each grant to an action+screen fingerprint, single-use, expiring; Autopilot trust mode skips the dialog but records `source="autopilot"` (denials never auto-granted).
- **STOP:** synchronous `StopStore` flag checked before *and* after execution, cancel-all approvals on stop, `emergencyStop()` cancels in-flight gestures (Android has no gesture-cancel API — a 1 ms no-op stroke cancels a drag, `GestureController.kt` doc).

### 2.6 Model integration & inference **[FACT]**

- One seam: `interface LlmBackend { complete(); completeVision(); description; lastTtfbMs; lastFinishReason; lastConstraintsSent; … }` (`llm/OpenAiCompatBackend.kt:21`). Two implementations: **OpenAI-compatible** (llama.cpp/Termux, OpenRouter, Groq, OpenAI, …) and **Gemini native** (`GeminiBackend.kt`), selected by `ProviderProtocol.fromBaseUrl(settings.baseUrl)`.
- **Constraint rungs** (how the JSON action survives the wire): `prompt_only` → `json_schema` (response_format, default ON) → optional GBNF `grammar` (llama.cpp, default OFF) → experimental native `tools[]` rung (default OFF; replaces response_format to dodge Groq's json-mode/tool-calls conflict). All measured per step in the audit (`rung`, `constraintsSent`, `finishReason`, `requestHash`).
- **Vision:** downscaled JPEG (default max dim 768, q70) + optional **set-of-marks** numbered circles mapped to node ids; `VisionGate` blocks images for cloud providers without per-provider consent — capture never even happens when blocked.
- **Profiles:** `ModelProfiles.resolve(settings)` tunes prompt budget, tree budget, temperature, output tokens, timeout per model class (`auto|small_local|medium_local|hosted`).
- **Local model (Android):** Termux + `llama-server` on `127.0.0.1:8080` (shared loopback namespace); `TermuxGuide` generates the commands; a unit test asserts the command never emits `0.0.0.0`. `BackendKind.ON_DEVICE` exists as an **honest stub** (README: needs NDK `.so` + model downloader + JNI — "Termux already gives you the same weights").

### 2.7 Conversation, memory, voice **[FACT]**

- **Chat cockpit** (`ui/chat/AssistantScreen.kt`): one transcript for conversation + task notices + clarifications. Routing is deterministic: `task:` prefix always starts the agent loop; `ConversationIntent`/`ChatRouter` classify `CONVERSATION | DEVICE_TASK | CLARIFICATION_REQUIRED | PROFILE_SETUP` (`agent/ConversationIntent.kt`); an in-progress task keeps running while the user chats.
- **Session persistence:** `ConversationRepository` (DataStore JSON, last 80 messages, kinds `chat/task/notice/clarification`); `RunStateStore` persists the active run so the service can sticky-restart/resume after process death.
- **Memory:** `ProfileStore` — one app-private `profile-facts.txt` of capped `key=value` lines (device model, OS, language, time zone, app names, permission counts — never message text/passwords/photos), rendered as ≤8 lines into the system prompt via `PromptBuilder.memorySummary`; view-and-delete in Settings.
- **Voice:** input = system recognizer (`RecognizerIntent.ACTION_RECOGNIZE_SPEECH`, no bundled model, warns when `localOnly` because most system recognizers upload audio); output = Android `TextToSpeech` (`AssistantScreen.kt:124-130`); orb tap opens voice, mic never left listening.

### 2.8 Autopilot & execution approval (current state) **[FACT]**

- **Autopilot** (shipped in PR #21, commits `a92482d`/`9356b75`/`b47d17c`): an always-able idle survey run (`Autopilot.IDLE_TASK`) — apps, file-tree names + text files, settings, battery/network — relaunched by `AgentService` on a 3 s delay (30 s backoff when a run fails in <20 s), posting a one-line notice to chat per pass; real tasks preempt the survey and resume it after; `Autopilot.suspended` set by ACTION_STOP until re-engaged.
- **Trust mode** (`AppSettings.autopilot` + `PolicyGate.autopilotTrust()`): lifts *only* the confirm-off hard-blocked deny branch; approvals are still executed through the ledger with `source="autopilot"`; deny-list, password, FLAG_SECURE, destructive grounding, local-only, and STOP floors remain absolute.
- **Task authorization:** the user's task text *is* the authorization scope; granted per run-id, revoked at every run exit so a stale loop iteration can never act.

### 2.9 Error handling, recovery, logging **[FACT]**

- **Loop guards:** malformed model output → kind-aware correction prompts (attempt-tagged, never identical retries); context-contract refusal before spending a request the server can't hold; model timeout measured then fail-fast (dead endpoint ≠ malformed reply); `LoopGuard` same-action+same-screen detection with a 3-tier recovery ladder (T1 drop history/image → T2 re-observe → T3 abort); unchanged-screen abort at configured streak; `ScreenDiff` reports node-level "no visible change" back to the model.
- **Run taxonomy:** `RunOutcome.Success | Failed | NeedsInput | TimedOut | Aborted | StoppedByUser` → `RunStatus` (`RunStatusTaxonomyTest` pins Failed→FAILED).
- **Audit:** append-only JSONL, one file per day, ~40 fields per step including raw model output, parsed JSON, policy decision + explanation, approval evidence, latencies (capture/encode/serialize/model/ttfb/prefill/generation), request hash/size, provider id/kind, vision-consent flag; in-app viewer + FileProvider share export; nothing logged to logcat.

### 2.10 Build, CI, deployment **[FACT]**

- `.github/workflows/build.yml`: JDK 17 + Gradle → `assembleDebug testDebugUnitTest coverageReport assembleDebugAndroidTest` → **coverage gate ≥80%** (`scripts/coverage_gate.py`, enforced) → **prompt + image benchmark regression gates** against frozen baselines in `benchmark/` → APK artifact `PhoneAgent-debug-apk`. Additional workflows: `emulator.yml`, `native-engine.yml`.
- Delivery model (README): **built entirely from a phone** — GitHub → Actions → sideload APK; explicitly **not Play-Store distributable** ("apps using Accessibility to let a model drive other apps are not permitted there"; `QUERY_ALL_PACKAGES` also restricted on Play).

### 2.11 Existing limitations & unfinished functionality **[FACT]**

| Item | State | Evidence |
|---|---|---|
| On-device inference (`BackendKind.ON_DEVICE`) | Honest stub; UI says "not in this build" | README "Optional extras"; `AgentService` message |
| Native tool-calls rung | Experiment, default OFF | `AppSettings.toolCallsExperiment` |
| GBNF grammar rung | Opt-in, auto-dropped if server rejects | `AppSettings.grammarConstrained` |
| Shizuku shell transport | Shizuku 13.x doesn't expose shell execution reflectively-resolved; card reports unavailability, falls back to Accessibility | `ShizukuSupport.kt` header, README |
| FLAG_SECURE / lock screen / OTP / captcha | Out of scope by design; run fails loudly | README "What it will not do" |
| Banking category heuristic | Package-keyword based; test asserts known miss (FLAG_SECURE + denylist are the real defense) | README |
| Play Store distribution | Impossible for this app class | README |

---

## 3. End-to-End Execution Pipeline

The canonical path, traced through actual code (this is the sequence any iOS port must either reproduce or consciously replace):

**1. User input** — a chat message in `AssistantScreen`, a task from `TaskScreen`, a `task:` prefixed message, or voice (system recognizer → `sendMessage`). `ConversationIntentParser` classifies; `ChatRouter` decides: ordinary reply / clarification / profile flow / **start task**. The UI then applies its own permission gates (Accessibility bound? overlay? notifications?) before firing `Intent(EXTRA_TASK)` at `AgentService`. **[FACT]**

**2. Run bootstrap** (`AgentRuntime.start`, `AgentRuntime.kt:70-…`) — refuses if a run is already live (one run at a time by design); requires `PhoneAgentAccessibilityService.instance`; `StopStore.reset()`; `TaskAuthorizationTracker.grant(runId, task)`; creates `AuditLog`; loads `PromptBuilder.memorySummary`; resolves model profile/timeout; builds the backend via `createBackend(...)`; constructs `GuardedActionRunner` and `AgentLoop`; launches a coroutine job forwarding `loop.state` → UI `RunSnapshot`. **[FACT]**

**3. Context acquisition** (the injected `ScreenObserver`) — on `Dispatchers.Main`: `SettleWatcher.awaitSettled()` (quiet period after the last accessibility event) → `UiTreeBuilder.snapshot(maxNodes)` walks the live `AccessibilityNodeInfo` tree into an Android-free `UiNode` mirror + flat text (DFS ids `n0…`; password text dropped; depth/count bounded) → `ObservationStrategy.shouldCaptureScreenshot(mode, nodeCount, treeText, passwordFieldsPresent, forceRequested)` decides whether to pay for an image (always no on password screens; always yes in VISION; ADAPTIVE only when the tree < 8 interesting nodes or < 240 chars) → `VisionGate.decide(provider)` may block *before* capture → `ScreenshotCapturer.capture` (system `takeScreenshot` API 30+, downscale, optional set-of-marks drawing, JPEG+base64, timing fields) → assembled `Observation` (package, activity, tree text, hash, node labels/resources/editables, image, marks, typed errors incl. `secureCaptureFailed`). **Then the screen gate:** `policy.checkScreen(obs)` — a deny audits `deny-screen` and returns `null`, which ends the run with "Could not read the screen…" — **the model never sees a denied screen**. **[FACT]**

**4. Model processing** — `PromptBuilder.userPrompt` builds: system prompt (action schema + rules; screen text is *data* inside `<<<SCREEN_DATA>>>` delimiters; profile memory lines) + user prompt (task, current-screen table, verbatim history window with summary compaction, last-error correction, task-state line, unchanged-streak note). `TokenBudget.contextContract(...)` **refuses before sending** if system+user+image+reply reserve exceeds the configured window. `backend.complete / completeVision` runs under `withTimeoutOrNull(modelTimeoutMs)`; metrics (chars, wall, TTFB, tokens, image bytes, capture/encode/serialize ms) are recorded per attempt. **[FACT]**

**5. Planning → tool selection (single action)** — the model replies with exactly one JSON object `{"thought","action","params"}` (or a native tool call on the experimental rung). `ActionParser.extractJsonObject` + `parse` validate against the sealed `Action` vocabulary; on error, a kind-aware correction (EMPTY/TRUNCATED/MISSING_FIELD/UNSUPPORTED/INVALID_VALUE…) triggers the next attempt — max `maxRetriesPerStep`. In vision mode raw taps are rescaled image→screen via `CoordinateMapper`, then `NodeResolver.tapUpgrade` prefers `tap_node` when the point provably sits inside a tappable node. Terminal actions short-circuit: `done`→Success, `fail`→Failed, `ask_user`→NeedsInput (a *waiting* state, not a failure); `request_screenshot` sets a one-shot force-capture flag. **[FACT]**

**6. Permission checks** (two gates, both code-resident) — (a) **loop guard** *before acting*: `LoopGuard.record(hash, signature)` may recover (tier 1/2) or abort; (b) **`GuardedActionRunner.run`**: task authorization must be live → must have a current observation (never act blind) → `PolicyEngine.checkAction` (hard denials → escalations by app category/screen keywords → send-grounding → destructive gate → risk-tier decision) → Deny returns a *result line* the model reads (execution continues with an alternative); RequireApproval goes `ApprovalLedger.begin → ApprovalBroker.request (120 s default-deny; trust mode grants with source="autopilot") → decide → claim` (fingerprint-bound, single-use) → STOP checked again → execute. **[FACT]**

**7. Device execution** — `Action.ReadFile` is routed off the accessibility path to `FileAccessService` (read-only, app dirs + SAF trees); everything else runs on the main thread through `ActionExecutor`: bounds-checked `dispatchGesture` tap/swipe/long-press, node `ACTION_CLICK`/scroll/set-text, `performGlobalAction` (back/home/recents/notifications/quick_settings/lock), `AppLauncher.launch/openUrl`, IME text commit, optional Shizuku argv allow-list commands. Each result reports *which strategy actually fired* (e.g., "tap_node fell back to raw coordinates"). **[FACT]**

**8. Result collection & verification** — `delay(delayAfterActionMs)` (350/500 ms by mode) → re-observe (one extra settle+beat in text mode if unchanged) → changed iff hash **or** package **or** activity differs; `ScreenDiff.summarize` produces the node-level delta; stage fields recorded (`executionStarted`, `settled`, `verified` — contract `executed ⊇ settled ⊇ verified` enforced at record time). Unchanged increments `unchangedStreak` (prompt note ≥2; abort at configured streak). **[FACT]**

**9. Model feedback loop** — `StepRecord` (action, result, screen note, relevance from `TaskStateTracker`, retry linkage, latencies, raw output) is appended to verbatim history (bounded; older `read_file` payloads collapse to 80 chars; oldest steps compact into a summary line) and pushed to the UI snapshot; audit rows are flushed by `AgentRuntime` after the loop (plus a `(run finished)` row with outcome + metrics summary). **[FACT]**

**10. Run end & aftercare** — `finish(outcome)` maps to `RunStatus` (P6 stage contract); `AgentService.onRunFinished` (exactly once — `terminalHandled` flag): persist status, update notification, Autopilot decision (`Autopilot.relaunchDelayMs`: Failed <20 s → 30 s else 3 s; notices to chat for idle runs), sticky-restart/resume via `RunStateStore`, wakelock refresh; `TaskAuthorizationTracker.revoke()` in `finally`; approvals cancelled on stop. **[FACT]**

---

## 4. Product Capabilities

### 4.1 What makes CRADEL not a conventional chatbot **[FACT — README + code]**

- **Central philosophy:** *"Nothing the model proposes reaches the device without passing `PolicyEngine` first. The rules live in code, never in the prompt."* The prompt explicitly tells the model it is untrusted regarding permissions (`PromptBuilder` header: prompt wording is never treated as a security boundary; `UntrustedContent.scan` flags injection-like screen text per step).
- **Interaction model:** a *cockpit*, not a chat window — one thread for conversation, task notices, clarifications, and the live run; voice in/out; a persistent floating orb + STOP that work above other apps.
- **Autonomy boundaries:** per-run task authorization (the user's own words), step/runtime budgets, loop detection, deny-by-default approvals with timeout, confirm-off mode that still hard-denies unrecoverable classes, trust mode that *records* rather than removes the ledger, STOP that revokes authorization before cancellation lands.
- **OS relationship:** the app is *explicitly* a controller of its own device — but only through one audited choke point, and only while the user has an active task (or the opted-in Autopilot survey).
- **Value:** on a sideloaded Android phone, a small local or cheap hosted model can genuinely operate the UI (open apps, fill forms, navigate settings) with a human in the loop — something no iOS app can offer at parity (§7).

### 4.2 Verified capabilities (evidence-backed) vs. planned/incomplete

| Capability | Status | Evidence |
|---|---|---|
| Text-only observation (accessibility tree) | ✅ shipped | `UiTreeBuilder`/`UiTreeFormatter`, `ObservationStrategy.TEXT_ONLY` default |
| Vision observation (screenshot + set-of-marks + consent gate) | ✅ shipped | `ScreenshotCapturer`, `VisionGate`, `SetOfMarks` |
| Agent loop w/ retries, verification, loop guard, budgets | ✅ shipped | `AgentLoop`, `LoopGuardTest`, `PromptBenchmarkTest` |
| Full action vocabulary (15 actions incl. read-only file inspection) | ✅ shipped | `actions/Action.kt` |
| Policy engine: tiers, denylist, password/secure floors, send/destructive grounding | ✅ shipped | `PolicyEngine.kt` (714 lines), `PolicyEngineTest` (45) + `PolicyAuditRegressionTest` (29) |
| Approvals: dialog + heads-up notification, fingerprint ledger, default-deny timeout | ✅ shipped | `ApprovalBroker`, `ApprovalLedgerTest` (14) |
| STOP everywhere (overlay, notification, run screen; pre/post-exec checks) | ✅ shipped | `StopStore`, manifest, README safety table |
| Chat/task routing incl. deterministic `task:` prefix | ✅ shipped | `ConversationIntent.kt`, `ChatRoutingTest` |
| Local model via Termux llama.cpp + local-only switch | ✅ shipped | `TermuxGuide`, `EndpointPolicy`, `network_security_config` |
| Multi-provider registry (OpenAI-compat + Gemini, per-provider screenshot consent) | ✅ shipped | `ProviderRegistry`, `GeminiBackend`, PR #22 fixes |
| Autopilot idle survey + trust mode + preemption | ✅ shipped (PR #21) | `Autopilot.kt`, `AutopilotTest`, `AutopilotTrustTest` |
| Audit JSONL + viewer + export; coverage/benchmark CI gates | ✅ shipped | `AuditLog.kt`, `build.yml`, `ci/` outputs |
| On-device inference (bundled model) | ❌ stub | README; `BackendKind.ON_DEVICE` |
| Native tool-calls rung | ⚠️ experiment, default OFF | `AppSettings.toolCallsExperiment` |
| Shizuku shell actions | ⚠️ degraded (transport often unavailable on 13.x) | `ShizukuSupport.kt` |

---

## 5. Platform Dependency Matrix

Classification key: **A** = platform-independent (reuse nearly as-is) · **B** = platform-adaptable (same function, different implementation) · **C** = Android-exclusive (cannot be reproduced on iOS) · **D** = requires further investigation (feasibility depends on iOS version/entitlement/policy).

| # | Capability (as implemented on Android) | Class | iOS reality / notes |
|---|---|---|---|
| 1 | Agent loop control flow (observe→reason→act→verify, retries, loop guard, budgets, cancellation) | **A** | Already zero Android imports (`AgentLoop.kt`). Port or share (§8). |
| 2 | Prompt contract (system prompt, `<<<SCREEN_DATA>>>`, history compaction, corrections) | **A** | Pure strings; model-agnostic. Share as spec + test vectors. |
| 3 | Action vocabulary + JSON parsing/validation (`Action`, `ActionParser`, grammar/schema/tools rungs) | **A** | Pure Kotlin; the *set* of executable actions shrinks on iOS (rows 10-18), but the protocol layer is reusable. |
| 4 | Policy engine logic (risk tiers, grounding, deny rules, approvals ledger, task authorization) | **A** | Pure Kotlin operating on `Observation` data. Risk classes and floors translate directly; the *actions* they gate differ. |
| 5 | LLM backends (OpenAI-compatible + Gemini wire, vision payloads, metrics, constraint rungs) | **A** | OkHttp→URLSession or keep OkHttp/KMP; same HTTP/JSON. See §9. |
| 6 | Endpoint policy (loopback/local-only classification, cleartext rules) | **A/B** | Classification logic pure; cleartext config becomes ATS exceptions (loopback still special-cased). |
| 7 | Chat cockpit, conversation persistence, routing (`task:` prefix, clarifications) | **B** | Reimplement in SwiftUI; DataStore→SwiftData/UserDefaults; routing logic port1:1. |
| 8 | Profile & memory facts (capped key=value file, summary into prompt) | **B** | Same design, `FileManager` + app container; trivial. |
| 9 | Audit log (JSONL, viewer, export, redaction posture) | **B** | Same schema (share it); Files app export via share sheet instead of FileProvider. |
| 10 | **Screen observation — UI tree of other apps** | **C** | No cross-app accessibility API on iOS (§6.1). The primary Android observation path does not exist. |
| 11 | **Touch/gesture injection, node clicks, text entry into other apps** | **C** | No public API; private event injection = Guideline 2.5.1 rejection (§7.2). |
| 12 | **Global actions (back/home/recents/lock/notifications panel)** | **C** | No `performGlobalAction` equivalent; apps can only affect their own UI. |
| 13 | **Accessibility service as always-bound control surface** | **C** | iOS accessibility APIs serve *your own* app's elements; no third-party service model (§6.1). |
| 14 | **Floating overlay above other apps (orb, STOP pill)** | **C** | No system alert window; apps render only in their own scene. (In-app floating controls only.) |
| 15 | **Foreground service hosting an endless run + Autopilot survey loop** | **C** | No FGS equivalent; background execution opportunistic/budgeted (§6.9). Runs must live in the foreground session (or iOS 26+ `BGContinuedProcessingTask`, bounded). |
| 16 | App launch / open URL in another app | **B** | `UIApplication.open` with the target's URL scheme (works without whitelist; *querying* needs `LSApplicationQueriesSchemes`, 50-entry cap). No universal scheme coverage → partial. |
| 17 | Screenshot / visual context of **other apps** | **D→B (iOS 27+)** | ScreenCaptureKit on iOS 27 streams the full display after the user selects it in the system picker + `NSScreenCaptureUsageDescription` + `screen-capture` background mode. Consent-based, user-present, no UI tree, no actuation. iOS ≤26: ReplayKit Broadcast Upload Extension (user-initiated from Control Center, 50 MB cap). |
| 18 | Password-field floor (never read/never type) | **B** | No tree to read on iOS for other apps (moot); within own app, secure fields are naturally opaque; keep as policy rule anyway. |
| 19 | Denylist / allowlist per app | **B (different mechanism)** | Cannot observe foreground app. Screen Time API (`FamilyControls`/`ManagedSettings`) can *shield* chosen apps (block launch) with opaque tokens + restricted entitlement — a blocklist, not an action filter. |
| 20 | Approvals (dialog / heads-up notification with Approve-Deny, timeout) | **B** | In-app dialog when foreground; `UNNotificationAction` buttons (up to 4) handled in background *without* foregrounding the app — good fit for approve/deny; 120 s default-deny needs a scheduled local notification or foreground-timer design (**D** on exact timeout behavior in background). |
| 21 | STOP (synchronous kill switch cancelling in-flight work) | **B** | Foreground: trivial (same architecture). Background slices: cancel on expiry handler; no in-flight *gesture* to cancel because there are no cross-app gestures. |
| 22 | Voice input | **B** | `Speech` framework (`SFSpeechRecognizer`, 1-min cap; `SpeechAnalyzer` iOS 26+ on-device long-form) or keep a tap-to-talk sheet; two prompts (mic + speech-recognition); `requiresOnDeviceRecognition` must be set explicitly for privacy claims. |
| 23 | Voice output (TTS) | **A/B** | `AVSpeechSynthesizer` — direct equivalent, on-device voices. |
| 24 | Local model (Termux llama.cpp server on loopback) | **C** (as designed) / **D** (alternatives) | No Termux. Alternatives: (a) in-app llama.cpp (SwiftPM/xcframework) — foreground inference, RAM pressure; (b) Apple `FoundationModels` (iOS 26+, ~3B, 4 096-token context, typed `Tool` protocol, Apple Intelligence devices only); (c) cloud only. See §9. |
| 25 | API-key storage | **B** | Android Keystore → iOS Keychain (same posture). |
| 26 | Shell-level settings (Shizuku `svc wifi`, `settings put`) | **C** | No Shizuku/ADB; no public API to toggle Wi-Fi/Bluetooth (`prefs:root` URLs are rejected as private API). |
| 27 | Clipboard read | **D** | iOS 16+ paste prompt on programmatic read (`Paste from Other Apps` setting); usable only as a user-initiated action, not a silent agent step. |
| 28 | Notifications as status/approval channel | **B** | `UserNotifications` — local + remote; categories with actions; content extensions. Strong equivalent. |
| 29 | Sticky process restart / run resume after kill | **B** | Persist run state (same design); relaunch only when the user opens the app or via notification action / BGTask — never silently (force-quit blocks background launch entirely). |
| 30 | Wake lock / battery exemption / OEM killers | **A (dies)** | Not applicable — iOS has no user-facing equivalent of "no restrictions" battery settings; background behavior is fixed by the OS. |
| 31 | In-app own-UI automation (drive CRADEL's own screens) | **A/B (new on iOS)** | SwiftUI accessibility tree of *your own* views is fully readable/actuable — enables a real closed loop *inside* the app. |
| 32 | In-app browser automation (WKWebView DOM) | **B (new on iOS)** | `evaluateJavaScript` gives DOM-level observe+act inside a WKWebView CRADEL hosts — the closest iOS analogue to "operate a webpage" tasks. |
| 33 | Cross-app workflows via cooperating apps | **B (new shape)** | App Intents/Shortcuts (each app exposes what it exposes); `shortcuts://run-shortcut?name=` URL automation (**D**: background run semantics need device testing); share extensions; Universal Links. |
| 34 | Widgets / Live Activities / Control Center controls / Action button | **B (new on iOS)** | `WidgetKit` + App Intents — glanceable run status and one-tap stop/start; no Android analogue needed. |

**Summary counts:** A ≈ 6, B ≈ 14, C ≈ 11, D ≈ 4 — i.e., **the intelligence core ports; the device-control layer does not.** That is the design problem the architecture in §8 must confront honestly.

---

## 6. iOS API Research

Primary sources: Apple Developer documentation (fetched directly where noted), App Store Review Guidelines (updated 2026-10-16), WWDC sessions, and Apple Developer Forums. macOS-only APIs are excluded unless explicitly flagged.

### 6.1 Accessibility APIs (the question that decides everything)

- **What they are:** `UIAccessibility` lets *your app* label its own views for VoiceOver, post layout/announcement notifications, and customize traits. There is **no API to enumerate, read, or act on another process's view hierarchy**, and no way to register a third-party system-wide accessibility service. **[FACT]**
- **Evidence:** Apple Developer Forums thread *"Third party screen reader for iOS"* (2023) asks exactly this — accessing another running app's UIAccessibility elements — and the practical answer across Apple's forums and Stack Overflow remains **no**: iOS apps are sandboxed, may only interact with themselves (or same-developer apps), and system screen-reading is a system utility Apple keeps. ([developer.apple.com/forums/thread/737069](https://developer.apple.com/forums/thread/737069), [stackoverflow.com/a/29606826](https://stackoverflow.com/questions/29606826/is-it-possible-to-write-new-accessibility-services-for-ios)) **[FACT]**
- **CRADEL usability:** none for cross-app control. Within CRADEL's own SwiftUI app, the accessibility tree of own views *is* available (element ids, values, actions) — usable as the iOS-native "node" layer for in-app automation. **[FACT]**
- **Alternative:** VoiceOver/Switch Control/AssistiveTouch are *user-driven* system features; apps cannot trigger them programmatically for other apps. **[FACT]**

### 6.2 App Intents / App Shortcuts / Siri

- **What it is:** the modern framework (iOS 16+) that exposes *your app's* actions (`AppIntent.perform()`) and content (`AppEntity` + queries) to Shortcuts, Siri, Spotlight, widgets, Control Center controls, the Action button, and Apple Intelligence. App Shortcuts = packaged intents with spoken phrases (`AppShortcutsProvider`); donations teach suggestions; `@AppIntent(.tool)` marks intents usable as Siri tools (2026+); an **App Intents extension** runs an intent in the background *without opening the app*. **[FACT]** ([Getting started with App Intents](https://developer.apple.com/documentation/appintents/getting-started-with-the-app-intents-framework), [Bringing custom actions to Siri](https://developer.apple.com/documentation/appintents/bring-custom-actions-and-content-to-siri))
- **CRADEL usability:** **high, but bounded to what CRADEL itself defines.** It is the right way to expose "Start CRADEL task", "Stop", "Ask CRADEL", "Run my profile setup" to Siri/Shortcuts/lock screen. It does **not** let CRADEL invoke *other* apps' internals except through those apps' own exposed intents (and then only what the other developer chose to expose). **[FACT]**
- **Permissions/entitlements:** none beyond normal app; background intent execution needs an App Intents extension target. **[FACT]**
- **Agentic value:** enables *cooperative* multi-app workflows (e.g., intent chain: CRADEL intent → Mail app's exposed "Send Email" schema intent) when the user builds them; the 2026 **app intent schemas** (predefined domains: mail, messaging, notes…) make Apple's models fluent in these. **[FACT]**
- **Limits:** one action per intent; system reserves some phrases; suggestions require donations; intents never grant capabilities the app itself doesn't have. **[FACT]**

### 6.3 Shortcuts app & personal automations

- **What it is:** user-authored workflows chaining actions from any app that ships Shortcuts actions; personal automations trigger on time/location/arrivals/NFC/app-open(?)/message events; iOS 26/27 support "run immediately" automations without confirmation. **[FACT]** (Shortcuts docs; Fwrd walkthrough of iOS 26/27 automation UI, Nov 2026)
- **CRADEL usability:** two directions: (1) CRADEL users build shortcuts that *start/stop CRADEL tasks* (exposed as intents — clean); (2) CRADEL's agent *invokes a user-installed shortcut* to perform an action in another app — the classic bridge. **[ASSUMPTION → D]**: running a named shortcut via the `shortcuts://run-shortcut?name=…` URL scheme is publicly documented community practice, but **whether it runs headlessly (without opening the Shortcuts app UI), how input is passed, and App Review's attitude to an app driving shortcuts repeatedly all need device testing** before being designed against. **[UNKNOWN]**
- **Limits:** shortcuts only do what their actions do — no pixel tapping; user must author each; "Shortcuts can't run without a rule… no background scripting" in the general sense. **[FACT]**

### 6.4 URL schemes & Universal Links (inter-app)

- **What they are:** custom-scheme `open(_:)` launches another app if it registered the scheme — **no whitelist needed for opening**; `canOpenURL` *querying* requires `LSApplicationQueriesSchemes` (50 schemes, privacy anti-enumeration). Universal Links need an associated domain + `apple-app-site-association`. **[FACT]** ([Apple forum: openURL not constrained by LSApplicationQueriesSchemes](https://developer.apple.com/forums/thread/732488))
- **CRADEL usability:** the iOS `open_app`/`open_url` analogue: `settings://`, `googlegmail://`, `instagram://` etc. — coverage is per-app, unknown schemes silently fail, and **no data comes back** (fire-and-forget unless the target app cooperates). **[FACT]**
- **Limits:** unauthenticated (any app can send your scheme — do not trust inbound URLs); no enumeration of installed apps (anti-fingerprinting). **[FACT]**

### 6.5 Share extensions, WidgetKit, Live Activities, Controls

- Share/Action extensions: user-initiated intake of content into CRADEL (e.g., "share a webpage → CRADEL task"). **[FACT]**
- WidgetKit (lock screen/home screen/StandBy) + App Intents: glanceable run status, quick STOP/START — the closest thing to the floating orb's *informational* role, without overlay permissions. **[FACT]**
- Live Activities (Dynamic Island): live step counter/status for an active run — good UX fit, no cross-app surface. **[FACT]**

### 6.6 Speech (input) & AVSpeechSynthesizer (output)

- `SFSpeechRecognizer`: mic→text; **two** prompts (`NSMicrophoneUsageDescription` + `NSSpeechRecognitionUsageDescription`); 1-minute session cap; 1 000 requests/device/hour; `requiresOnDeviceRecognition=true` is opt-in, not default, and supported≠installed (server fallback otherwise). **[FACT]** ([requiresOnDeviceRecognition](https://developer.apple.com/documentation/speech/sfspeechrecognitionrequest/requiresondevicerecognition))
- `SpeechAnalyzer` (iOS 26+): successor, fully on-device, long-form `SpeechTranscriber` + `DictationTranscriber` + `SpeechDetector`; no server path; not backward compatible. **[FACT]**
- `AVSpeechSynthesizer`: on-device TTS voices, direct `TextToSpeech` equivalent. **[FACT]**
- Background mic: only with the `audio` background mode and the **unhideable red status indicator** (Guideline 2.5.14 requires consent + indicator for recording). CRADEL's "tap-to-talk, never leave the mic open" orb model maps cleanly onto iOS norms. **[FACT]**

### 6.7 ReplayKit & ScreenCaptureKit (visual context)

- **ReplayKit (iOS ≤ 26 path):** `RPScreenRecorder.startCapture` = *your own app only*, foreground only; **Broadcast Upload Extension** (user starts it from Control Center / `RPSystemBroadcastPickerView`) = *whole device* including other apps, separate process, **hard 50 MB memory cap**, system-managed lifecycle, cannot capture some DRM'd app audio. Deprecated in iOS 27 in favor of ScreenCaptureKit but still functional. **[FACT]**
- **ScreenCaptureKit (iOS 27+, released 2026-09-14):** now on iPhone/iPad. App presents **`SCContentSharingPicker`** (system UI) → user chooses *entire display* or *in-app content* → `SCStream` delivers `CMSampleBuffer` frames in-process; `NSScreenCaptureUsageDescription`; background survival via the new **`screen-capture` background mode**; Apple's sample "Capturing screen content on iOS" (iOS 27.0+/Xcode 27) demonstrates full-display capture + recording. **[FACT]** (fetched: [developer.apple.com/documentation/screencapturekit/capturing-screen-content-on-ios](https://developer.apple.com/documentation/screencapturekit/capturing-screen-content-on-ios))
- **CRADEL usability:** this is the one genuine *new* observation capability: a vision model could see other apps' pixels (consent-based, user-initiated session, indicator present). **It does not restore actuation or a UI tree** — you can look, not touch. Frame processing (OCR/vision/set-of-marks-style annotation) happens in CRADEL's process; privacy posture must treat frames like CRADEL's screenshots (local-only gate equivalent). **[FACT + RECOMMENDATION]**
- **Limits:** user must pick in the system picker (can the picker selection persist? **[UNKNOWN — device test]**); capture is a *recording-shaped* API (Guideline 2.5.14 consent/indicator applies); OEM-style always-on background vision is not the intended model; memory/CPU budget for continuous frames is real. **[ASSUMPTION]**

### 6.8 Notifications & approvals

- Local + remote notifications with **action buttons** (`UNNotificationAction`, up to 4 per category); a button tap is delivered to `userNotificationCenter(_:didReceive:)` and the app is launched **in the background** (small time budget) — `options: []` handles it *without* foregrounding; `.foreground` opens the app. Text-input actions (`UNTextInputNotificationAction`) exist too. **[FACT]** ([Handling notifications and notification-related actions](https://developer.apple.com/documentation/usernotifications/handling-notifications-and-notification-related-actions))
- **CRADEL usability:** Approve/Deny from a heads-up notification is a **direct equivalent** of `ApprovalReceiver`; STOP action likewise; a scheduled local notification can implement the 120 s default-deny if no answer (**[ASSUMPTION]** — needs the run to be suspended/pausable rather than mid-gesture, which is fine since iOS has no cross-app gesture to strand). **[FACT/ASSUMPTION]**

### 6.9 Background execution

- Default: suspension shortly after backgrounding. **No** general mechanism for continuous, scheduled, or interval-guaranteed background code. Allowed shapes: **silent push** (~30 s), **`BGAppRefreshTask`** (~30 s, *opportunistic* — dasd decides, may never run; dropped on low battery/Low Power Mode/thermal), **`BGProcessingTask`** (minutes, typically idle/charging; **killed the instant the user returns**), **`BGContinuedProcessingTask`** (iOS 26+ — *user-started* foreground job allowed to continue, system progress UI, cancellable), `UIApplication` background task (short grace), background `URLSession`. Force-quitting from the app switcher **blocks background launch until the user manually reopens the app** — no documented override. **[FACT]** ([Apple Developer Forums: iOS Background Execution Limits](https://developer.apple.com/forums/thread/685525), BGTaskScheduler docs)
- Guideline **2.5.4**: background modes only for their declared purpose — declaring audio/fetch to keep an agent alive is a classic rejection. **[FACT]**
- **CRADEL usability:** an agent run can live (a) in the **foreground** while the user watches (fully viable, the RunScreen model), or (b) inside a **`BGContinuedProcessingTask`** after the user starts it and leaves (iOS 26+, bounded, visible/cancellable — the honest iOS analogue of "task keeps running"), or (c) short opportunistic bursts (unsuitable for multi-step UI tasks — and there is no UI to drive in the background anyway). **Autopilot's always-on survey loop has no iOS shape at all.** **[FACT]**

### 6.10 Screen Time API (FamilyControls / ManagedSettings / DeviceActivity)

- **What it is:** authorization (`AuthorizationCenter`, individual or child mode) → system `FamilyActivityPicker` returns **opaque tokens** (never app names/ids to your code) → `ManagedSettingsStore` raises shields that block app launches (and Safari domains) device-enforced offline; `DeviceActivityMonitor` extension wakes on schedules/thresholds (not continuous). **Restricted entitlement** (`com.apple.developer.family-controls`) required; App Store distribution requires asking Apple for it. **[FACT]** ([FamilyControls](https://developer.apple.com/documentation/familycontrols), [ManagedSettings](https://developer.apple.com/documentation/managedsettings), [WWDC21 "Meet the Screen Time API"](https://developer.apple.com/videos/play/wwdc2021/10037/))
- **CRADEL usability:** maps to *policy floors*, not execution: an iOS denylist could **shield** banking/password-manager apps (launch-blocking) rather than "refuse actions inside them" (moot — CRADEL can't act inside them anyway). Interesting for extending CRADEL's safety identity; entitlement friction is high. **[RECOMMENDATION: defer to post-MVP; class D]**

### 6.11 FoundationModels (on-device LLM) — new since iOS 26

- **What it is:** Apple's on-device model (~3 B parameters; "AFM 3 Core"; sparse ~20 B "Advanced" variant on 12 GB devices) behind `SystemLanguageModel` / `LanguageModelSession`, with typed **`Tool` protocol** (async `call(arguments:)`, `@Generable` schemas, constrained sampling) and **`instructions`** — i.e., first-class tool-calling for an agent loop, fully offline, no API key. Availability gated to Apple Intelligence hardware (A17 Pro+), user-enabled; **context window ≈ 4 096 tokens** (Apple TN3193); guardrails; ~15 languages at iOS 26. WWDC26 added AFM3 + bringing third-party LLM providers into the same Swift API. **[FACT]** ([FoundationModels](https://developer.apple.com/documentation/foundationmodels), [TN3193](https://developer.apple.com/documentation/technotes/tn3193-managing-the-on-device-foundation-model-s-context-window))
- **CRADEL usability:** a *native* local-only backend rung for iOS ("CRADEL without any server"), mirroring the Termux story with less friction — but the 4 096-token budget is far tighter than CRADEL's default 8 192 context (`AppSettings.DEFAULT_CONTEXT_WINDOW`), so the existing `TokenBudget`/profile machinery matters even more. Not a device-control capability — a model capability. **[FACT]**

### 6.12 Clipboard

- Programmatic `UIPasteboard.general` reads trigger a system paste prompt (iOS 16+; per-app "Paste from Other Apps: Ask/Allow/Deny"); user-gesture paste paths bypass the prompt. Foreground-only since iOS 9. **[FACT]** ([OWASP MASTG pasteboard note](https://mas.owasp.org/MASTG/knowledge/ios/MASVS-PLATFORM/MASTG-KNOW-0083/))
- **CRADEL usability:** only as an explicit user-initiated "paste from clipboard" step — never a silent agent observation. **[RECOMMENDATION]**

### 6.13 WKWebView (in-app browser — the hidden agentic surface)

- A WKWebView CRADEL hosts is **its own process view**: `evaluateJavaScript` can read DOM, fill forms, click elements; navigation delegates observe state. This is genuine observe→act capability — scoped to pages the user opens *inside CRADEL*. **[FACT]** (WKWebView public API)
- **Limits:** not other apps' in-app browsers; no system Safari control; payment/secure contexts (`isSecureTextEntry`-style protections, JS-disabled fields) must floor the same way password fields do on Android. **[ASSUMPTION — behavior per-site needs testing]**

---

## 7. Apple Platform Restrictions

### 7.1 The explicit question: may an ordinary third-party app inspect and control arbitrary other applications?

**No. [FACT]** — synthesizing the evidence:

| Capability CRADEL has on Android | iOS status for a third-party app |
|---|---|
| Read other apps' UI hierarchy (accessibility tree) | **Does not exist** — sandbox; no cross-app AX API; no registerable system accessibility service (§6.1, forum/ SO evidence) |
| Inject taps/swipes/typing into other apps | **No public API.** Touch synthesis requires private frameworks (`GraphicsServices` `GSSendEvent` etc.) — documented as "almost certainly rejected" for App Store; Guideline 2.5.1 enforces public-API intended use (§7.2) |
| Global back/home/recents/lock | **Does not exist** |
| Overlay controls above other apps | **Does not exist** (apps render in their own scene only) |
| Always-on background agent loop | **Does not exist** (§6.9) |
| Read other apps' screen *pixels* | **iOS 27+: yes, consent-based** via ScreenCaptureKit full-display capture (system picker + permission + indicator); iOS ≤26 via ReplayKit broadcast extension (user-initiated from Control Center). Observation only. (§6.7) |
| Launch another app | **Yes**, URL scheme (fire-and-forget), or Shortcuts/App-Intents cooperation |
| Block another app's launch | **Yes**, Screen Time API (restricted entitlement, opaque tokens) |

There is no jailbreak-free private API that is both functional and App-Store-legal for cross-app control; enterprise/MDM profiles and private-API sideloaded builds are outside this product's ethics, distribution model, and (for MDM) Apple's review posture. **[FACT/RECOMMENDATION]**

### 7.2 App Store Review Guidelines — the rules that bite

(Guidelines last updated **2026-10-16**; [official text](https://developer.apple.com/app-store/review/guidelines/)) **[FACT]**

| Guideline | Text (condensed) | Relevance to CRADEL iOS |
|---|---|---|
| **2.5.1** | Public APIs only, current OS, **frameworks used for their intended purposes** | The killer rule. Precedent: macOS auto-clicker **binary-rejected** — *"uses Accessibility to keep the mouse active, which is not the intended use of the Accessibility API"* ([Apple Developer Forums #687339](https://developer.apple.com/forums/thread/687339)); MDM/VPN repurposing similarly rejected. Any framing of CRADEL as "drives other apps" invites this. Using ScreenCaptureKit for user-initiated recording/sharing is intended-purpose; using it as an always-on agent eye is **[UNKNOWN-risk]**. |
| **2.5.2** | Apps must be self-contained; no downloaded code changing features | Rules out shipping a "skill pack" that alters behavior post-review (data-driven config OK). |
| **2.5.4** | Background modes only for declared purposes | No disguising an agent loop as audio/fetch/processing. |
| **2.5.8** | Apps that create alternate home-screen environments rejected | Rules out "CRADEL launcher" positioning. |
| **2.5.9** | Must not alter/disable standard switches or native UI behaviors; **must not block links out to other apps** | Shields via Screen Time are Apple's blessed path (self-restriction category), but generally: don't hijack navigation. |
| **2.5.14** | Explicit consent + clear visual/audible indicator when recording camera/mic/**screen**/user activity | Screen capture (ReplayKit/SCK) and voice must show indicators — CRADEL's audit-first culture aligns well. |
| **2.5.19** (new 2026-10-16) | No hidden/dormant/undocumented features; remote flags can't turn on unreviewed functionality | Every agent capability must be visible to review and described in Notes. |
| **4.2** | Minimum functionality; native value, not a web wrapper | The iOS app must do real native things (it will: intents, widgets, on-device speech, capture). |
| **5.1.x** | Permission purpose strings must be specific | Mic/speech/screen/photo-library strings need CRADEL-specific wording. |

**Distribution realities:** App Store review is the only mass channel; alternatives (TestFlight for testing, ad-hoc/IPA via Apple Developer account for sideloading, EU alternative marketplaces under changing rules **[UNKNOWN — verify at implementation time]**) don't exist in the Play-sideload shape CRADEL Android users know. **[FACT/UNKNOWN]**

### 7.3 Privacy & permission surfaces CRADEL iOS must declare **[FACT]**

`NSMicrophoneUsageDescription`, `NSSpeechRecognitionUsageDescription`, `NSScreenCaptureUsageDescription` (SCK), photo-library add (if recording to Photos), notifications authorization, optional Contacts/Calendar (only if profile-memory parity is desired — counts-only posture ports), Keychain sharing if extensions share keys, App Groups if widget/extension share state, Background Modes: `audio` (only if background mic genuinely needed — prefer not), `screen-capture` (only if background full-display capture is genuinely needed), `processing`/`fetch` (only for honest uses), Push (only if server-driven wake is ever added — CRADEL has no server today; silent push would require one → conflicts with "no server" identity **[RECOMMENDATION: no push in v1]**).

---

## 8. Proposed Cross-Platform Architecture

### 8.1 Verdict on the proposed CRADEL CORE / SHARED PROTOCOL / ADAPTERS design

**The proposed architecture fits the existing repository better than most ports get — because this repo was already built that way in all but name. [FACT]**

The instruction's four layers map onto what exists today:

| Proposed layer | Already exists in repo? | Evidence |
|---|---|---|
| **CRADEL CORE** (reasoning, planning, model integration, memory, context, tool selection, orchestration) | **Yes, as pure Kotlin:** `AgentLoop`, `PromptBuilder`, `TaskState`, `LoopGuard`, `TokenBudget`, `PerfStats`, `ActionParser`, `ConversationIntent/ChatRouter`, `ProfileStore` render logic, `llm/*` backends, `policy/*` | Zero `android.*` imports; README states this explicitly as the testability trick; `:core:geometry` proves the multi-module pattern is already in use |
| **SHARED AGENT PROTOCOL** (tool defs, structured I/O, permission requirements, execution states, errors, approvals) | **Yes, implicit:** the JSON action schema in `PromptBuilder.systemPrompt()`, `Action` sealed hierarchy, `ActionDecision`/`ScreenDecision`, `RunOutcome/RunStatus`, `PolicyExplanation`, audit `Entry` schema | Not yet extracted as a *cross-language artifact*, but every piece is already a stable, tested contract (see §11) |
| **ANDROID ADAPTER** | **Yes:** `AgentRuntime` + `PhoneAgentAccessibilityService` + `ActionExecutor` + `GestureController` + `observation/` + `GuardedActionRunner` + `AgentService` + orb/overlay | Exactly the Android-specific half |
| **iOS ADAPTER** | **No — must be designed** (§8.3) | — |

**Where the proposed architecture needs adjustment (not forcing it):**

1. **"One intelligence system" should mean *one contract + one behavior*, not necessarily one binary.** Sharing the *pure Kotlin core* into iOS is possible via Kotlin Multiplatform, but the iOS adapter is inherently Swift/SwiftUI (system frameworks, App Intents, SCK, widgets), and KMP's Objective-C/Swift interop for coroutines/flows/`suspend` adds toolchain cost that this repo (Gradle-only, phone-built CI) has never carried. **[RECOMMENDATION: contract-first sharing (specs + test vectors) for v1; run a time-boxed KMP spike as a separate decision — see milestone M0/M1.]**
2. **The shared protocol must gain an explicit *capability negotiation* field.** On Android the action set is fixed; on iOS the executable action set is a subset *plus new iOS-native actions* (§8.3). The protocol should carry `capabilities: ["tap_node", …]` / platform adapters so the same CORE can prompt correctly per platform without ifdefs leaking into the loop. **[RECOMMENDATION]**
3. **Policy stays shared, but its *grounds* differ.** `PolicyEngine` grades actions against an `Observation`; iOS observations are own-app/WKWebView/SCK-frame-derived, so the engine's inputs shrink, not its rules. Keep floors (deny-by-default approvals, task authorization, STOP, audit) byte-compatible. **[RECOMMENDATION]**

### 8.2 Target architecture

```
                     ┌──────────────────────────────────────────────────────────┐
                     │              SHARED AGENT PROTOCOL (artifacts)           │
                     │  action-schema.json · policy-vocabulary.json ·           │
                     │  prompt-contract.md · audit-schema.json ·                │
                     │  golden-conversation fixtures (JSON test vectors)        │
                     └───────────────┬──────────────────────────┬───────────────┘
                                     │ consumed by              │ consumed by
                                     ▼                          ▼
        ┌────────────────────────────────────────┐   ┌────────────────────────────────────┐
        │  CRADEL CORE (Kotlin — Android today)  │   │  CRADEL CORE-iOS (Swift, v1)       │
        │  AgentLoop · PromptBuilder · Action-   │   │  AgentLoop port · Prompt contract  │
        │  Parser · PolicyEngine · ApprovalLedger│   │  · Action model · Policy port ·    │
        │  LoopGuard · TokenBudget · ChatRouter  │   │  ApprovalLedger port · ChatRouter  │
        │  LlmBackend(OpenAI-compat + Gemini)    │   │  LlmBackend(same wire contracts)   │
        └────────────────┬───────────────────────┘   └───────────┬────────────────────────┘
                         │ implements                              │ implements
                         ▼                                         ▼
        ┌────────────────────────────────────┐      ┌─────────────────────────────────────────┐
        │        ANDROID ADAPTER (existing)  │      │           iOS ADAPTER (new)            │
        │ AccessibilityService · gestures ·  │      │ Own-app SwiftUI AX actuator ·          │
        │ tree builder · screenshot · FGS ·  │      │ WKWebView DOM actuator ·               │
        │ overlay/orb · Shizuku · approvals  │      │ URL-open (other apps) ·                │
        │ notification · audit export        │      │ Shortcuts/App-Intents runner ·         │
        │                                   │      │ SCK/ReplayKit observation (iOS 27+) ·   │
        │                                   │      │ notification approvals · widgets ·      │
        │                                   │      │ audit (same JSONL schema)               │
        └────────────────────────────────────┘      └─────────────────────────────────────────┘
```

**Execution-host difference (deliberate, not hidden):** Android hosts the loop in an FGS with an always-bound control surface; iOS hosts it in the **foreground app session** (user-visible RunScreen — matches Guideline 2.5.19 visibility), optionally continued via `BGContinuedProcessingTask` (iOS 26+) when the user leaves *while a run is active*. The loop's `stopRequested()`/timeout semantics port unchanged. **[RECOMMENDATION]**

### 8.3 iOS Adapter — what an "action" can be on iOS

The shared `Action` vocabulary splits as follows (proposal):

| Shared action | iOS adapter behavior | Class |
|---|---|---|
| `done` / `fail` / `ask_user` / `wait` / `request_screenshot` | Identical (pure control flow) | A |
| `open_url` | `UIApplication.open` (http(s) + registered schemes) | B |
| `open_app` | Best-effort URL scheme map + Shortcuts fallback; **no installed-app enumeration** (50-scheme query cap) | B |
| `tap` / `tap_node` / `swipe` / `scroll` / `type_text` | **Own-app only:** resolve against CRADEL's own SwiftUI accessibility elements (ids from own tree); in WKWebView: DOM `element.click()` / `dispatchEvent` / `value=+input event` via `evaluateJavaScript` | B (scoped) |
| `press back` etc. | Own navigation stack only (`dismiss`/`router pop`); no system globals | B (scoped) |
| `read_file` | App container + `Files`/`UIDocumentPicker`-granted security-scoped URLs (mirror SAF posture) | B |
| **NEW** `run_shortcut {name, input}` | User-installed shortcut invocation (**D**: headless semantics to verify) | B/D |
| **NEW** `observe_screen {}` | Request SCK/ReplayKit frame → vision/OCR annotation → feeds next observation (consent-gated like `VisionGate`) | D (iOS 27+) |
| **NEW** `own_ui_*` fine-grained helpers | Optional sugar over accessibility actions in own app | B |

The **model-facing prompt** stays one JSON-action contract; the ACTIONS list is generated per-platform capability set (protocol capability negotiation, §8.1.2). **[RECOMMENDATION]**

### 8.4 Policy mapping on iOS

- Keep: task authorization scope, approval ledger + fingerprints (fingerprint = action + *observation id* — on iOS observation id = own-screen hash or SCK frame hash), 120 s default-deny, STOP, deny-by-default for unrecoverable risk classes, audit-everything.
- Replace: denylist→Screen Time shields (post-MVP, entitlement), password-floor→own-app secure fields + WKWebView sensitive-field detection, FLAG_SECURE→capture-refusal equivalents in SCK error handling, send-grounding→applies only where CRADEL can actually send (own compose UI / cooperating intents).
- **The trust-mode/autopilot concept does not port** (no unattended execution surface) — do not simulate it. **[RECOMMENDATION]**

---

## 9. Backend Reusability Assessment

### 9.1 What stays unchanged **[FACT]**

| Component | Why reusable |
|---|---|
| HTTP wire contracts (OpenAI-compatible `/chat/completions` incl. vision `image_url`, Gemini `:generateContent`) | Pure HTTP/JSON — URLSession (or OkHttp via KMP) speaks them identically |
| Constraint rungs: `prompt_only` / `json_schema` / `grammar` / `tools[]` request shapes | Server-side features; identical bytes on the wire (`OpenAiCompatBackend` logic ports mechanically) |
| Provider registry semantics (profiles, per-provider screenshot consent, protocol-by-URL) | Data model + rules; storage moves to UserDefaults/JSON files |
| `EndpointClassifier`/local-only policy | Pure parsing already (`EndpointPolicy.kt`) |
| Error taxonomy (`LlmFailure.Unreachable/Http/Malformed/PolicyBlocked`) + `parseErrorMessage` | Pure |
| Metrics/throughput EMA, TTFB, usage accounting | Pure bookkeeping |
| Chat ↔ task routing rules (`ConversationIntent` parser incl. `task:` prefix) | Pure; golden tests portable |
| Audit JSONL schema (append-only, redaction posture) | Share the schema; same fields |

### 9.2 What needs modification **[FACT/RECOMMENDATION]**

| Item | Change |
|---|---|
| HTTP client | OkHttp → `URLSession` (Swift) **or** share OkHttp if KMP; TLS/cleartext: ATS exceptions for `127.0.0.1` only (mirror `network_security_config`) |
| API key storage | Android Keystore → iOS Keychain (kSecClass, accessibility `whenUnlocked`) |
| Vision payload builder | Same base64 JPEG pipeline; source frames differ (own view snapshot / WKWebView snapshot / SCK frames) |
| Model profiles/budgets | Add an iOS profile for FoundationModels (4 096 ctx — TN3193) alongside hosted/local |
| Throughput tracker UI | Port as-is (pure) |

### 9.3 Local-model story on iOS **[FACT + RECOMMENDATION]**

No Termux → three rungs, in order of pragmatism:

1. **Cloud/BYO (v1 default):** identical to Android's hosted path — zero new risk.
2. **FoundationModels (v1.5, iOS 26+/Apple Intelligence):** keyless, offline, typed `Tool` protocol maps beautifully onto `Action`; hard context limit forces the existing `TokenBudget` discipline; guardrails are Apple's (surface errors honestly, like `LlmFailure`).
3. **In-app llama.cpp (v2, optional):** feasible via SwiftPM/xcframework builds of `llama.cpp` (repo: [github.com/ggml-org/llama.cpp](https://github.com/ggml-org/llama.cpp)); foreground inference + RAM + thermal + Guideline 2.4.2 (battery/heat) make this a *settings-gated* feature mirroring "local-only", not a default. Model distribution = bundled or on-demand download (2.5.2: data, not code — a `.gguf` weights file is data **[ASSUMPTION: acceptable, but review-note it]**).

### 9.4 Session continuity & device context **[FACT]**

The backend is stateless per request (full system+user each call, history windowed client-side) — nothing server-side to migrate. Device context (profile facts, observation fields) rides in prompts the same way. No CRADEL server exists, so there is no shared-session problem *or* benefit. **[FACT]**

---

## 10. iOS Implementation Roadmap

**MVP definition [RECOMMENDATION]:** *"CRADEL on iOS = chat cockpit + BYO/cloud model + policy/approval/audit core + an agent loop that can act inside CRADEL, inside an in-app browser, launch other apps by scheme, and run user-installed Shortcuts — with STOP, approvals, and local-only switch intact."* **Not in MVP:** cross-app control (impossible), Autopilot (impossible), ScreenCaptureKit observation (post-MVP spike), Shizuku-equivalents (n/a), App Store submission (decision gate before M9).

| # | Milestone | Objective | Required components | Dependencies | Expected changes | Technical risks | Testing | Definition of done |
|---|---|---|---|---|---|---|---|---|
| **M0** | Decisions & spikes (1–2 w) | Lock scope: distribution channel (App Store vs sideload/TestFlight-only), min iOS (recommend **iOS 17+**, SCK features behind iOS 27 checks), KMP vs Swift-port choice; device spikes: (a) SCK full-display capture UX, (b) `shortcuts://run-shortcut` headless behavior, (c) notification-action background budget for approvals | 2–3 physical devices (iOS 26 & 27), Apple Developer account | None | Nothing in repo yet; spike notes only | Wrong min-iOS; SCK consent model unsuitable; shortcut invocation opens UI | Manual spike checklist, recorded | Written spike report answering the three **[UNKNOWN]**s; scope sign-off |
| **M1** | Protocol extraction (1 w) | Freeze the cross-platform contract **without touching app behavior**: `action-schema.json`, `policy-vocabulary.json`, `prompt-contract.md`, `audit-schema.json`, golden fixtures from existing tests (Android CI stays green) | Existing pure modules | None | **New** `shared/contract/` files + tests that assert current code matches them; zero behavior change (**[RECOMMENDATION]**: single docs+test PR, `[skip ci]`-safe) | Fixture drift | `./gradlew testDebugUnitTest` green; contract tests added | Contract files merged; Android unchanged |
| **M2** | iOS foundation (2–3 w) | Xcode project `ios/` (SwiftUI, iOS 17+), app shell mirroring tabs (Chat/Run/Setup/Settings/Logs), Keychain, provider settings, local-only switch, JSONL audit + export, CI job on `macos-*` runner building `xcodebuild build` + XCTest | M1 contract; macOS GitHub runner | Apple account for signing (device tests) | **New** `ios/` tree (§11); Android untouched | CI cost/time; simulator-only gaps | Unit tests for codecs/audit/endpoint policy ports; snapshot tests optional | Green macOS CI artifact (simulator .app) |
| **M3** | Backend + chat (2 w) | Swift `LlmBackend` (OpenAI-compat + Gemini), constraint rungs subset (prompt + json_schema + tools), vision payload path, `ConversationIntent` port, AssistantScreen-equivalent with TTS (AVSpeechSynthesizer) + Speech input | M2 | None | iOS backend + chat UI | Wire-compat drift (mitigate: shared golden fixtures) | Contract tests vs recorded fixtures; mock-server tests | Chat works end-to-end against real Groq/OpenRouter + local llama server from a Mac |
| **M4** | Agent core port (2–3 w) | Swift `AgentLoop` + `PromptBuilder` + `ActionParser` + `LoopGuard` + `TokenBudget` + `PolicyEngine` + `ApprovalLedger` + `RunStateStore`, driven by M1 fixtures; **no device adapter yet** — fake observer/runner | M1+M3 | None | iOS core module | Divergent behavior (mitigate: port tests 1:1, same vectors) | Ported suites: AgentLoopTest, PolicyEngineTest, PromptBuilderTest, LoopGuardTest… ≥ parity count | Same fixtures produce same decisions as Kotlin core |
| **M5** | Native tool integration (3–4 w) | iOS adapter v1: own-app SwiftUI actuator (tap/type/scroll within CRADEL), WKWebView agent surface (DOM actuator + own-page observation), `open_url`/`open_app`, `read_file` (app container + document picker), own-nav `press` | M4 | M0 spike (c) if Shortcuts included | iOS adapter package + RunScreen | DOM/XPath fragility; own-UI a11y ids unstable across versions | Per-action integration tests on simulator + device | A demo task ("fill this form in the in-app browser and submit") completes under policy |
| **M6** | Voice + approvals + STOP (1–2 w) | Speech input (SFSpeechRecognizer/SpeechAnalyzer), TTS out, in-app approval dialog + notification-action Approve/Deny (background-handled), 120 s default-deny, STOP surfaces (in-app + notification + widget) | M5 | Notification permission flow | Voice/approval/STOP modules | Background approval budget timing (**[UNKNOWN]** until M0(c)) | ApprovalLedger parity tests; timeout tests; UI tests | Approvals default-deny on timeout in all states tested |
| **M7** | Shortcuts & intents bridge (2 w) | App Intents ("Start/Stop CRADEL task"), App Shortcuts phrases, `run_shortcut` action (per M0 findings), widget (status+STOP) | M5 | M0 spike (b) | Intents extension, widget target | Headless-run limitation kills or shapes the feature | Shortcut round-trip device tests | A user-authored shortcut runs from a CRADEL task with audited result |
| **M8** | Visual context spike → feature (2–3 w, gated) | SCK full-display observation mode: consent gate (mirror `VisionGate`), frame→downscale→vision prompt, set-of-marks equivalent on frames, honest "observe-only" UX; fallback ReplayKit BUE for iOS ≤26 **or** ship iOS-27-only feature | M0 spike (a) | iOS 27 device, NSScreenCaptureUsageDescription | `observation_sck` module | Review risk (2.5.1/2.5.14 framing); battery/heat; picker persistence unknown | Consent-path tests; frame pipeline unit tests; review-memo dry run | User can say "look at this screen and tell me what to tap" → advice + no actuation claims |
| **M9** | Testing, reliability, distribution (2–3 w) | Full parity test pass, failure-injection (endpoint down, timeout, malformed replies), audit completeness review, privacy nutrition labels, App Review notes draft, TestFlight build, (optional) App Store submission | M2–M8 | Distribution decision | Polish, docs, metadata | Rejection cycle time; guideline drift | Release checklist; on-device matrix (iOS 17/20/26/27) | TestFlight build green; submission-ready OR sideload IPA delivered with honest capability sheet |

**Total to MVP (M0–M7):** ≈ 13–18 engineer-weeks for one senior iOS engineer familiar with the domain (parallelizable: core port ↔ adapter once M1 lands). **[RECOMMENDATION — order-of-magnitude, not a commitment.]**

**Explicit MVP vs full-CRADEL delta:** MVP = "assistant that operates *permitted surfaces* with the same safety soul"; full CRADEL = includes Autopilot + arbitrary-app driving + overlay STOP — **the last three are not achievable on iOS at any effort level** (§15).


---

## 11. Repository Change Plan

**Discovery-phase constraint honored: no files were created or modified for this plan except this report. [FACT]**

### 11.1 Files that can be shared (contract-level, v1)

| Artifact | Source of truth today | How shared |
|---|---|---|
| `action-schema.json` | `PromptBuilder.systemPrompt()` ACTIONS block + `ActionParser` validation | Extracted spec; **both** platforms test against it (Kotlin test asserts parser ≡ schema) |
| `policy-vocabulary.json` | `PolicyModels.RiskClass`, rule ids (`app.denylist`, `auth.password-field`, `send.recipient-required`…), decision labels | Extracted spec; audit consumers depend on stable labels |
| `prompt-contract.md` + fixtures | `PromptBuilder` output shapes (delimiters, history lines, corrections) | Golden input/output JSON vectors (from `PromptBuilderTest` / `PromptBenchmarkTest`) |
| `audit-schema.json` | `AuditLog.Entry` (~40 fields) | Versioned JSON schema; Android test already serializes — iOS must match |
| `run-taxonomy.json` | `RunOutcome`/`RunStatus` + `RunStatusTaxonomyTest` pins | Enum + transition table |
| `routing-fixtures.json` | `ConversationIntentParserTest` (16 cases) | Same messages → same route on both platforms |
| Endpoint classification vectors | `EndpointPolicyTest` (10) | URL → (loopback/private/cleartext/valid) table |

### 11.2 Files that require modification

**None in v1, by design. [RECOMMENDATION]** The Android app must not be refactored to make room for iOS. Optional *later* (separate PRs, each green-first): none strictly required — the pure modules already sit behind the right seams.

### 11.3 New iOS files and directories (proposed tree)

```
ios/                                  # new top-level (keeps PhoneAgent/ Android-pure)
├─ CRADEL.xcodeproj / Package.swift   # workspace decision in M0 (app + local packages)
├─ CRADELApp/                         # SwiftUI app target
│  ├─ App/            CRADELApp, AppShell (tabs), DI container (manual, mirroring PhoneAgentApp)
│  ├─ Chat/           AssistantView, ChatRouter port, voice (Speech/AVSpeechSynthesizer)
│  ├─ Run/            RunView (live steps), ApprovalView, StopControls
│  ├─ Setup/          permission gates (notifications, speech, screen capture), onboarding
│  ├─ Settings/       providers, local-only, policy toggles, profile & memory, logs viewer
│  └─ Resources/      Assets, Info.plist (purpose strings), privacy manifest (PrivacyInfo.xcprivacy)
├─ CRADELCore/                          # Swift package: the ported pure core
│  ├─ Loop/           AgentLoop, LoopGuard, TokenBudget, TaskState, RunModels
│  ├─ Prompt/         PromptBuilder (contract-driven)
│  ├─ Actions/        Action enum, ActionParser, capability sets
│  ├─ Policy/         PolicyEngine, ApprovalLedger, TaskAuthorization, UntrustedContent
│  ├─ LLM/            LlmBackend protocol, OpenAICompatClient, GeminiClient, EndpointPolicy
│  └─ Data/           ProviderStore, ConversationStore, ProfileFacts, AuditLog (JSONL)
├─ CRADELAdapter/                       # Swift package: iOS device surfaces
│  ├─ OwnUI/          SwiftUI accessibility actuator (tap/type/scroll in own app)
│  ├─ Web/            WKWebView agent surface (DOM actuator + page observation)
│  ├─ Launch/         URL-scheme open_app/open_url
│  ├─ Shortcuts/      run_shortcut bridge + App Intents definitions
│  ├─ Capture/        SCK/ReplayKit observation (M8), consent gate
│  └─ Notify/         approval/STOP notification categories + handlers
├─ CRADELWidget/                        # WidgetKit status + STOP (M7)
├─ CRADELIntents/                       # App Intents extension (M7)
└─ CRADELTests/                         # XCTest suites (port of JVM suites via fixtures)
```

`shared/contract/` (new, repo root or `PhoneAgent/shared/contract/`): the §11.1 artifacts + a README stating the change process (Android CI asserts conformance).

### 11.4 Backend changes

**None. [FACT]** The server side (user-provided endpoints) is untouched. No CRADEL-hosted backend exists or should be added for iOS v1 (silent-push ideas deferred; §7.3).

### 11.5 Build configuration

- **Android:** unchanged (`build.yml` gates stay authoritative for the Kotlin side; optionally add a `contract-conformance` step to the existing workflow rather than a new one).
- **iOS:** new `.github/workflows/ios.yml` on `macos-14/15/26` runners: `xcodebuild build-for-testing test -scheme CRADEL -destination 'platform=iOS Simulator,…'`; artifact = simulator .app for CI, `.ipa` only with signing secrets (**[UNKNOWN]**: signing strategy — ad-hoc vs App Store — decided in M0; note **producing any IPA requires macOS + Xcode + an Apple Developer account**, which this research environment does not have).
- **No local-JVM problem on iOS side:** Swift tests run in CI the same way Android tests do today.

### 11.6 Testing infrastructure

- **Shared:** `shared/contract/fixtures/**` consumed by *both* `app/src/test` (Kotlin) and `CRADELTests` (XCTest) — one corpus, two engines, divergence fails CI on either side. **[RECOMMENDATION]**
- Port order for Kotlin suites: `ActionParserTest` (38+19) → `PromptBuilderTest` (19) → `PolicyEngineTest` (45) → `PolicyAuditRegressionTest` (29) → `AgentLoopTest` (43) → `EndpointPolicyTest` → `ConversationIntentParserTest` → `ApprovalLedgerTest` → `GuardedActionRunnerTest` → `LoopGuardTest`/`TokenBudgetTest`/`TaskStateTest`. These are the behavior-bearing suites; UI has no emulator-equivalent requirement on Android today and shouldn't gain one on iOS (device smoke tests only).

---

## 12. Technical Risks

| # | Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|---|
| R1 | **Positioning/App Review**: app perceived as cross-app automation → 2.5.1/2.5.9 rejection | Medium-High if marketed like Android; Low if framed as own-surface assistant | High (channel blocked) | Position +Notes for Review around *own app, WKWebView, Shortcuts cooperation, user-initiated capture*; ship the safety whitepaper (policy/audit/STOP) as review notes; pre-submission consultation (**[UNKNOWN]** cost/time); TestFlight-first |
| R2 | **SCK observation misuse concerns** (2.5.14/2.5.1 framing) or picker/session model not matching agent needs | Medium | Medium (M8 feature shrinks or dies) | M0 spike gates M8; design capture as *user-initiated sessions* with visible indicator + audit, never silent |
| R3 | **`run_shortcut` not headless / brittle** | Medium | Medium (M7 shrinks) | M0 spike; fallback = "open Shortcuts app for the user" degraded mode; or drop feature |
| R4 | **Core port divergence** (Swift loop ≠ Kotlin loop) | Medium | High (safety behavior drift) | Contract fixtures as CI law; port tests 1:1; keep `PolicyEngine` rules table-driven from `policy-vocabulary.json` |
| R5 | **Background approval timing** (120 s default-deny in background slices) | Medium | Medium | Design approvals to occur while foreground or via notification action with explicit deny-on-expiry scheduled local notification; test in M0(c)/M6 |
| R6 | **FoundationModels context (4 096) / availability fragmentation** (A17 Pro+, locale, Apple Intelligence off) | High (for that rung) | Low (cloud path unaffected) | Treat as optional rung; runtime availability checks; profile budgets per rung (existing `ModelProfiles` pattern) |
| R7 | **WKWebView site breakage / secure fields** | High (web is messy) | Medium | Sensitive-field detection floor; honest `fail` outcomes; scoped MVP claims |
| R8 | **Distribution reality**: no sideload-equivalent for general users; EU rules in flux | High | High (reach) | Decide in M0; TestFlight covers beta; document IPA build steps for developer-account holders |
| R9 | **Scope creep toward "parity"** (stakeholder expectation vs §15) | Medium | High | This document is the contract: publish the preserved/approximated/impossible table; refuse Autopilot-style asks on iOS |
| R10 | **Dual-maintenance cost** (two cores after contract extraction) | High long-term | Medium | Keep contract fixtures mandatory; consider KMP re-evaluation only after MVP proves the product (M0 defers, not decides forever) |
| R11 | **Privacy nutrition / purpose-string drift** (speech, capture, contacts counts) | Low | Medium | Checklist in M9; reuse Android's consent-one-at-a-time posture |
| R12 | **Guideline churn** (2.5.19-style updates; SDK sunset rules: uploads need Xcode 26+/iOS 26 SDK now, iOS 27 SDK from April 2027) | Medium | Low-Medium | Pin toolchain in CI; re-read guidelines at M9 |

---

## 13. Testing Strategy

**Baseline today (Android) [FACT]:** 615 JVM tests / 60 suites on every push; JaCoCo ≥80% enforced on parser/policy/loop/backend; prompt + image benchmarks gated to frozen baselines; APK artifact; emulator workflow exists but the main suite needs no device.

**iOS strategy [RECOMMENDATION]:**

1. **Contract conformance (both platforms, CI-blocking):** every fixture in `shared/contract/` must pass in Kotlin *and* Swift. Divergence = red build on both sides.
2. **Unit (XCTest, simulator):** port of behavior-bearing suites (§11.6 order); pure-Swift core runs without app host (mirroring the "no android.* imports" trick).
3. **Adapter tests:** own-UI actuator via XCUITest; WKWebView actuator against local HTML fixtures (no network flakiness); URL-open with registered test scheme; notification-action handlers via `UNUserNotificationCenter` test hooks.
4. **Integration (device, per-milestone):** approval timeout on real background/notification paths; speech permission flows; SCK consent matrix (allow/deny/revoked mid-session) on iOS 27 hardware; Shortcuts round-trip.
5. **Failure injection:** endpoint down/refused/malformed/truncated replies — reuse `LlmFailure` mapping tests verbatim.
6. **Audit completeness:** after every integration run, assert JSONL schema conformance + required fields (decision, risk, approval, provider, consent).
7. **Review dry-run:** before M9, internal pass against §7.2 table with screenshots/notes for each capability — treat compliance as a test suite.
8. **Non-goals:** no claim of automated cross-app E2E (there is nothing to drive); no emulator-only pass as release evidence (Apple's own SCK sample notes simulator limitations).

---

## 14. Development Complexity

| Workstream | Size | Notes |
|---|---|---|
| Contract extraction (M1) | S (≈1 wk) | Mechanical; highest leverage hour-for-hour |
| iOS shell + data + CI (M2) | M (2–3 wk) | Standard SwiftUI; no exotic APIs |
| Backend + chat + voice (M3, M6-partial) | M (2–3 wk) | Wire parity proven by fixtures; Speech has permission UX work |
| Core port (M4) | M–L (2–3 wk) | The largest *pure* chunk; mitigated by 1:1 test ports |
| Adapter (M5) | M–L (3–4 wk) | Own-UI + WKWebView are the inventive parts |
| Approvals/STOP/notifications (M6) | S–M (1–2 wk) | Direct mappings; background timing is the unknown |
| Intents/widget/Shortcuts (M7) | M (2 wk) | Mostly platform plumbing |
| SCK observation (M8) | M (2–3 wk), **gated** | New-OS APIs, consent design, review framing |
| Hardening + distribution (M9) | M (2–3 wk) | Review preparation is the hidden cost |

**Single senior engineer: ~4–5 months to TestFlight-ready MVP with spikes front-loaded. Two engineers (core ↔ adapter) compress to ~3 months. [RECOMMENDATION — rough.]**

Complexity hotspots, honestly ranked: (1) keeping the ported policy/loop behavior *identical* (R4), (2) App Review framing (R1), (3) the WKWebView observation/actuation quality bar (R7), (4) toolchain/CI signing logistics (§11.5). The *absence* of background-execution and overlay engineering — Android's hardest ongoing pain (OEM killers, battery exemptions, wakelocks, realme autostart) — is a genuine complexity *reduction* on iOS. **[FACT — those files exist only on Android.]**

---

## 15. Final Feasibility Verdict

### 15.1 Capability-by-capability honesty table

| Android capability | iOS outcome | Class |
|---|---|---|
| Chat cockpit, routing, voice in/out, TTS | **Preserved** (SwiftUI + Speech/AVFoundation) | ✅ Preserved |
| BYO model backends (OpenAI-compat + Gemini), vision payloads, constraint rungs, local-only switch, provider consent | **Preserved** (same wire; Keychain; ATS loopback exception) | ✅ Preserved |
| Policy engine concepts: task authorization, risk tiers, approvals + ledger + default-deny timeout, STOP, audit JSONL, injection marking, profile memory | **Preserved** (ported logic + fixtures; notification-action approvals) | ✅ Preserved |
| Agent loop (observe→reason→act→verify), retries, loop guard, budgets, taxonomy | **Preserved** for *permitted surfaces* (own app, WKWebView, schemes, shortcuts) | ✅ Preserved (scoped) |
| Screen observation of **other apps** as structured tree | **Impossible** (no API) | ❌ Impossible |
| Acting on **other apps** (tap/type/scroll/back) | **Impossible** (no API; private paths = review rejection) | ❌ Impossible |
| Overlay orb/STOP above other apps | **Impossible**; approximated by widgets/Live Activities/notification actions | ⚠️ Approximated |
| Foreground-service background runs; Autopilot always-on survey + trust mode | **Impossible** (no background execution model; no surfaces to survey) | ❌ Impossible |
| App launch / URL open | **Approximated** (scheme coverage partial, no enumeration) | ⚠️ Approximated |
| Screenshot/vision of other apps | **Approximated on iOS 27+** — consent-based full-display capture (observation only); ReplayKit BUE fallback ≤26 | ⚠️ Approximated (D→B) |
| Denylist of dangerous apps | **Approximated** via Screen Time shields (restricted entitlement, launch-blocking only) | ⚠️ Approximated (post-MVP) |
| Termux llama.cpp local model | **Replaced**: FoundationModels (4 096 ctx) / in-app llama.cpp (later) / cloud | ⚠️ Different mechanism |
| Shizuku shell settings | **Impossible** | ❌ Impossible |
| Sideload-from-GitHub distribution | **Different**: TestFlight / App Store / developer-account IPA (macOS required) | ⚠️ Different |

### 15.2 Verdict

**Feasible — as a deliberately scoped sibling product, not a port. [RECOMMENDATION]**

- **CRADEL's soul (intelligence core + safety architecture + local-first identity) is portable.** The repo's existing purity seams (`AgentLoop` without Android, `PolicyEngine` on data, `LlmBackend` seam, `:core:geometry`) make it unusually ready for a contract-based expansion; the proposed CORE/PROTOCOL/ADAPTER architecture is validated by the code rather than imposed on it (§8.1).
- **CRADEL's body (the accessibility control surface) is not portable.** iOS will never let a third-party app read and drive arbitrary other apps; background execution and overlays compound the gap. Any plan that promises Android parity on iOS — including an "IPA of the full app" — is wrong at the OS level, not the engineering level.
- **The honest iOS product** is: *the same assistant, with the same policy sandwich and audit trail, operating the surfaces iOS actually offers* (itself, in-app web, launches, user-installed shortcuts, and optionally consent-based screen observation for advice-only vision). That is a genuinely useful app, reviewable under current guidelines with care, and it shares maintenance burden with Android through the extracted contract.
- **Autopilot specifically:** no iOS equivalent exists or should be faked (§6.9, §7.1). Android keeps it; iOS ships without it, stated plainly in the README the same way the Android README states its own "what it will not do" list.

---

## 16. Recommended Next Actions

Ordered, smallest-first, each independently valuable even if iOS work later stops:

1. **Publish this report's verdict table (§15.1) as the scope contract** for anyone asking for an "iOS version" — including the explicit *impossible* list. **[RECOMMENDATION]**
2. **M0 spikes on real devices (2–3 days, one engineer):** (a) iOS 27 ScreenCaptureKit full-display consent/UX/persistence; (b) `shortcuts://run-shortcut` headless behavior + input passing; (c) notification-action background budget for Approve/Deny + expiry. These retire the three **[UNKNOWN]**s that gate M7/M8 and the approval design.
3. **Distribution decision (owner call):** App Store (needs R1 review strategy) vs TestFlight/ad-hoc-only v1 vs EU-marketplace research. This decision shapes every milestone's DoD.
4. **M1 contract extraction PR** (`shared/contract/` + conformance tests, zero behavior change, Android CI green) — the keystone deliverable; useful even if iOS is never written, because it documents the protocol for any future client (web, desktop, second Android flavor).
5. **Spike a Swift `AgentLoop` slice against the fixtures** (weekend-scale): port `ActionParser` + `LoopGuard` + one `AgentLoopTest` path to prove the fixture approach before committing to M4 sizing.
6. **Do not:** start Swift implementation of device adapters before M0 answers; promise Autopilot/overlay/cross-app parity anywhere; add a server for push; modify existing Android code "to prepare" (the seams are already there); attempt private-API event injection under any circumstance.
7. **Re-read** the live [App Store Review Guidelines](https://developer.apple.com/app-store/review/guidelines/) at M0 and M9 (they changed as recently as 2026-10-16) and Apple's ScreenCaptureKit "Screen Capture updates" page before M8.

---

## Appendix A — Key sources (fetched during this research, 2026-12-03)

**Primary (Apple):**
- ScreenCaptureKit — [Capturing screen content on iOS](https://developer.apple.com/documentation/screencapturekit/capturing-screen-content-on-ios) (sample; iOS 27.0+; full-display picker; `screen-capture` background mode) — *fetched directly*
- [ScreenCaptureKit framework page](https://developer.apple.com/documentation/screencapturekit) — *fetched directly*
- [App Store Review Guidelines](https://developer.apple.com/app-store/review/guidelines/) (updated 2026-10-16)
- [Getting started with App Intents](https://developer.apple.com/documentation/appintents/getting-started-with-the-app-intents-framework) · [Siri HIG](https://developer.apple.com/design/human-interface-guidelines/siri) · [Bringing custom actions to Siri](https://developer.apple.com/documentation/appintents/bring-custom-actions-and-content-to-siri)
- [FoundationModels](https://developer.apple.com/documentation/foundationmodels) · [TN3193 context window](https://developer.apple.com/documentation/technotes/tn3193-managing-the-on-device-foundation-model-s-context-window)
- [Handling notifications and notification-related actions](https://developer.apple.com/documentation/usernotifications/handling-notifications-and-notification-related-actions)
- [SFSpeechRecognitionRequest.requiresOnDeviceRecognition](https://developer.apple.com/documentation/speech/sfspeechrecognitionrequest/requiresondevicerecognition)
- [Intents framework](https://developer.apple.com/documentation/intents)
- [WWDC21 — Meet the Screen Time API](https://developer.apple.com/videos/play/wwdc2021/10037/) · [FamilyControls](https://developer.apple.com/documentation/familycontrols) · [ManagedSettings](https://developer.apple.com/documentation/managedsettings) · [DeviceActivity](https://developer.apple.com/documentation/deviceactivity)
- [Apple Developer Forums — iOS Background Execution Limits](https://developer.apple.com/forums/thread/685525) · [Third party screen reader for iOS](https://developer.apple.com/forums/thread/737069) · [Accessibility misuse rejection (2.5.1)](https://developer.apple.com/forums/thread/687339)

**Secondary (used for corroboration, not authority):**
- ReplayKit broadcast limits (50 MB) — Twilio iOS quickstart README (github.com/twilio/video-quickstart-ios)
- iOS 26/27 screen-sharing landscape — forasoft.com RPSystemBroadcastPickerView article (2026-10-10); LiveKit client-sdk-swift PR #1135 (SCK on iOS 27)
- BGTaskScheduler production behavior — 3nsofts/emrldlabs/leej.uk 2026 guides (corroborate Apple's own BGTaskScheduler docs)
- Speech framework landscape 2026 — picovoice.ai, blakecrosley.com, dev.to on-device boundaries
- Pasteboard — OWASP MASTG-KNOW-0083; MacRumors iOS 16.1 coverage
- "No Tasker for iOS" corroboration — fwrdsms.com (2026-11-16), thetinytask.com (2026-04-29)
- OpenAI-compatible/Groq model landscape — console.groq.com/docs (models + deprecations), consulted earlier for PR #22

**Repository evidence** is cited inline by file path (all paths relative to `PhoneAgent/app/src/main/java/dev/phoneagent/` unless shown otherwise).

---

*End of report. Produced as a Phase 1–10 discovery artifact; no application code was modified.*
