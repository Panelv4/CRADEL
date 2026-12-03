# PhoneAgent — Phase 0 Plan

Open-source (Apache-2.0) Android app: an LLM observes and controls the phone it runs on.
Single APK, no server, no exposed API. Built entirely from a phone via GitHub Actions.

---

## 0. Decisions locked (from your answers)

| Input | Answer | Consequence for the build |
|---|---|---|
| Device | **realme RMP2204, Android 14 (realme UI), 8+8 GB RAM** | Android 14 → "Allow restricted settings" flow **is** required for sideloaded Accessibility. realme UI is one of the most aggressive OEM killers → onboarding gets a realme-specific step (Autostart / "Allow auto-start", lock the app in Recents, battery → "No restrictions"), not generic advice. 8 GB is comfortable: we can hold a full screenshot + tree without memory tricks; still downscale to ~1024 px for the model. |
| Model source | **Termux llama.cpp at `127.0.0.1`** | Becomes the **default** config: base URL `http://127.0.0.1:8080/v1`, "local-only models" switch **ON by default**. Needs a `network_security_config.xml` that permits cleartext *only* for `127.0.0.1`/`localhost` (Android 9+ blocks cleartext globally) while still blocking everything non-local while the switch is on. No API key needed, but the field stays (OpenRouter etc. remain supported). |
| Vision | Maybe later | Text-only is the default mode; screenshots/SoM built in Phase 5 behind the existing `ScreenSnapshot` model so switching modes touches nothing else. Also: pick the Termux model for *tool-free JSON reliability* now; vision can come via a second model later. |
| Delivery | Zip (final APK if possible) | I hand you a `.zip` per phase + one final zip. **I cannot produce a signed APK here** — there's no Android SDK/toolchain in this environment and no keystore; the APK comes from your repo's GitHub Actions run. That is the honest limit, and the workflow is designed so that run is one tap. |

Two consequences worth calling out now:

- **Loopback is shared.** Termux and PhoneAgent are separate apps but the same network namespace, so `127.0.0.1:8080` in Termux is reachable from PhoneAgent. Nothing is exposed to Wi-Fi.
- **realme + Termux background kill**: realme UI will happily freeze both apps. Expect to whitelist Termux *and* PhoneAgent. If llama.cpp dies mid-run, the loop gets a connection error → policy = pause task, notify, never silently retry forever.

---

## 1. Repo layout

```
PhoneAgent/
├─ .github/workflows/
│  ├─ build.yml              # assembleDebug + unit tests, uploads APK artifact (+ release asset on tag)
│  └─ ci.yml                 # optional: lint/tests only on PRs (same file can do both — see below)
├─ gradle/
│  ├─ libs.versions.toml     # version catalog (single source of truth for versions)
│  └─ wrapper/gradle-wrapper.properties
├─ gradlew, gradlew.bat
├─ settings.gradle.kts, build.gradle.kts, gradle.properties
├─ app/
│  ├─ build.gradle.kts
│  ├─ proguard-rules.pro
│  └─ src/
│     ├─ main/
│     │  ├─ AndroidManifest.xml
│     │  ├─ res/xml/accessibility_service_config.xml
│     │  ├─ res/values/{strings,themes}.xml
│     │  └─ java/dev/phoneagent/
│     │     ├─ PhoneAgentApp.kt            # Application, singletons (no DI framework)
│     │     ├─ MainActivity.kt
│     │     ├─ service/                    # AgentService (foreground), OverlayController, Notifier
│     │     ├─ agent/                      # AgentLoop, AgentState, PromptBuilder, HistoryCompactor,
│     │     │                              # LoopGuard, StopSignal, Verification
│     │     ├─ llm/                        # LlmBackend (interface), OpenAiCompatClient, Dtos,
│     │     │                              # ModelEndpoint, LocalOnlyPolicy
│     │     ├─ actions/                    # Action sealed model, ActionParser, ActionExecutor,
│     │     │                              # Gestures, TextInput, AppLauncher
│     │     ├─ observation/                # UiTreeFlattener, ScreenSnapshot, TreeHasher,
│     │     │                              # ScreenshotScaler, SetOfMarks, SettleWatcher
│     │     ├─ policy/                     # PolicyEngine, PolicyRules, RiskClass, AllowList,
│     │     │                              # PromptInjection, SecureScreen, ConfirmationBroker
│     │     ├─ ui/                         # Compose: onboarding/, task/, run/, settings/, logs/
│     │     └─ data/                       # SettingsRepository (DataStore), SecureKeyStore (Keystore),
│     │                                    # AuditLog (JSONL), AuditExporter
│     ├─ test/                             # JVM unit tests: policy, ActionParser, LoopGuard,
│     │                                    # TreeHasher, token budget/truncation  (no Android deps)
│     └─ androidTest/                      # (Phase 2+) manual smoke harness — not in CI
```

Rule that makes tests cheap: `agent/`, `llm/` (DTO + prompt building), `actions/Action*` model +
`ActionParser`, `policy/`, `observation/TreeHasher` are **pure Kotlin/JVM** — no `android.*` imports.
Only executors/UI touch the framework. That is what CI can actually run.

## 2. Design decisions (and why)

| Area | Decision | Reason |
|---|---|---|
| Build | Gradle 8.7, AGP 8.5.2, Kotlin 2.0.21, Compose Compiler = Kotlin plugin (`org.jetbrains.kotlin.plugin.compose`), JDK 17 (Temurin), `compileSdk 34`, `minSdk 30`, `targetSdk 34` | Stable, mutually compatible, fast cold build on free runners. Kotlin 2.0 means no separate compose-compiler version to keep in sync. |
| SDK 34 FGS | Agent loop service uses `foregroundServiceType="specialUse"` (+ `FOREGROUND_SERVICE_SPECIAL_USE`, `POST_NOTIFICATIONS`, `SYSTEM_ALERT_WINDOW`, `FOREGROUND_SERVICE`) | `dataSync`/`specialUse` are the only honest fits; `specialUse` needs the `<property>` sub-element. Sideloaded → no Play review issue. |
| Storage | **DataStore (Preferences)** for settings + **JSONL file** for the audit log, thumbnails as JPEG files in app-private storage | Avoids Room + KSP/KAPT → much faster CI, no annotation processor. Audit log is append-only anyway; export = zip. Room can be added later if querying is needed. |
| Secrets | Android Keystore AES-GCM wrapping of API key, stored as ciphertext in DataStore (no `security-crypto` alpha dependency) | `androidx.security-crypto` 1.1.x is alpha/abandoned; ~80 lines of Keystore code is safer than an alpha dep. Key never logged (redacting `toString`, no raw URL query logging). |
| HTTP | OkHttp 4.12 + kotlinx.serialization JSON | Small, Apache-2.0, ubiquitous. Ktor would pull more. |
| DI | Manual singletons in `Application` | No Hilt/KSP → fast build. |
| LLM | `LlmBackend` interface; `OpenAiCompatBackend` is the only impl in Phase 3 | Enables Termux llama.cpp (same protocol) and later on-device engines (Phase 6) with zero loop changes. |
| Streaming | Off in Phase 3 (non-streaming `chat/completions`), one JSON action per response | Simpler verification/retry-on-malformed; streaming only helps perceived latency of the *thought* text. Can be added behind the interface later. |
| Actions | Sealed `Action` model + hand-written tolerant parser (strip ```json fences, first balanced `{…}`, alias fields, coerce numbers) | Small models violate schemas constantly; a strict serializer would burn retries. |
| Node addressing | Primary `tap_node` by stable key (`resource_id` → unique `text` → fallback `node_id` from the last dump); raw `tap` allowed but policy-lower | Survives resolution/scaling differences; vision coords are rescaled by the image scale factor. |
| Overlay | Single `SYSTEM_ALERT_WINDOW` window: status text + STOP. Not focusable, `FLAG_NOT_TOUCH_MODAL` so the underlying app still receives touches | Requirement: STOP must work while the target app is being driven; also enables "user touched screen → pause". |
| Screening screenshots | `AccessibilityService.takeScreenshot(Display.DEFAULT_DISPLAY, executor, cb)` (API 30+); `ERROR_TAKE_SCREENSHOT_SECURE_WINDOW`/black bitmap → abort step, hand control back | FLAG_SECURE genuinely cannot be captured. We detect and report, never fake. |
| Tests | JUnit4 + `kotlin.test`, pure JVM, `./gradlew testDebugUnitTest` in CI before `assembleDebug` | Fast (seconds) and catches the highest-risk logic (policy, parsing, loop detection). |

## 3. CI (Phase 1 deliverable)

- Trigger: push to any branch, PR, and `v*` tags. Job: `setup-java@v4` (temurin 17) → `gradle/actions/setup-gradle@v4` → `./gradlew testDebugUnitTest assembleDebug --stacktrace` → `actions/upload-artifact@v4` (`app-debug.apk`) → on tags, `softprops/action-gh-release@v2` attaches the APK. `permissions: contents: write`.
- **Gradle wrapper jar:** the wrapper *jar* is a binary I can't author as text and you have no PC. Solution (built into the workflow): commit `gradlew`, `gradlew.bat` and `gradle/wrapper/gradle-wrapper.properties`, and have CI call `gradle wrapper --gradle-version 8.7` via `setup-gradle` before `./gradlew …`. Net effect: identical pinned Gradle version, no binary in the repo. (I will verify this actually resolves in Phase 1 and, if a jar is required for you locally, add a tiny "download wrapper jar" step to the README.)
- Failure UX: the workflow will `tee` the Gradle log and, on failure, upload `build-log.txt` as an artifact plus print the last 200 lines in the run summary, so you can paste it back to me without scrolling the raw log.

## 4. Risks / what cannot work (stated up front)

1. **Android 13+ "Restricted settings"**: sideloaded apps can't enable Accessibility until the user taps *App info → ⋮ → Allow restricted settings*. Android doesn't expose this to apps. Onboarding shows exact per-OEM steps and a status check; no way to automate it.
2. **FLAG_SECURE windows** (banking, password managers, Netflix, some 2FA apps): screenshots return an error/black frame and the node tree is often empty. Policy = hard deny + hand back control.
3. **Play Store**: an app that uses Accessibility to let a model drive other apps would be rejected. This is sideload/OSS-only, and I'll say so in the README. Also: no captcha solving, no anti-bot evasion, no lock-screen/PIN handling, no SMS-OTP reading.
4. **OEM background kills** (Xiaomi/Huawei/Samsung/Oppo): can't be fully fixed in code. Mitigation: FGS + battery-optimization exemption request + in-app per-OEM guidance. Expect some devices to still need "Autostart" toggled.
5. **Local models are slow/weak**: a 3B model in Termux llama.cpp can usually do "tap the Wi-Fi toggle" but will loop on multi-step tasks. That's why TEXT-ONLY mode, tree truncation, `tap_node`, and loop detection are Phase 3, not "polish".
6. **Latency of hosted vision**: a screenshot per step at ~1000 px is ~1–1.5k tokens; costs and slow responses are real. Vision is opt-in (Phase 5), text-only is the default.
7. **Shizuku** needs Wireless Debugging pairing — doable from the phone alone (Android 11+), but it's a Phase 7 bonus, and it mostly buys shell-level actions (e.g. `am`, `settings put`), not something the accessibility path lacks for our tasks.
8. **Model output reliability**: mitigated by 1-action-per-step, tolerant parsing, 2 retries with the error echoed back, and "nothing changed" feedback. Not eliminated.
9. **Coordinate scaling in vision mode**: rescaled with the exact downscale factor + display density; still the least reliable action type, so `tap_node` is preferred and raw `tap` is flagged in the audit log.
10. **Small context windows**: rolling history + summarization is heuristic; a very small model may still lose the plot. Step limit (30) bounds the damage.

## 5. Assumptions

- Single-user, single-device, one task at a time; app language English (strings externalized for later i18n).
- The phone is not rooted; we assume the Accessibility path works (this is the whole premise).
- You will paste the API key into Settings on first run (never in the repo, never in a GitHub secret that could end up in a build log).
- The model endpoint is OpenAI-compatible `/v1/chat/completions` with `tools`-free JSON prompting (no function calling required — many small/local models lack it).
- Repo is public (open source) → no secrets committed; CI needs no keys to build.
- License: Apache-2.0.

## 6. Blocking questions — answered

All four resolved (see §0). One remaining tuning item, non-blocking, needed before Phase 3 ships:
**which GGUF model + context size you'll run in Termux.** Recommendation for 8 GB, local
llama.cpp, text-only, JSON-emission reliability: `Qwen2.5-3B-Instruct Q4_K_M` at `-c 4096`
(or `Llama-3.2-3B-Instruct Q4_K_M` as the alternative). Both are comfortable in ~2.2 GB with
enough context for a truncated tree + 2–3 history steps. A 1B model will parse actions but loop
on multi-step tasks; a 7B will be slow (~1–3 tok/s on most phones) — usable for short answers only.

## 7. Phase 1 scope (what you get after approval)

Compose app, version catalog, manifest + FGS + overlay permissions, `accessibility_service_config.xml`,
onboarding screen with **live** checks (Accessibility enabled, restricted-settings hint on 13+,
notifications, overlay, battery exemption, model-URL reachability — no key needed), Settings
skeleton (URL/key/model/mode stored via DataStore+Keystore), placeholder task screen, and the
GitHub Actions workflow. Acceptance: APK installs from the Actions artifact and all checks render
correct state. No control, no LLM yet.
