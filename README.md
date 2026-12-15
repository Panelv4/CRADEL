# CRADEL / PhoneAgent

An open-source agent that lets a **model you configure** observe and control **your phone or your
PC** — accessibility tree first, with a policy layer between the model and the device.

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

## What it does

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

1. **Observes** the screen: a compact accessibility tree (text-only mode) or a downscaled,
   numbered screenshot (vision mode).
2. **Asks your model** for exactly one JSON action per step.
3. **Checks policy** before anything happens: allow, ask you, or refuse.
4. **Acts** (tap a node, type, swipe, press, open an app) and **verifies** the screen changed.
5. Repeats until done, out of steps, or you press **STOP**.

You can watch every step, and every step is written to a local audit log.

### Assistant cockpit

The app opens to a conversational assistant instead of a task-only form. Say hello, ask a question,
or give it a clear phone task in the same thread. The assistant routes ordinary conversation to a
natural reply and sends explicit device actions through the existing guarded agent loop. Chat text
is kept locally across app restarts; voice replies use a natural on-device voice (not the robotic
default), and voice input warns that the installed recognizer may send audio to its cloud service.
After you tap the mic or orb, a line that starts with **CRADEL** becomes a device task. An in-progress
task remains visible with a stop control while you continue chatting; chat does not replace or interrupt
it. Setup also offers an opt-in floating CRADEL orb that stays above other apps while its foreground
notification is active. Tap it to speak; the microphone is never left listening in the background.

Routing is deterministic where it matters: a message starting with **`task:`** is always sent to
the agent loop (the remainder is the task verbatim), whatever the model classified it as. Profile
and memory goals — *"learn about me"*, *"set up my profile"* — are answered locally by the built-in
profile flow instead of chat or a scrape. When the agent needs an answer from you, the run shows
**Waiting for you** with the question, never a failure.

---

## Install and build from your phone (no PC)

### 1. Put the code on GitHub

Unzip the release zip and upload the **contents of the `PhoneAgent/` folder** to the root of a new
repo (browser → *Add file → Upload files*, or a mobile git client).

These must sit at the repo root: `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`,
`gradlew`, `gradle/`, `app/`, `.github/workflows/build.yml`.

### 2. Let Actions build it

**Actions → Build debug APK → latest run.** First run ~4–7 min; later runs ~1–2 min (cached).

### 3. Install

Run → **Artifacts** → `PhoneAgent-debug-apk` → extract → tap the `.apk` → allow *Install unknown
apps* when asked.

Each Actions run generates a fresh debug keystore, so installing over an older build may require
uninstalling first (which clears settings). See *Stable signature* if that becomes annoying.

### 4. First run on realme UI / Android 14

Order matters:

1. **App info → ⋮ → Allow restricted settings** — required for sideloaded apps before accessibility
   can be enabled. This menu only exists for non-Play installs.
2. **Setup tab → Accessibility service** → enable. The card turns green only when the service is
   actually *bound*, not merely toggled on.
3. **Notifications** and **Display over other apps** (the floating STOP needs the overlay).
4. **Battery exemption**, then *Battery → No restrictions* and *Autostart* for **PhoneAgent** and
   **Termux**, and lock both in Recents.
5. Start llama.cpp in Termux → **Setup → Test connection**.

---

## Running the model locally (Termux + llama.cpp)

Settings has a **local model** section that generates these commands for your port, with copy
buttons:

```bash
pkg update && pkg install llama-cpp termux-api -y
termux-wake-lock
llama-server -m /sdcard/Download/model.gguf --host 127.0.0.1 --port 8080 -c 4096 -t 4 --jinja
curl -s http://127.0.0.1:8080/v1/models     # verify
```

Then **Settings → Fetch model list** → tap *use*.

`--host 127.0.0.1` keeps the server off your Wi-Fi. Termux and PhoneAgent share the loopback
interface, so nothing is exposed to the network. A unit test asserts the generated command never
emits `0.0.0.0`.

**Vision** additionally needs a projector:

```bash
llama-server -m model.gguf --mmproj mmproj.gguf --host 127.0.0.1 --port 8080 -c 4096 -t 4
```

### Which model (8 GB phone)

| Model | Size | Verdict |
|---|---|---|
| Qwen2.5-3B-Instruct Q4_K_M | ~2.0 GB | **Recommended.** Reliable JSON, 8–20 tok/s |
| Llama-3.2-3B-Instruct Q4_K_M | ~2.0 GB | Good alternative |
| Qwen2.5-1.5B-Instruct Q4_K_M | ~1.0 GB | Fast, loses multi-step plans |
| Qwen2.5-7B-Instruct Q4_K_M | ~4.5 GB | Most accurate, usually too slow |

Rule of thumb: weights + ~30% for context must fit in free RAM. Settings shows your **measured**
tok/s and whether it is fast / workable / slow / unusable — sustained inference heats the SoC and
the governor throttles, so later steps genuinely are slower.

---

## Safety model

Nothing the model proposes reaches the device without passing `PolicyEngine` first. The rules live
in code, never in the prompt.

| Guard | Behaviour |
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

## Repo layout

```
app/src/main/java/dev/phoneagent/
├─ agent/        AgentLoop, AgentRuntime, PromptBuilder, ConversationIntent (chat/task routing), LoopGuard, TokenBudget, models
├─ actions/      Action model, ActionParser, ActionExecutor, gestures, text, launcher
├─ observation/  UiTreeBuilder/Formatter, TreeHasher, CoordinateMapper, SetOfMarks, Screenshot
├─ policy/       PolicyEngine, AppPolicyEngine, AppClassification, UntrustedContent
├─ llm/          LlmBackend, OpenAiCompatBackend, endpoint policy, TermuxGuide, ModelCatalog
├─ service/      AgentService, FloatingOrbService (FGS), FloatingOrbController, accessibility, GuardedActionRunner
├─ shizuku/      Optional shell integration + allow-list
├─ data/         SettingsRepository, ConversationRepository, KeyStore, AuditLog, AllowListRepository, TaskTemplates, ProfileStore, RunStateStore, provider registry
├─ profile/      ProfileSetup — built-in profile fact collector (app code only, no model calls)
└─ ui/           chat/, components/, files/, logs/, run/, settings/, setup/, stop/, task/, test/, theme/, voice/
```

## Docs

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

## License

Apache-2.0.
