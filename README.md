# CRADEL (PhoneAgent) — Open-Source AI Voice & Screen Agent for Android & Desktop

**An open-source, privacy-first computer-use and phone-control agent for Android, Windows, and macOS.**  
Control any app using natural voice or text powered by **OpenAI, Google Gemini, or 100% offline local LLMs (`llama.cpp` / Termux)**—built with a deterministic security policy engine, accessibility-tree control, and zero telemetry.

> **Why CRADEL?** Think of CRADEL as an **open-source, cross-platform alternative to OpenAI Skydive and OpenClaw**—designed for Android first, with Windows UIA, macOS Accessibility, and iOS support.


No telemetry. Apache-2.0. Android APK + Windows desktop.

> **Status: 0.3.0.** Wake word **“CRADEL do …”**, Absorb → `user.md` / `tasks.md`, daily apps
> (Gmail, Canvas, …) on **desktop and phone**. Phone orb stays tap-to-talk (mic off until you tap).
> We match Skydive’s *pacing and tree control*, not their live desktop video into GPT-6.

### Try the builds

| | |
|---|---|
| **Windows** | [CRADEL 0.3.0 release](https://github.com/Panelv4/CRADEL/releases/tag/v0.3.0) — unsigned `.exe`. SmartScreen will warn. |
| **Android** | Same release — debug APK (sideload). Tap the orb, then say **“CRADEL do …”**. |
| **Run (PC)** | Start menu → **CRADEL**, or say **“CRADEL do open notepad”**. Surface **uia** is the default on Windows. |
| **Mac** | Same JVM app, surface **ax** (Accessibility). No `.dmg` in this cut. |
| **Docs** | [`PhoneAgent/docs/LIVE_DRIVE.md`](PhoneAgent/docs/LIVE_DRIVE.md) · [`PhoneAgent/docs/RELEASE-NOTES-0.3.0.md`](PhoneAgent/docs/RELEASE-NOTES-0.3.0.md) |

---

## 2. How the Agent Works

CRADEL uses an observe–reason–act–verify execution loop.

Rather than generating a complete sequence of blind actions and executing them without checking the environment, the agent works incrementally.

Each action is informed by the most recent observation.

### Agent execution lifecycle

```mermaid
flowchart TD
    A([User gives a task]) --> B[Understand task]
    B --> C[Observe current interface]
    C --> D[Build structured observation]
    D --> E[Send task and observation to model]
    E --> F[Receive structured action]
    F --> G[Validate action]
    G --> H[Evaluate execution policy]
    H --> I{Decision}
    I -->|Allow| J[Execute action]
    I -->|Approval required| K[Request user approval]
    K -->|Approved| J
    K -->|Denied| L[Record denial]
    I -->|Denied| L
    J --> M[Observe interface again]
    M --> N[Verify result]
    N --> O{Task completed?}
    O -->|No| C
    O -->|Yes| P[Report outcome]
    L --> Q[Continue, request input or stop]
    Q --> C
    P --> R([End])
```

### Step-by-step execution

**1. Task understanding**

The user describes the intended outcome in natural language. CRADEL routes an explicit device task into its agent execution system.

**2. Environment observation**

The platform adapter observes the current interface.

On Android, CRADEL can use the Accessibility API to construct a structured representation of visible interface elements, including their labels, types, bounds, and available interaction properties.

The Android implementation also supports a vision-based observation path using screenshots.

**3. Model reasoning**

The task and current observation are provided to the configured language model.

The model determines an appropriate next action and returns a structured response based on CRADEL's action schema.

**4. Action interpretation**

The response is parsed and validated. Invalid, incomplete, or unsupported actions are not treated as executable instructions.

**5. Action execution**

The validated action passes through the execution and policy layers before the platform adapter performs the operation.

**6. Result verification**

CRADEL observes the interface again. The new observation is compared with the previous state to determine whether a meaningful change occurred.

**7. Next step or completion**

The updated environment becomes the input for the next reasoning step. The agent continues until it completes the task, reaches a terminal result, needs user input, or encounters a condition that requires stopping.

This incremental approach allows CRADEL to react to changing interfaces rather than relying entirely on assumptions made before execution.

---

## 3. Android: Primary Device Agent

The Android implementation is CRADEL's primary and most developed device-interaction experience.

It is built using Kotlin, Jetpack Compose, and Android's Accessibility API.

Unlike a standalone chatbot, the Android application connects the conversational interface to an agent runtime capable of interacting with supported applications on the device.

### Android capabilities

**Interface observation**

- Accessibility-tree inspection.
- Structured representation of visible UI elements.
- Element labels, bounds, and interaction properties.
- Node-based element identification.
- Bounded interface-tree traversal.
- Optional screenshot-based visual observation.

**Device interaction**

- Tap an identified interface element.
- Perform coordinate-based taps where supported.
- Swipe and scroll.
- Enter text into permitted fields.
- Navigate using supported Android system actions.
- Open installed applications.
- Open supported URLs.
- Wait for interface transitions.
- Request a fresh screenshot observation.
- Perform supported read-only file inspection.

The actual available actions depend on the platform adapter and the permissions granted to CRADEL.

### Supported action vocabulary

The shared action contract defines a structured vocabulary that includes:

| Action | Purpose |
|---|---|
| `tap_node` | Interact with an identified interface element. |
| `tap` | Perform a coordinate-based tap. |
| `swipe` | Perform a directional gesture. |
| `scroll` | Scroll an interface or selected element. |
| `type_text` | Enter permitted text. |
| `press` | Perform a supported navigation or system action. |
| `open_app` | Launch an application on supported platforms. |
| `open_url` | Navigate to an HTTP or HTTPS URL. |
| `wait` | Wait for an interface transition. |
| `request_screenshot` | Request a fresh visual observation. |
| `read_file` | Perform supported read-only file inspection. |
| `ask_user` | Request additional information from the user. |
| `done` | Return a successful terminal result. |
| `fail` | Return a failed terminal result. |

Not every action is available on every platform. The adapter and capability checks determine what can actually be executed.

### Conversational agent interface

CRADEL's Android application includes a conversational assistant interface.

Users can communicate with the agent, ask ordinary questions, or provide device tasks within the same conversation experience.

Explicit task instructions can be routed into the agent loop rather than being treated as ordinary chat messages.

The application also includes:

- Persistent local conversation data.
- Active task visibility.
- Run-state information.
- A task stop control.
- Optional voice input.
- Voice responses using the system speech engine.
- Optional floating CRADEL interface.
- Task templates for common starting workflows.

Voice recognition uses the installed system recognizer. Depending on the recognizer, audio processing may involve a cloud service.

### Android application details

| Property | Value |
|---|---|
| Language | Kotlin |
| UI framework | Jetpack Compose |
| Device interaction | Android Accessibility API |
| Minimum SDK | 30 |
| Compile SDK | 34 |
| Target SDK | 34 |
| Java target | 17 |
| Application package | `dev.phoneagent` |
| Build system | Gradle |

---

## 4. Desktop: Experimental Browser Agent

CRADEL's desktop implementation extends the agent architecture beyond Android.

It is built using Kotlin/JVM and reuses the extracted Kotlin agent core.

The current desktop implementation provides a headless command-line interface rather than a complete graphical desktop application.

It supports two execution surfaces:

**Stub surface**

The stub surface is useful for development and testing. It records proposed actions without controlling a real browser.

**Chromium CDP surface**

The experimental Chromium surface connects to a Chromium page through the Chrome DevTools Protocol.

It can observe a page and perform supported browser interactions.

### Desktop (0.2.0)

1. **Listen** — say **“CRADEL do …”** (mic on only while wake listening is enabled).
2. **See** — Windows UI Automation or macOS Accessibility tree (`n0 Button "Save"`), not a screenshot loop.
3. **Act** — tap_node / type / open_app, Fast/Fastest pacing, Steer mid-task, Esc Esc stops.
4. **Remember** — Life tab **Absorb** writes `user.md` from Desktop/Documents/Downloads *names* (not the whole disk). `tasks.md` marks done / not done.
5. **Daily apps** — Gmail identity, Canvas API token (in memory), one-click Calendar / Drive / WhatsApp / Notion.

### Phone

Same daily-life contract as desktop, on a **tap-to-talk** orb (the microphone is never left open):

1. **Talk** — tap the mic or orb, then say **“CRADEL do …”** to start a task. Other speech goes to chat.
2. **Voice** — replies use a natural on-device TTS voice (not Pico). Settings → Speak replies.
3. **Remember** — Life tab **Absorb** writes `user.md` from Downloads / Documents / DCIM *names* (not the whole phone, not photo pixels). `tasks.md` marks done / not done.
4. **Daily apps** — Gmail identity, Canvas token (in memory, never `user.md`), one-tap Gmail / Calendar / Drive / WhatsApp / Notion.

You can also type a goal — *"open Settings and turn on Wi-Fi"*. The app:

- Inspecting visible interface labels and element bounds.
- Identifying interactive elements.
- Clicking identified elements.
- Entering text into an active editable field.
- Scrolling.
- Navigating back.
- Pressing Enter.
- Opening URLs.
- Producing structured agent execution logs.

The browser observation deliberately avoids collecting input values, full page text content, or screenshots through this surface.

### Desktop CLI

The app opens to a conversational assistant instead of a task-only form. Say hello, ask a question,
or give it a clear phone task in the same thread. The assistant routes ordinary conversation to a
natural reply and sends explicit device actions through the existing guarded agent loop. Chat text
is kept locally across app restarts; voice replies use a natural on-device voice (not the robotic
default), and voice input warns that the installed recognizer may send audio to its cloud service.
After you tap the mic or orb, a line that starts with **CRADEL** becomes a device task. An in-progress
task remains visible with a stop control while you continue chatting; chat does not replace or interrupt
it. Setup also offers an opt-in floating CRADEL orb that stays above other apps while its foreground
notification is active. Tap it to speak; the microphone is never left listening in the background.

```bash
./gradlew :desktop:run --args="--help"
```

The CLI supports:

| Option | Purpose |
|---|---|
| `--task` | User task to execute. |
| `--endpoint` | Model API endpoint. |
| `--model` | Model name. |
| `--protocol` | `openai` or `gemini`. |
| `--api-key` | Optional model API key. |
| `--max-steps` | Maximum agent steps. |
| `--audit-dir` | Output directory for audit logs. |
| `--surface` | `stub` or `cdp`. |
| `--cdp-url` | Chromium DevTools endpoint. |
| `--dry-run` | Execute without performing actions. |
| `--approve-all` | Automatic policy approvals for scripted or CI use only. |

### Example desktop invocation

After starting Chromium with remote debugging enabled on a local interface, run:

```bash
./gradlew :desktop:run --args='--task "Summarise the open page" --endpoint "http://127.0.0.1:11434/v1" --model "your-model" --surface cdp --cdp-url "http://127.0.0.1:9222"'
```

For a hosted provider, configure the appropriate endpoint and credentials:

```bash
export CRADEL_API_KEY="your-api-key"
```

On Windows PowerShell:

```powershell
$env:CRADEL_API_KEY = "your-api-key"
```

The CLI requests approval through standard input by default when an action requires authorization.

`--approve-all` should be reserved for controlled automated testing, not ordinary interactive use.

**Important:** Use a separate browser profile for CDP experiments. Keep the remote debugging endpoint restricted to loopback and avoid attaching CRADEL to a browser profile containing personal sessions or sensitive data.

The desktop implementation is experimental. Its current scope is browser automation through Chromium, not unrestricted control of every desktop application.

---

## 5. iOS: CRADELKit and Native Application

CRADEL also includes an iOS implementation built around Swift, SwiftUI, and a separate package called CRADELKit.

The goal is to bring the same broad agent execution architecture to iOS while using the capabilities that Apple's platform actually provides.

CRADELKit contains the Swift implementation of the agent's core logic, including:

- Agent execution loop.
- Prompt construction.
- Structured action parsing.
- Policy evaluation.
- Approval coordination.
- STOP and cancellation handling.
- Model backend integration.
- Loop detection.
- Audit logging.
- Session management.

The iOS application includes a SwiftUI interface with Chat, Run, Settings, and an in-app browser surface.

### Current iOS interaction scope

The iOS implementation currently operates within CRADEL's own in-app browser using WKWebView.

It supports an agent workflow that can observe the browser's DOM-based interface, reason about the page, interact with supported elements, and verify the resulting state.

It does **not** provide unrestricted cross-application iPhone control.

### Platform constraints

CRADEL's iOS implementation deliberately uses supported Apple frameworks.

It does not rely on:

- Private APIs.
- Cross-application UI injection.
- Hidden screen capture.
- Unapproved background execution.
- Unrestricted system-wide accessibility control.

The iOS implementation is a prototype and should not be interpreted as having the same interaction capabilities as Android.

Physical-device validation remains outstanding.

---

## 6. Model Provider Architecture

CRADEL separates its agent execution system from the language model that provides reasoning.

This architecture allows the project to experiment with different models and model providers without tying device interaction to a single provider.

The Android implementation supports:

- OpenAI-compatible APIs.
- Google Gemini integration.
- Compatible local model endpoints.
- llama.cpp through Termux.

The desktop implementation includes OpenAI-compatible and Gemini protocol selection.

The iOS implementation currently includes an OpenAI-compatible backend, with additional providers remaining part of the development roadmap.

### Local model integration on Android

CRADEL can connect to a local inference server running on the same Android device through Termux and llama.cpp.

This allows users to experiment with local language models without requiring every model request to go to an external provider.

Example Termux setup:

```bash
pkg update && pkg install llama-cpp termux-api -y

termux-wake-lock

llama-server \
  -m /sdcard/Download/model.gguf \
  --host 127.0.0.1 \
  --port 8080 \
  -c 4096 \
  -t 4 \
  --jinja
```

Verify the local model endpoint:

```bash
curl -s http://127.0.0.1:8080/v1/models
```

Then configure the endpoint in CRADEL's settings and test the connection.

For visual models, llama.cpp may also require a compatible multimodal projector:

```bash
llama-server \
  -m model.gguf \
  --mmproj mmproj.gguf \
  --host 127.0.0.1 \
  --port 8080 \
  -c 4096 \
  -t 4
```

The exact model, context size, and runtime configuration depend on the device's available memory and processing capacity.

### Local versus hosted inference

CRADEL does not require a CRADEL-operated cloud service to run its agent loop.

However, the model endpoint is configurable and can be local or remote.

When a hosted model is used, prompts and observations sent to that provider may contain information from the interface being operated.

Local model connectivity is supported, but a native inference engine bundled directly inside CRADEL is not yet implemented.

---

## 7. Built-In Execution Controls

CRADEL is designed to carry out real actions in device environments. Consequently, its execution architecture includes controls that govern how model-generated actions reach the platform.

These controls are integrated into the agent runtime and action execution path.

### Policy decisions

The policy engine can return three fundamental decisions:

| Decision | Behaviour |
|---|---|
| **STOP** | Floating overlay, notification action, and run-view button. Checked before *and* after execution; a stop during an approval prompt aborts it; in-flight gestures are cancelled. |
| **Approvals** | Sending messages/mail/posts/calls, payments, deletes/resets/uninstalls, installs, permission grants, security settings, logins, typing on credential screens. Delivered as a dialog *and* a heads-up notification. **No answer in 120 s = denied.** |
| **Default-deny apps** | Banking, wallets, UPI, brokers, password managers, authenticators — blocked even with empty lists. Deny beats allow. |
| **Password fields** | Text is dropped before a snapshot exists, and `type_text` is refused whenever a password field is on screen. |
| **Prompt injection** | Screen text is wrapped in `<<<SCREEN_DATA>>>`; instruction-like text is flagged per step in the run view and audit log. |
| **Privacy** | Local-only switch blocks non-loopback endpoints; cleartext is loopback-only; API keys in the Android Keystore; nothing logged to logcat. |
| **Profile memory** | Plain-text facts only — device model, Android version, language, time zone, app names, permission counts/status. Stored in app-private storage, viewable and deletable in Settings → Profile & memory. Never message text, passwords or photos; each permission is requested one at a time with a reason and can never be self-granted. Life tab Absorb adds Downloads / Documents / DCIM **file names** (and a first line of a few text files) to `user.md` — not the whole phone, not pixels, not tokens. |
| **Limits** | Max steps, max runtime, and loop detection (same action + same screen 3× → abort). |
| **Audit** | Append-only JSONL per day with decision, risk and approval outcome; in-app viewer and share-sheet export. |

With confirmations turned **off**, the unrecoverable classes (delete, install, login, security
settings) are **refused outright** rather than run unattended. There is no UI path around this.

### What it will not do

- **FLAG_SECURE windows** (banking, some 2FA): cannot be read or screenshotted. The run stops and
  hands control back — it does not guess.
- **Lock screen, PIN entry, OTP reading**: out of scope by design.
- **Captchas / anti-bot**: no solving, no evasion. The task fails loudly.
- **Play Store**: apps using Accessibility to let a model drive other apps are not permitted there.
  This is sideload-only software, and `QUERY_ALL_PACKAGES` (used for `open_app`) is restricted on
  Play for the same reason.
- **A banking app whose package id contains no keyword** is not detected by category. FLAG_SECURE
  and the manual deny list are the real defences; there is a test asserting this so nobody assumes
  otherwise later.

## Optional extras

- **Shizuku** (Setup tab): shell-level actions after a one-time Wireless Debugging activation, no
  PC needed. Commands pass a closed allow-list — argv arrays only, never a shell string, no model
  output interpolated. Note: Shizuku 13.x does not expose shell execution to apps, so the card
  tells you plainly when that transport is unavailable and the app falls back to Accessibility.
- **Voice task entry**: uses the *system* recogniser (no 50 MB dependency), with a warning when
  "local-only models" is on, because most system recognisers upload audio.
- **Task templates**: short, deterministic starter goals so the first run someone tries is one that
  can succeed. None of the defaults touch money, credentials or deletion (asserted by a test).
- **On-device inference**: `BackendKind.ON_DEVICE` exists as an honest stub. A real implementation
  needs an NDK build with per-ABI `.so` files, a checksummed multi-GB model downloader, a JNI
  wrapper and device benchmarking. Termux already gives you the same weights at the same speed.

---

## Test suite

`./gradlew testDebugUnitTest` — pure JVM, no emulator, **603 tests in 58 suites**:

| Area | Tests (suites) | Notable suites |
|---|---|---|
| Agent loop & chat routing | 142 (13) | `AgentLoopTest` (43), `PromptBuilderTest` (19), `ConversationIntentParserTest` (16), `TaskStateTest` (16), `LoopGuardTest` (10), `RunStatusTaxonomyTest` (3) |
| Policy & approvals | 134 (8) | `PolicyEngineTest` (45), `PolicyAuditRegressionTest` (29), `ApprovalLedgerTest` (14), `GuardedActionRunnerTest` (14), `FileInspectionTest` (12) |
| LLM backends | 111 (13) | `OpenAiCompatBackendTest` (19), `ToolCallsExperimentTest` (11), `TermuxGuideTest` (11), `GeminiBackendTest` (10), `EndpointPolicyTest` (10) |
| Data & settings | 75 (11) | `RunStateStoreTest` (16), `TaskTemplatesTest` (10), `AuditRetentionTest` (6), `ProfileStoreTest` (4) |
| Observation | 62 (8) | `UiTreeFormatterTest` (12), `TreeValidatorTest` (10), `SetOfMarksTest` (10), `CoordinateMapperTest` (9) |
| Actions | 61 (3) | `ActionParserTest` (38), `ActionParserCoverageTest` (19), `ScrollGeometryTest` (4) |
| Shizuku | 11 (1) | `ShizukuPolicyTest` (11) |
| UI | 7 (1) | `PermissionStatusTest` (7) |
| **Total** | **603 (58)** | CI runs the whole suite plus coverage and the prompt benchmark on every push |

The trick that makes this possible: `agent/`, `policy/`, `llm/` logic, `actions/Action*` and the
observation formatter contain **no `android.*` imports**. Device access arrives through
`ScreenObserver`, `ActionRunner` and `PolicyGate`, so retries, verification, loop aborts, timeouts,
cancellation, approval outcomes and shell-argument validation are all tested with fakes in
milliseconds.

## When the build fails

Run → **Summary** shows a *Build failed* block with the last 120 log lines; otherwise download the
`build-log.txt` / `test-log.txt` artifacts. Paste that into the chat.

| Symptom | Cause | Fix |
|---|---|---|
| `Could not find method namespace()` | AGP/Gradle mismatch | Gradle 8.7 + AGP 8.5.2; change the workflow `gradle-version` and `gradle-wrapper.properties` together |
| `SDK location not found` | `local.properties` missing — expected, gitignored | CI uses `ANDROID_HOME`; don't commit it |
| `Failed to find target with hash string 'android-34'` | SDK step skipped | keep `sdkmanager "platforms;android-34"` |
| `Permission denied: ./gradlew` | exec bit lost when uploading via web UI | the workflow runs `chmod +x gradlew` first |
| `Could not resolve dev.rikka.shizuku:*` | offline/cached metadata | Shizuku comes from Maven Central; re-run the job |

Its architecture separates the agent's reusable reasoning and execution logic from the interfaces that interact with individual operating systems.

### Kotlin agent core

The Android and desktop implementations use the extracted Kotlin/JVM agent module:

```text
PhoneAgent/core/agent/
```

This module contains reusable components such as:

- AgentLoop.
- Policy and action-execution logic.
- Action parsing.
- Model backend abstractions.
- Prompt construction.
- Observation interfaces.
- Loop detection.
- Run-state management.
- Audit-related logic.

The Android application and desktop CLI depend on this core.

### Swift agent core

The iOS implementation contains a separate Swift package:

```text
ios/Packages/CRADELKit/
```

CRADELKit implements the corresponding agent functionality using Swift and supported Apple frameworks.

### Shared contracts

The `shared/contract/` directory defines platform-neutral specifications that help keep the implementations aligned.

| Contract | Purpose |
|---|---|
| `action-schema.json` | Defines the structured action vocabulary. |
| `policy-vocabulary.json` | Preserves the original policy contract. |
| `policy-vocabulary.v2.json` | Defines the corrected current policy vocabulary. |
| `policy-parity-vectors.json` | Provides shared policy test cases. |
| `audit-schema.json` | Defines audit-event fields. |
| `run-taxonomy.json` | Defines task execution states and outcomes. |
| `prompt-contract.md` | Documents the agent prompt interface. |

Android and iOS both run tests against shared policy-parity vectors.

This helps detect inconsistent policy decisions and makes platform-specific differences explicit rather than assuming that every operating system supports identical actions.

---

## 10. Repository Structure

```text
CRADEL/
│
├── PhoneAgent/
│   │
│   ├── app/
│   │   └── Android application
│   │       ├── UI and Jetpack Compose
│   │       ├── Accessibility integration
│   │       ├── Agent execution wiring
│   │       ├── Device action adapters
│   │       ├── Model configuration
│   │       ├── Policy integration
│   │       └── Local persistence and audit
│   │
│   ├── core/
│   │   ├── agent/
│   │   │   └── Portable Kotlin agent runtime
│   │   │
│   │   └── geometry/
│   │       └── Shared geometry primitives
│   │
│   ├── desktop/
│   │   └── Headless desktop CLI
│   │       └── Chromium CDP integration
│   │
│   ├── build.gradle.kts
│   ├── settings.gradle.kts
│   └── gradlew
│
├── ios/
│   │
│   ├── App/
│   │   └── SwiftUI application
│   │
│   ├── Packages/
│   │   └── CRADELKit/
│   │       ├── Sources/
│   │       │   ├── CRADELProtocol/
│   │       │   ├── CRADELCore/
│   │       │   └── CRADELAdapter/
│   │       │
│   │       └── Tests/
│   │
│   └── project.yml
│
├── shared/
│   └── contract/
│       ├── action-schema.json
│       ├── policy-vocabulary.json
│       ├── policy-vocabulary.v2.json
│       ├── policy-parity-vectors.json
│       ├── audit-schema.json
│       ├── run-taxonomy.json
│       └── prompt-contract.md
│
├── scripts/
├── benchmarks/
├── ci/
│
├── CRADEL_IOS_ARCHITECTURE.md
├── CRADEL_IOS_API_CONTRACTS.md
├── CRADEl_IOS_RELEASE_READINESS.md
├── PROACTIVE_INTELLIGENCE_PLAN.md
│
└── README.md
```

---

## 11. Getting Started

### Android development

The Android project is located inside `PhoneAgent/`.

#### Requirements

- Android Studio or an equivalent Android development environment.
- JDK 17.
- Android SDK Platform 34.
- A compatible Android device for testing device interaction.

#### Clone the repository

```bash
git clone https://github.com/Panelv4/CRADEL.git

cd CRADEL/PhoneAgent
```

#### Build the debug APK

On macOS or Linux:

```bash
chmod +x ./gradlew

./gradlew assembleDebug
```

On Windows PowerShell:

```powershell
.\gradlew.bat assembleDebug
```

- `PhoneAgent/docs/LIVE_DRIVE.md` — Skydive-class desktop loop, wake word, UIA/AX, Absorb.
- `PhoneAgent/docs/LIVE_VIDEO.md` — how Skydive’s live video works and how we can add frames without faking Terra.
- `PhoneAgent/docs/RELEASE-NOTES-0.2.0.md` — desktop 0.2.0.
- `docs/audit/` — the deep policy audit trail: proposals, reports, and the remediation log
  (`00-audit.md` … `10-remediation-audit.md`).
- `docs/audit-missing-action-investigation.md` — investigation of an action the parser never saw.
- `docs/BENCHMARKS.md`, `docs/LATENCY_BENCHMARK.md` — prompt-shape and latency benchmark notes.
- `docs/LLAMA_CPP_GUIDE.md` — running the model locally with llama.cpp in Termux.
- `docs/DEVICE_SMOKE.md`, `docs/ON_DEVICE_GATE.md`, `docs/OPTIMIZATION_REPORT.md` — device
  testing, the on-device inference gate, and performance notes.

## CRADEL

**An AI agent that doesn't stop at answering. It interacts, acts, and works toward completing the task.**
