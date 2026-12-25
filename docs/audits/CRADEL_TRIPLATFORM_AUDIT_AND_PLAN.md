# CRADEL — Deep Repository Audit & Tri-Platform (iOS · Android · PC) Plan

**Status: PROPOSAL + PHASE A EXECUTED & CI-GREEN.** The report was authorized as
a PR (#25); the user then said "Work", which started Phase A — executed 2026-12-09
with full evidence in §4. Phases B–E await the next go-ahead.
**Branch:** `arena/c81ef63b-phone-agent` @ `c2a11f3` (= origin) · **Date:** 2026-12-03
**Scope:** deep audit of the repository as it stands, then a decided approach to make
CRADEL run on **three operating systems: iOS, Android, and PC (Windows/macOS/Linux)**.

---

## 0. The decision (read this first)

**Adopt "one Kotlin core, three shells": extract the already-portable ~8,000 lines of
pure-Kotlin agent brain into a shared JVM Gradle module, keep the shipping Android
app and the shipping iOS app exactly as they are, and build the PC version as a new
JVM desktop application (Compose Desktop) that reuses that core — with a
browser-automation surface (Chrome DevTools Protocol) as its honest v1 scope.**

Why this and nothing else:

| Fact from the audit | Consequence |
|---|---|
| `policy/` (9 files) and `llm/` (14 files) have **zero** Android imports; `AgentLoop`/`AgentModels`/`ActionParser` are pure; only 1 of 10 `agent/` files and 2 of 10 `observation/` files touch Android | The "brain" is *already* multiplatform-ready — ~8k LOC of the 17.4k Android tree |
| The repo already contains a proven extraction template: `:core:geometry` — pure `kotlin.jvm`, `jvmToolchain(17)`, "packages unchanged so every existing import keeps resolving" | Extraction is a playbook, not an experiment |
| Android UI is **Jetpack Compose** on Kotlin 2.0.21 | Compose **Multiplatform** 1.7.x is version-compatible → PC UI reuses Android composables |
| iOS `CRADELKit` declares `.macOS(.v13)` and its `swift test` already runs on macOS CI | iOS side needs **no change** for this mission; its core is even macOS-clean if a macOS shell is wanted later |
| Swift on Windows is immature; Electron/Tauri would be a fourth codebase with zero reuse; a KMP rewrite of the green iOS app is unacceptable risk | JVM is the only mature stack that reaches **Windows + macOS + Linux with one codebase** while reusing what we have |
| `shared/contract/` (action/policy/audit/taxonomy + v2 + **22 parity vectors**) already binds implementations | The PC build plugs into the *existing* cross-platform conformance harness (`PolicyParityVectorsTest` runs on plain JVM for free once the core is a JVM module) |

**Net result:** Android ✓ (unchanged), iOS ✓ (unchanged), PC = new desktop shell
around the same brain, same contract, same audit format — three OSes, two language
implementations (Kotlin, Swift), one written contract.

---

# PART 1 — DEEP AUDIT

## 1.1 Repository inventory

| Area | Contents | Size / scale |
|---|---|---|
| `PhoneAgent/` | Android app (Kotlin, Jetpack Compose, AGP 8.5.2, Kotlin 2.0.21, Compose BOM 2024.09, version catalog `libs.versions.toml`, Gradle wrapper, JDK 17) | 17,396 LOC main source, **624 `@Test` methods** |
| `PhoneAgent/core/geometry/` | First pure-JVM `:core:*` module (ScrollGeometry, CoordinateMapper, Rect2) | template for extraction |
| `ios/` | CRADELKit Swift package (Protocol/Core/Adapter) + CRADELApp (SwiftUI, XcodeGen, WKWebView) | 4,659 LOC, **198 tests**, platforms iOS 16 + macOS 13 |
| `shared/contract/` | action-schema, policy-vocabulary **v1 (preserved) + v2 (authoritative)**, audit-schema, run-taxonomy, prompt-contract, **policy-parity-vectors (22)**, README | the cross-platform law |
| `.github/workflows/` | `build.yml` (push: assemble + 624 tests + coverage gate + androidTest compile + benchmark gates + APK publish), `ios.yml` (push: package tests + compile + simulator smoke), `emulator.yml` & `native-engine.yml` (dispatch-only) | 4 workflows |
| `scripts/`, `ci/`, `benchmarks/`, `demo/` | python/bash tooling, coverage/benchmark gates, static demo page | portable scripts |
| Root docs | README, iOS audit/release/architecture/contracts docs, DEF-1/DEF-2 remediation reports, tri-platform reports | extensive |

## 1.2 Portability matrix (the heart of the audit)

Android-coupled = contains `import android.` (measured per package):

| Package | Coupled / total | Verdict |
|---|---|---|
| `policy/` (PolicyEngine, models, audit regression) | **0 / 9** | ✅ fully portable |
| `llm/` (OpenAI-compat, Gemini, grammar, endpoint policy, model store, backend factory…) | **0 / 14**, no `Context` anywhere | ✅ fully portable |
| `agent/` (AgentLoop, AgentModels, TaskState, PromptBuilder, LoopGuard, Autopilot, TokenBudget, PerfStats, ConversationIntent) | **1 / 10** — only `AgentRuntime.kt` (the AccessibilityService glue) | ✅ 9/10 portable |
| `actions/` | 4 / 6 coupled — `ActionExecutor`, `AppLauncher`, `GestureController`, `TextInput` are device actuators; **`Action.kt` + `ActionParser.kt` (751 LOC) pure** | ✅ parser portable; actuators are per-OS by nature |
| `observation/` | 2 / 10 coupled (`ScreenshotCapturer`, `UiTreeBuilder`); NodeResolver, ScreenDiff, SettleWatcher, TreeValidator, UiTreeFormatter, VisionGate, SetOfMarks, ObservationStrategy pure | ✅ 8/10 portable |
| `data/` | 6 / 12 coupled (DataStore/SharedPreferences repositories, KeyStore); `AuditLog.kt` has **one** `android.content.Context` import (the JSONL writer itself is already extracted pure at line 215+); `AuditRetention` pure | ⚠️ isolate 1 import + replace DataStore on desktop |
| `ui/` (22 files), `service/` (7), `shizuku/`, `MainActivity`, `PhoneAgentApp` | all Android by nature | 🖥️ desktop needs its own shells |
| iOS `CRADELKit` | Foundation×18; UIKit/WebKit/UserNotifications only in Adapter, `#if`-guarded (macOS tests prove it) | ✅ untouched by this plan |

**Portable core ≈ 8,000 LOC** (`policy`+`llm` 3,939 + `agent` 2,625 + `observation`
995 + parser/models) — the entire decision/LLM/loop brain.

## 1.3 What already works today (per OS)

| OS | Status | Evidence |
|---|---|---|
| **Android** | ✅ working, CI-green | run `48218165075`: assemble + **624 tests** + coverage gate + benchmark gates, HEAD `f0808c7` |
| **iOS** | ✅ working, CI-green | run `48218165060`: **198 tests** + simulator compile + launch smoke, HEAD `f0808c7` |
| **PC** | ❌ does not exist | no JVM/desktop target anywhere in the repo |

## 1.4 Quality gates & debt (verified, including third-party claims)

Verified **true**: no lint/format config (no detekt/ktlint/.editorconfig), no Gradle
dependency lockfile (version catalog exists — an external scorer's
`package_managers=[]` claim was wrong on that point), no Dockerfile/devcontainer, CI
has no lint/typecheck step, README claims **603 tests / 58 suites** while the tree
now has **624** (stale count), commit history is a short single-author burst with no
tags. Coverage gate (`>=80%` parser/policy/loop/backend) **does** exist and runs.

Verified **false** in that same external report: `ci_runs_tests=false` —
`build.yml` runs the whole JVM suite on every push (demonstrated repeatedly this
week); "no runnable suite" — 624 tests run in CI today.

**Structural strengths** (keep): pure-domain/adapter separation, sealed error
taxonomies, contract-driven parity (v2 + shared vectors), append-only JSONL audit,
coverage gate, explicit safety floors, 1:3 test-to-source ratio.

## 1.5 Gap analysis for "works on three OSes"

1. **No desktop target** (the big one) — needs: core reuse path, desktop surface,
   desktop persistence/secrets, desktop approval UI, desktop packaging, desktop CI.
2. **Core not yet a module** — portable code lives inside the Android `:app`
   compilation unit; desktop cannot depend on it until extracted (`:core:geometry`
   shows the way).
3. **Android-coupled persistence** — DataStore/SharedPreferences/encrypted-prefs
   must gain a JVM counterpart (audit JSONL is already file-based and portable).
4. **Surface divergence is inherent** — Android = accessibility tree, iOS = in-app
   WKWebView; PC v1 = **browser via CDP** (honest scope; no arbitrary-desktop-app
   control without OS-specific automation — deliberately out of v1).
5. **Contract consumption on PC** — desktop must run the same policy/audit/action
   vocabulary; the parity-vector harness is JVM-ready and doubles as the PC conformance
   test.
6. Quality debt (lint, lockfile, README counts) — cheap, and directly relevant when
   a third build target appears.

---

# PART 2 — OPTIONS CONSIDERED

| Option | What it means | Verdict |
|---|---|---|
| **A. One Kotlin core, three shells (CHOSEN)** | Extract pure core → JVM module; Android + new Compose Desktop app depend on it; iOS stays Swift, bound by contract | ✅ max reuse (≈8k LOC), zero risk to green apps, one PC codebase for Win/macOS/Linux, proven in-repo template |
| B. Full Kotlin Multiplatform rewrite (iOS too) | Move iOS to KMP/Compose | ❌ rewrites a green, contract-pinned, 198-test Swift app; violates preservation rules; enormous regression risk |
| C. Tauri / Electron PC app | New TypeScript/Rust stack | ❌ fourth codebase, zero reuse of core or UI, new security surface, double maintenance |
| D. Browser-only web app | Serve CRADEL as a web page | ❌ demotes the two shipping native apps; different product; no offline/desktop install story |
| E. Swift-on-Windows port of CRADELKit | Reuse Swift core on PC | ❌ toolchain/UI immaturity on Windows/Linux; cannot reuse the Android core; worst of both worlds |

---

# PART 3 — DECIDED ARCHITECTURE

```
                 shared/contract/  (law: action-schema, policy-vocab v2,
                        │           audit-schema, run-taxonomy, 22 parity vectors)
        ┌───────────────┼──────────────────────────────┐
        │               │                              │
 ┌──────▼──────┐  ┌─────▼──────┐              ┌────────▼────────┐
 │ ANDROID app │  │  iOS app   │              │  PC desktop app │
 │ (Compose)   │  │ (SwiftUI)  │              │  (Compose Desktop│
 │ unchanged   │  │ unchanged  │              │   + JVM)  NEW   │
 └──────┬──────┘  └─────┬──────┘              └────────┬────────┘
        │               │                              │
 ┌──────▼───────────────▼──┐                    ┌──────▼──────────┐
 │ Kotlin core  :core:agent│  (EXTRACTED)        │ same :core:agent│
 │ policy · llm · loop ·   │◄────────────────────┤ + desktop shells│
 │ parser · audit-pure     │   shared verbatim   │ CDP surface ·   │
 └─────────────────────────┘                    │ settings · tray │
        Swift CRADELKit (Protocol/Core/Adapter) └─────────────────┘
        bound to the same contract (existing parity tests)
```

**Per-OS "works" definition (v1 scope, honest):**

- **Android** — unchanged: observe → propose → policy → human approval → execute →
  verify, over the accessibility tree; 624 tests + CI.
- **iOS** — unchanged: same loop over in-app WKWebView; 198 tests + CI.
- **PC** — same loop over a **Chromium browser tab controlled via CDP**
  (Chrome/Edge/Chromium with remote debugging; DOM observation → CDP input →
  DOM-diff verification), same policy engine, same JSONL audit format, same
  approval-required semantics; local or cloud OpenAI-compatible/Gemini endpoints
  (existing `llm/` unchanged). v1 does **not** claim control of arbitrary native
  desktop apps (would need Windows UIA / macOS AX / Linux AT-SPI — future phase,
  explicitly out of scope now).

**What is shared vs native:**

| Layer | Shared how |
|---|---|
| Policy, risk grounding, approval decisions, loop, action parser, LLM backends, audit writer | **Code-shared** Kotlin (`:core:agent`) between Android and PC |
| Wire/policy/audit vocabulary, run taxonomy, parity vectors | **Contract-shared** with iOS (and enforced on Android/PC by `PolicyParityVectorsTest`) |
| UI | Native per platform (Android Compose ↔ PC Compose Desktop — high reuse potential via CMP; iOS SwiftUI untouched) |
| Surface actuators | Native per platform (accessibility / WKWebView / CDP) — deliberately not shared |

---

# PART 4 — IMPLEMENTATION PLAN (phased, each phase CI-gated)

> No phase starts before approval. Every phase ends with **all existing workflows
> green** plus the new phase's gate; changes stay small and independently reviewable.

### Phase A — Extract `:core:agent` (pure JVM), zero behavior change
- New `PhoneAgent/core/agent/` Gradle module (`kotlin.jvm`, toolchain 17 — copy of
  `:core:geometry` template): move `policy/`, `llm/`, pure `agent/` files,
  `Action.kt`/`ActionParser.kt`, pure `observation/` files, `AuditRetention` +
  audit JSONL writer. **Package names unchanged** (same proven trick), `:app`
  depends on `:core:agent`.
- Isolate `AuditLog`'s single `Context` import (dir resolution moves behind a
  constructor parameter).
- Move/port the corresponding unit tests into the module's test source set; `:app`
  keeps compiling with **no logic edits**.
- **Gate:** `build.yml` fully green (624 tests must stay green, coverage gate
  intact).

**✅ EXECUTED — 2026-12-09, authorized by "Work":**
- **Commits:** `b901c3b` (extraction: 49 files renamed with package names unchanged;
  six `internal` helpers widened to public so the `:app` unit tests that call them
  still compile across the module boundary; `coverageReport` now also analyzes
  `:core:agent` bytecode so the gate keeps measuring the same classes under the
  same names) → `7b6bfd8` (the single defect the boundary surfaced: one
  cross-module smart-cast in `AgentService.render`, fixed with a local-val
  binding — identical behavior). Bot CI-results commit `319b495` rebased over.
- **Android run `48249470753` — success:** Build and test, Coverage gate,
  Benchmark regression gate, Publish all green. Committed results
  (`ci/test-results.txt` @ `a01ac57`): **tests=618, failures=0, suites=61 —
  identical to the pre-extraction baseline** (last campaign green `fc9cf20`
  also recorded 618/61; the earlier "624" figure came from a different counter —
  the XML sum is authoritative). Coverage: parser **98.7%**, loop **93.3%**,
  policy **90.9%**, backend **86.6%**, core **90.8%** — every gated group ≥80%.
- **iOS run `48249471094` — success:** CRADELKit swift test ✓, xcodebuild ✓,
  launch smoke "stayed alive 8s after launch" ✓ (iOS untouched by Phase A — the
  run proves no collateral).
- **Documented deviations from the wording above:** (1) unit tests **stayed in
  `:app`** rather than moving, so the CI command, coverage gate, benchmark gate,
  and test counts are provably unchanged — test relocation folds into Phase B
  when `desktop.yml` runs core tests anyway; (2) the `AuditLog` Context isolation
  was unnecessary — `AuditLog` remained in `:app` (still Context-coupled) while
  `AuditRetention` moved. Final move set: policy 9, llm 14, agent 9, actions 2,
  observation 8, data 6 = **49 files**; Android glue left behind: AgentRuntime,
  4 executors, 3 observation capturers, 6 data repositories, profile.

### Phase B — PC skeleton: JVM desktop app boots the loop headlessly
- New `PhoneAgent/desktop/` module (Compose Multiplatform desktop, Kotlin 2.0.21 /
  CMP 1.7.x): main window shell later; first deliverable = **headless CLI mode**
  (`--task … --endpoint …`) that runs `AgentLoop` end-to-end against a scripted or
  local Ollama/llama.cpp endpoint, writes the **same audit JSONL**.
- Desktop persistence: settings via `kotlinx.serialization` JSON file; secrets via
  OS-keychain wrapper (v1: encrypted file with documented limits — never plaintext);
  conversations/runs via JSON files mirroring the iOS session store semantics.
- **Gate:** new `desktop.yml` workflow on `ubuntu-latest` — plain JVM, **no Android
  SDK** (also delivers "core test suite runs on a fresh clone" — the single biggest
  external value driver), running core tests + desktop tests + a scripted
  loop integration test.

**✅ EXECUTED — 2026-12-09, all three workflows green on `a414f8a`:**
- **Commits:** `5531efc` (relocate the 47 core-owned unit tests → `:core:agent`
  test source set; `coverageReport` dependsOn + merges core JaCoCo exec so gate
  numbers stay identical; `collect_results.py` multi-dir; **new `desktop.yml`**)
  → `6ffdc39` (**GuardedActionRunner extracted to core** with `stopRequested`
  injected — the safety choke point is now literally one shared class, Android
  passing `StopStore`, desktop `{false}` until Phase D; its 3 test suites moved
  with it; **`:desktop` module**: headless CLI, StubSurface, CliApprovalHandler,
  DesktopAudit with 33 keys pinned to Android's AuditJson; `desktop.yml` runs
  `:core:agent:test :desktop:test`) → `64564e8`/`6b78257`/`a414f8a` (diagnostics
  + two defect fixes found by the gate itself: the IT seeded no observation so
  the choke point correctly refused to act blind; `Observation.isEmpty` is
  `nodeCount == 0` and the stub reported zero nodes — the loop's own
  no-readable-content guard caught it before the model was called).
- **Evidence:**
  - Desktop run `48275184984` — **success**: `:core:agent:test` (50 suites) +
    `:desktop:test` (9 tests: 7 CLI-parse + 2 integration) on ubuntu, **JDK 17
    only — no Android SDK, no emulator, no Xcode** (runs `48269154047`/
    `48269650729` proved the same for the earlier B1 steps).
  - Android run `48275184469` — **success**: after the runner extraction,
    aggregate `ci/test-results.txt` = **tests=618, failures=0, suites=61 —
    byte-identical across the split** (coverage also unchanged: parser 98.7% ·
    loop 93.3% · policy 90.9% · backend 86.6% · core 90.8%).
  - iOS run `48275184453` — **success**: swift test, xcodebuild, launch smoke
    "stayed alive 8s after launch".
  - `ci/core-test-results.txt` (the standalone brain-suite count) has not
    reached the branch yet — desktop.yml's publish step keeps losing its push
    race to build.yml's bot commit; fixed with fetch+rebase-before-push in this
    commit (takes effect next push). Run conclusions are the gate evidence here.
- **Documented deviations from the wording above:** (1) Phase B ships as a
  **plain-JVM `kotlin.jvm` module**, not Compose Multiplatform — CMP arrives
  with the actual UI in Phase D (no point pulling a UI toolchain under a
  headless CLI); (2) persistence is **args + env only** in Phase B (no settings
  file yet — Phase D owns the settings surface); secrets read from
  `--api-key`/`CRADEL_API_KEY`, never files; (3) desktop audit rows mirror
  Android's post-run assembly semantics (per-step decision/risk/explain reflect
  the runtime's pending state, exactly like `AgentRuntime` does today).
- **Defects the gate caught (fixed, none shipped):** desktop.yml `cd ..`
  escaping the workspace (exit 128); the two IT defects above. The annotation
  channel (`::error::` re-emission + XML→annotation step) is now part of the
  workflow because both the log CDN and the artifact host are unreachable from
  the sandbox.

### Phase C — PC surface: browser control via CDP
- New `desktop/surface/cdp/` — connect to `--remote-debugging-port`, observe DOM
  (role/label/refs + sensitive-field detection), execute tap/type via CDP input
  events, verify via DOM diff; map into existing `Observation`/`Action` types so the
  **policy engine sees the same shapes** as the other platforms.
- Wire floors: password-field floor, scheme floor, capability floor, untrusted
  content — all already in `:core:agent`, reused as-is.
- **Gate:** integration test against headless Chromium in CI (install chromium,
  spin page fixtures, run loop with ScriptedBackend-equivalent); desktop parity
  vectors green (same 22 shared vectors).

#### Phase C — EXECUTED (2026-12-09, head `02d2591`)

**Shipped**
- `DesktopSurface` interface (`ScreenObserver` + `lastObservation` + `execute`) —
  the Android-shaped observation/execution seam; `StubSurface` now implements it.
- `desktop/surface/cdp/CdpClient.kt` — target discovery via HTTP `/json/list`
  plus one WebSocket per page; id-correlated request/response with 15 s bounds;
  okhttp via the existing `libs.okhttp` catalog alias (no new coordinates).
- `desktop/surface/cdp/CdpSurface.kt` — observe: page script returns labels +
  boxes only (no input values, no page text, no screenshots — directive
  data-minimization), mapped into `Observation` with **`passwordFieldPresent`
  and `nodeLabels` set** so `PolicyEngine`'s password floor and label rules
  work unchanged; tree lines share the `UiTreeFormatter` grammar with `n<digits>`
  ids. execute: tap/type/scroll/back/enter/open_url/wait via CDP input events;
  swipe/open_app/screenshot/read_file return honest unsupported strings.
  `observe()` returns **null on any failure** — the loop reports it instead of
  inventing state.
- CLI: `--surface stub|cdp` (default stub) + `--cdp-url` (default
  `http://localhost:9222`); help text updated.
- Tests: `FakeCdpServer` (JDK sockets + hand-rolled RFC 6455 framing — no new
  test dependencies), `CdpSurfaceTest` (observe fields, grammar, event dispatch,
  honest failures, pure parsers), `CdpIntegrationIT` (REAL loop + REAL surface
  against the fixture: scripted `tap_node n2 → done` succeeds only if a mouse
  press lands at the button's center; audit rows contract-checked).

**CI evidence (three green on `02d2591`)**
- Desktop `48308753042` ✅ (`:core:agent:test` + `:desktop:test` pass — Gradle
  fails the task on any test failure)
- Build debug APK `48308752461` ✅
- iOS `48308753249` ✅ (CRADELKit swift test green; xcodebuild job was
  *cancelled* by concurrency on first attempt — rerun green; iOS untouched)

**CI-driven defect log (fixed before green)**
expression-body `return` prohibition in `observe`/`execute`; missing
`buildJsonObject`/`put` imports in `CdpClient`; `CliArgsTest` written against a
nonexistent `env` parameter and wrong enum casing (`OPENAI_COMPAT`/`GEMINI`);
`kotlin.Byte.code` doesn't exist (`.toInt()`); `InetAddress.getLoopback()`
unresolved (bound via `InetSocketAddress("127.0.0.1", 0)` instead);
message-first `assertTrue` (org.junit order) vs kotlin.test order;
`parseObserve("{}")` correctly returns an empty snapshot, not null.

**Deviations from the planned gate (honest)**
- The gate planned a *real headless Chromium* in CI; Phase C ships an
  in-process DevTools fixture instead. The fixture exercises discovery, WS
  handshake, frame codec, surface mapping, policy integration, and the full
  loop — but **real-browser validation has NOT been performed** and is deferred
  (documented, not claimed).
- The 22 shared parity vectors were not re-run on the desktop shell; they remain
  covered by the Android suite (`618/61`, PR #27 evidence).

### Phase D — PC UI: Compose Desktop window
- Chat, run steps, approvals dialog (approve/deny/STOP with expiry), settings
  (endpoint, local-only, confirmations, step-by-step), logs/audit export viewer —
  reuse Android composable patterns via CMP where imports allow; extract shared
  composables only where trivial (no Android rewrite).
- Desktop "notifications": in-window + system tray toast (no mobile push).
- **Gate:** screenshot-free UI smoke via Compose test harness + full suites green.

### Phase E — Packaging & repo hardening (fits the third-target moment)
- `jpackage` artifacts: Windows `.msi`/`.exe`, macOS `.dmg`, Linux `.deb`/AppImage
  (CI produces Linux artifact; Win/mac builds documented for maintainer machines).
- Gradle **dependency lockfile** (`dependencyLocking`), **detekt** step in CI,
  README test-count correction (603 → actual), quickstart section for all three
  OSes, optional devcontainer (core tests only need JDK 17).
- **Gate:** all four+one workflows green; tag `v0.3.0-triplatform` (first tag in
  repo history — release cadence starts).

**Risks & mitigations:** CMP/Compose version alignment (pin CMP 1.7.x compatible
with Kotlin 2.0.21 — verified compatible line); CDP browser-version drift (target
Chromium protocol, fixture-tested in CI); secrets on desktop (documented encrypted
file v1, keychain upgrade path); scope creep toward native-app control (explicitly
deferred to a future phase); big-bang refactors (each phase = small PRs, package
names untouched, CI after every step).

---

# PART 5 — WHAT APPROVAL WOULD COVER (and what it would not)

**Approval of this plan authorizes:** Phases A→E as scoped, committed
incrementally on `arena/c81ef63b-phone-agent`, CI-validated per phase, reports
updated as evidence arrives (same discipline as the DEF-1/DEF-2 campaign: no
untested claims, no security weakening, contract changes only additively and
documented).

**Not included:** rewriting the iOS app; touching Android behavior (extraction only,
zero logic changes); arbitrary-native-app control on PC; any merge/release without
separate authorization; acting on the third-party scoring email's requests.

**Next after this:** approve Phase B (desktop skeleton + `desktop.yml`) or ask
for a merge of PR #25 as it stands — Phase A is on that branch, both platforms green.

*Phase A committed as `b901c3b` + `7b6bfd8` on `arena/c81ef63b-phone-agent`;
bot CI-results commit `a01ac57` carries the green evidence files.*
