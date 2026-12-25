# CRADEL Desktop GUI — Phase 0 reconnaissance & integration plan

Status: **recon complete — this document records the integration points before
implementation** (directive: "Document the proposed integration points before
implementation"). Living doc: each phase appends its checkpoint.

## 1. What exists today (verified in source, not assumed)

| Area | Finding |
|---|---|
| Desktop stack | Kotlin/JVM 17, Gradle `application` plugin, mainClass `dev.phoneagent.desktop.MainKt`, headless CLI (`Main.kt` → `execute(CliConfig)`), pure-JVM module deps (`:core:agent`, `:core:geometry`, kotlinx-serialization/coroutines, okhttp). |
| GUI frameworks in repo | **None.** No `javax.swing`, `javafx`, or Compose-Desktop references anywhere in `PhoneAgent/`. The desktop `build.gradle.kts` comments anticipated "Compose Multiplatform in Phase D", but the version catalog contains **no** Compose-Multiplatform/JavaFX coordinates — only Android-Compose artifacts (unusable on JVM desktop) and the `kotlin-compose` Android plugin. |
| Dependency policy | Standing rule: **no new Gradle dependencies beyond existing version-catalog aliases.** ⇒ The only compliant GUI toolkit is the JDK-bundled **Swing + Java2D** (zero new coordinates). |
| Entry point | `Main.kt`: `CliArgs.parse` (flags `--task/--endpoint/--model/--protocol/--api-key/--max-steps/--audit-dir/--surface/--cdp-url/--suggest/--dry-run/--approve-all/-h`), exit codes 0/1/2/3/130. Tests call `CliArgs.parse`/`execute` directly (`CliArgsTest`, `DesktopLoopIT`). |
| Agent runtime | `AgentLoop(backend, observer, runner, config, screenBudgetChars?, options)`; `loop.state: StateFlow<RunSnapshot>`; `suspend run(): RunOutcome`. `RunStatus`: IDLE, RUNNING, AWAITING_MODEL, ACTING, PAUSED, DONE, FAILED, STOPPED, RECOVERING, TIMED_OUT, UNVERIFIED, INTERRUPTED, AWAITING_INPUT. |
| Stop semantics | `AgentLoopOptions.stopRequested: () -> Boolean` (STOP vs INTERRUPTED at `finishStopped`) **and** `GuardedActionRunner(stopRequested=…)` (cancels before approval/execute). CLI wires only the runner today and comments "desktop STOP surface arrives with the Phase D UI". GUI must wire **both** to one flag. |
| Approval flow | `fun interface ApprovalHandler { suspend fun request(risk, reason, detail): Boolean }`; `GuardedActionRunner` performs authority begin→decide→claim around it (single-use, fingerprint-bound). GUI supplies a dialog-backed handler — **no semantic changes**. |
| Model config | `createBackend(protocol, baseUrl, apiKey, modelName, localOnly, grammar, schemaEnabled, toolCallsEnabled)` — cloud (OpenAI-compat) and local (same endpoint style, e.g. llama.cpp) already supported; `AppPolicyEngine.configure(PolicyEngine.PolicyConfig())` at run start. |
| Suggestions | `buildPipeline(permissions, logDir)` → `SuggestionSurfaceController(pipeline)`; `suspend step(PipelineInput): SurfaceTurn`; `handle(line: String): CommandResponse` parses the text commands (`accept|dismiss|defer|evidence|why|follow-up|pause|resume|mute|unmute|list|help`); `PreparedProposal.requiresApproval=true` always (AC5). `SuggestionView.render*` provides pinned wording. |
| Context/permissions | `ContextPermissionRegistry` (`set/get/revoke/isPermitted`; missing = denied); providers `TaskStateProvider`, `CdpBrowserProvider` (opt-in), `WorkspaceProvider` (explicit root). |
| Audit/log | `DesktopAudit.stepLine/endLine/write` (JSONL), `suggestions.jsonl` from the pipeline; stdout logging in CLI. |
| CI | 5 workflows: `desktop.yml` (ubuntu, JDK17, `:core:agent:test :desktop:test`), `build.yml` (Android build/tests + coverage gate), `ios.yml` (swift tests + xcodebuild + launch smoke), `emulator.yml` + `native-engine.yml` (workflow_dispatch only). No packaging workflow exists yet. |
| Existing visual identity | Android: Compose Material3, **ember palette** (ink `#080705`, amber `#FFA13B`/`#FF9D36`, gold `#FFD179`), launcher mark = "phone outline + ember core + orbital ring" (vector `ic_launcher_foreground.xml`), floating orb overlay rotates10 s/rev in ember colors. iOS: no custom color assets (SF Symbols). |
| Design-doc assets | README, `../../docs/audits/CRADEL_TRIPLATFORM_AUDIT_AND_PLAN.md`, `../../docs/audits/PROACTIVE_INTELLIGENCE_PLAN.md`, `PhoneAgent/docs/*`. |

## 2. Decisions (with rationale)

1. **Toolkit: Swing + Java2D.** Only option under the no-new-deps rule;
   mature, ships with Temurin 17, fully scriptable offscreen for headless CI
   tests and screenshots (lightweight components paint to `BufferedImage`
   without a display; tests never construct `JFrame`/dialogs).
2. **One runtime, two front-ends.** `AgentRunController` wraps the *same*
   `AgentLoop` + `GuardedActionRunner` + `ApprovalHandler` the CLI uses. No
   second agent implementation. CLI entry stays byte-compatible for all
   existing flags/tests; GUI is entered only via `--gui` or by launching the
   packaged app with **no arguments on a machine with a display**
   (headless + no args ⇒ existing usage/exit-2 path, so CI behavior is
   unchanged).
3. **Threading rule.** Agent execution runs on a background coroutine
   (`Dispatchers.Default`); `loop.state` is collected there and marshalled to
   the EDT with `SwingUtilities.invokeLater`. UI state (drafts, tabs, panel
   selection, settings form) lives in the GUI layer only — never inside the
   loop/controller execution state.
4. **Approvals.** `ApprovalPresenter` interface (suspend) injected into the
   controller; Swing implementation shows a modal dialog on the EDT
   (default focus = Deny); tests inject a fake. Ledger/authority semantics
   untouched.
5. **Suggestions in the GUI** drive the existing controller through its
   text-command protocol (`handle("accept <id>")` …) — identical code path as
   the terminal REPL. Accept ⇒ `PreparedProposal` review dialog ⇒ only after
   explicit human approval does the GUI launch an agent run whose task is the
   proposal plan — execution still passes through `GuardedActionRunner`
   per-action approvals. Nothing auto-runs.
6. **Visual identity.** This assignment specifies the CRADEL desktop
   identity: deep charcoal/near-black, restrained cyan/electric-blue/violet,
   neural-orbit orb. Android's ember palette is **documented as the current
   mobile identity and left untouched** (directive: no mobile rewrites
   without approval); Phase 4 tokens define the shared CRADEL system plus the
   legacy ember tokens so convergence can be approved later.
7. **Assets from one source.** `LogoRenderer`/`OrbRenderer` (Java2D) are the
   live source of truth; `AssetGen` (same module) exports PNG sets + a
   Windows `.ico` from the same geometry via a Gradle-invoked main, so the
   packaging workflow never hand-maintains icons. Screenshots for the report
   are produced by an offscreen render main (CI artifact) — no fabricated
   images.

## 3. Integration points (GUI piece → existing API)

| GUI area | Binds to | Notes |
|---|---|---|
| Entry | `Main.main` dispatch → `gui.GuiMain` | additive; `CliArgs.parse` unchanged |
| Run start/stop | `AgentLoop.run()`, `AgentLoopOptions.stopRequested`, `GuardedActionRunner.stopRequested` | one `AtomicBoolean` feeds both |
| Status/orb | `loop.state: StateFlow<RunSnapshot>` | `RunStatus` → `OrbState` mapper (pure, tested) |
| Approvals | `ApprovalHandler` → `ApprovalPresenter` | dialog on EDT; deny-by-default focus |
| Model settings | `createBackend(...)`, `ProviderProtocol` | API key stays in memory/env — never logged, never rendered |
| Permissions | `ContextPermissionRegistry` set/revoke/list via `get` | plus honest "not available on desktop" for device sharing |
| Browser/workspace status | surface type (`CdpSurface`/`StubSurface`), `WorkspaceProvider` | reflect real configuration |
| Suggestions | `SuggestionSurfaceController.step/handle`, `SuggestionView` | same command strings as REPL |
| Activity/steps | `RunSnapshot.steps`, `lastError`, `lastThought`, metrics | real records only — no simulated progress |
| Audit | `DesktopAudit.write`, `suggestions.jsonl` | paths shown in diagnostics |
| Orb animation | Java2D + `javax.swing.Timer`, paused when hidden / reduced-motion | states: IDLE/THINKING/WORKING/AWAITING_APPROVAL/COMPLETED/ERROR/PAUSED |

## 4. Phase mapping (checkpoints = pushes)

- **Phase 1** — ✅ COMPLETE (`694efd1`). Entry dispatch, `AgentRunController`
  (+ tests), minimal shell (task input, run/stop, live status/log). 3-green
  CI: Desktop [48488609321](https://github.com/Panelv4/CRADEL/actions/runs/48488609321),
  Build [48488609303](https://github.com/Panelv4/CRADEL/actions/runs/48488609303),
  iOS [48488609292](https://github.com/Panelv4/CRADEL/actions/runs/48488609292).
- **Phase 2** — ✅ COMPLETE (`a0a3eb9`). Workspace, orb, activity,
  suggestions, permissions, settings.
- **Phase 3** — ✅ COMPLETE (`7460de7`). `LogoRenderer` + AssetGen
  PNG/ICO/SVG + offscreen screenshot; reduced-motion static pose.
  Assets: [48491822453](https://github.com/Panelv4/CRADEL/actions/runs/48491822453).
- **Phase 4** — ✅ COMPLETE (`551fea0`). `DESIGN_TOKENS.md` (desktop
  cyan identity + legacy Android ember; no mobile rewrite).
- **Phase 5** — ✅ COMPLETE (`917d53c`). `desktop-package.yml` produced
  unsigned `CRADEL-desktop-0.1.0-917d53c.exe`
  ([48492437685](https://github.com/Panelv4/CRADEL/actions/runs/48492437685)).
  Release job skipped (not authorized).
- **Phase 6** — ✅ COMPLETE on `917d53c` (Desktop/Android/iOS + packaging
  green). Fresh Windows install not run (no Windows PC in this environment).
- **Phase 7** — ✅ report in `GUI_ACCEPTANCE.md` (AC1–AC12). Merge / Release
  still not authorized.

## 5. Risks & mitigations

- **No local JVM in this environment** → all compile/test evidence comes
  from CI (`desktop.yml` ≈ 90 s); mitigated by small pushes and conservative
  API use (signatures above were read from source).
- **Headless CI** → tests render panels offscreen; no `JFrame`, no dialogs
  (presenter faked).
- **jpackage `--type exe` needs WiX on the runner** → Phase 5 workflow
  detects WiX and fails loudly with an annotation if absent (never claims a
  signed installer; signing not configured ⇒ documented as unsigned).

## 6. Phase 1 checkpoint — ✅ COMPLETE (2026-12-10)

Head `694efd1`. One runtime, two front-ends: `AgentRunController` wraps the
existing `AgentLoop` + `GuardedActionRunner` + `ApprovalHandler`. CLI flags
and exit codes are unchanged (`CliArgs.parse` is not called when `--gui` is
present, or when there are no args on a machine with a display). Headless
no-args still exits 2.

| File | Role |
|---|---|
| `gui/GuiModels.kt` | `GuiRunSettings` / `GuiPhase` / `ApprovalPrompt` / `ActivityEvent` (no Swing) |
| `gui/ApprovalPresenter.kt` | suspend seam; DenyAll; Swing dialog (Deny focus, cancel→deny) |
| `gui/AgentRunController.kt` | run/stop, StateFlows, audit mirroring CLI `execute()` |
| `gui/Theme.kt` | charcoal/cyan/electric-blue/violet tokens |
| `gui/DesktopGuiPanel.kt` | header + log + task/Run/Stop + status (no JFrame) |
| `gui/GuiMain.kt` | EDT launch; close → shutdown |
| `Main.kt` | additive `--gui` dispatch |
| `gui/AgentRunControllerTest.kt` | scripted backend: success, approve, deny, STOP→StoppedByUser, backend failure, headless panel |

Evidence: Desktop / Build / iOS all green on that push (links in §4). Tests
never construct a `JFrame` or a real approval dialog.

Next: Phase 2 — orb, activity, suggestions, permissions, settings panels.
