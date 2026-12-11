# CRADEL Desktop GUI — Phase 7 acceptance report

Date: 2026-12-10. Branch `arena/c81ef63b-phone-agent`, head `917d53c`.
**PR #28 is not merged. No GitHub Release was published.** The Windows
installer is **unsigned**.

This is not a mockup. The GUI drives the existing `AgentLoop` +
`GuardedActionRunner` + `ApprovalHandler`. There is no second agent.

## Architecture

```
Main.kt
  ├─ --gui | (no args + display) → GuiMain (Swing, EDT)
  │         AgentRunController ── AgentLoop
  │              │                 GuardedActionRunner
  │              │                 ApprovalPresenter (deny default)
  │              └─ StateFlows → DesktopGuiPanel (orb, log, tabs)
  └─ existing flags → CliArgs.parse → execute()   # unchanged
```

UI state (drafts, tabs, reduced-motion checkbox) lives in the panels.
Execution state lives in the controller / loop. Long work runs on
`Dispatchers.Default`; the EDT only observes.

## Changed-file inventory (GUI work)

New `dev.phoneagent.desktop.gui` package, additive `Main.kt` dispatch,
`desktop.yml` asset upload, `desktop-package.yml`, docs.

| Area | Files |
|---|---|
| Runtime binding | `AgentRunController.kt`, `GuiModels.kt`, `ApprovalPresenter.kt`, `GuiSettingsStore.kt` |
| Shell | `GuiMain.kt`, `DesktopGuiPanel.kt`, `Theme.kt` |
| Orb / logo | `OrbState.kt`, `OrbPanel.kt`, `LogoRenderer.kt`, `IcoWriter.kt`, `AssetGen.kt` |
| Phase 2 panes | `ActivityPanel.kt`, `SuggestionsPanel.kt`, `PermissionsPanel.kt`, `SettingsPanel.kt` |
| Tests | `AgentRunControllerTest`, `OrbStateTest`, `Phase2PanelsTest`, `LogoRendererTest` |
| Build | `desktop/build.gradle.kts` (`generateDesktopAssets`, version `0.1.0`) |
| CI | `.github/workflows/desktop.yml` (assets), `desktop-package.yml` |
| Docs | `DESKTOP_GUI_PLAN.md`, `DESIGN_TOKENS.md`, `DESKTOP.md`, this file |

CLI, policy, Android, and iOS application code were not rewritten.

## Build and test results

| Gate | Run | Result |
|---|---|---|
| Desktop (`:core:agent:test :desktop:test` + assets) | [48492437460](https://github.com/Panelv4/CRADEL/actions/runs/48492437460) | success (~1m19s) |
| Android debug APK | [48492437528](https://github.com/Panelv4/CRADEL/actions/runs/48492437528) | success (~1m15s) |
| iOS (swift + xcodebuild + launch smoke) | [48492437576](https://github.com/Panelv4/CRADEL/actions/runs/48492437576) | success |
| Windows jpackage `.exe` | [48492437685](https://github.com/Panelv4/CRADEL/actions/runs/48492437685) | success (~2m53s); release job skipped |

Earlier checkpoints: Phase 1 `694efd1` 3-green
([Desktop](https://github.com/Panelv4/CRADEL/actions/runs/48488609321),
[Android](https://github.com/Panelv4/CRADEL/actions/runs/48488609303),
[iOS](https://github.com/Panelv4/CRADEL/actions/runs/48488609292));
Phase 2 `a0a3eb9` Desktop/Android green, iOS green on
[48490419326](https://github.com/Panelv4/CRADEL/actions/runs/48490419326);
Phase 3 `7460de7` Desktop
[48491822453](https://github.com/Panelv4/CRADEL/actions/runs/48491822453)
(includes `cradel-desktop-assets`) and Android green, iOS green on
[48491822624](https://github.com/Panelv4/CRADEL/actions/runs/48491822624).

No local JVM in this environment — compile/test evidence is CI only.
Tests that need a display never construct `JFrame` / `JOptionPane`.

### Phase 6 sweep (what was actually run)

| Item | How | Result |
|---|---|---|
| GUI construct / shutdown | `Phase2PanelsTest`, `AgentRunControllerTest` | pass on CI |
| Agent init + task | scripted `AgentLoop` via controller | Success + audit |
| Approvals | fake presenter grant/deny | deny blocks stub; grant executes |
| STOP | hanging backend + `stop()` | `StoppedByUser`, exit 130 |
| Backend failure | throwing backend | Failed / GuiPhase.Failed |
| Suggestions | `handle("accept")` with empty focus | prepares nothing; no execute callback |
| Permissions | real `ContextPermissionRegistry` | grant/revoke |
| Secrets | settings apply | key not on model line |
| Orb sync | `orbStateOf` exhaustive + offscreen paint | pass |
| Reduced motion | static pose, timer not required | pass |
| Logo/ICO/SVG/screenshot | `AssetGen.generate` | required files non-empty |
| CLI flags | existing `CliArgsTest` / `DesktopLoopIT` | pass |
| Android / iOS | existing workflows | green on `917d53c` |
| Packaging | `desktop-package.yml` | `.exe` uploaded |
| Fresh Windows install | **not run** | see limitations |
| Live cloud/local model from GUI | **not run** (scripted backend) | see limitations |

## GUI screenshots / logo previews

Offscreen renders from `:desktop:generateDesktopAssets` (no fabricated
activity): artifact **`cradel-desktop-assets`** on
[Desktop run 48491822453](https://github.com/Panelv4/CRADEL/actions/runs/48491822453).

Contains `logo-primary-*.png`, `logo-orb-*.png`, `logo-mono-*.png`,
`icon-*.png`, `cradel.ico`, `logo-*.svg`, `orb-state-*.png` (one still
per real `OrbState`), `gui-shell-idle.png`.

The sandbox cannot pull the Actions artifact CDN, so the images are not
inlined here. Download them from that run.

## Windows `.exe`

- Workflow: [Desktop package (Windows) 48492437685](https://github.com/Panelv4/CRADEL/actions/runs/48492437685)
- Artifact name: **`CRADEL-desktop-0.1.0-917d53c.exe`** (~54.8 MB)
- Artifact id: `16375690831`
- Runtime: Temurin 17 bundled by jpackage (no separate JRE)
- **Unsigned.** SmartScreen will warn. Signing is not configured.
- GitHub Release job did **not** run (`publish_release` default false).

Install / upgrade / uninstall: `PhoneAgent/docs/DESKTOP.md`.

## AC evidence

| AC | Met? | Evidence |
|---|---|---|
| 1 GUI launches | Yes, with caveat | `GuiMain.launch` on `--gui` / no-args+display; tests construct the panel headless. A real interactive window was not opened in this sandbox (no display). |
| 2 Agent works through GUI | Yes (scripted) | `AgentRunController` → same `AgentLoop`; success/deny/grant/STOP tests |
| 3 CLI still works | Yes | `CliArgs.parse` untouched; `--gui` intercepted before parse; existing CLI tests green |
| 4 Suggestions/approvals safety | Yes | Deny default; accept = `PreparedProposal` only; execute plan starts a new guarded run |
| 5 Orb reflects real states | Yes | `orbStateOf` unit tests; live approval always wins |
| 6 Logo/assets integrated | Yes | `LogoRenderer` paints the live orb and window icons; AssetGen on CI |
| 7 Usable at window sizes | Partial | min 880×560, default 1280×800, split pane; not pixel-tested on a display |
| 8 Windows `.exe` builds | Yes | jpackage succeeded |
| 9 Artifact downloadable | Yes | `CRADEL-desktop-0.1.0-917d53c.exe` on run 48492437685 |
| 10 Android/iOS green | Yes | runs above on `917d53c` |
| 11 Nothing silently removed | Yes | additive GUI; CLI flags/exits preserved |
| 12 Docs | Yes | `DESKTOP.md`, `DESIGN_TOKENS.md`, `DESKTOP_GUI_PLAN.md` |

## Known limitations

- No interactive GUI session in this environment (headless).
- No fresh install of the `.exe` on a physical Windows PC.
- Installer is unsigned; SmartScreen will flag it.
- Suggestion Refresh uses `PipelineInput(nowMs=…)` only — the same
  pipeline as the CLI, not a fake feed, but the GUI does not yet push
  live browser/workspace records until those permissions are granted
  and a later pass wires providers into `step`.
- Android remains ember; iOS has no custom palette. Convergence needs
  a separate approval (directive).
- `publish_release=true` is wired to **refuse** publishing until
  authorization is given.

## Remaining work

- Explicit authorization to merge PR #28 / publish a Release / sign.
- A human Windows install pass (install, launch `--gui`, uninstall).
- Optional: richer `PipelineInput` for the suggestions tab; code signing
  once a certificate exists; approved mobile identity pass.

## How to run

See `PhoneAgent/docs/DESKTOP.md`. Short form:

```
cd PhoneAgent
./gradlew :desktop:run --args="--gui"
./gradlew :desktop:run --args="--task '…' --endpoint '…' --model '…'"
```
