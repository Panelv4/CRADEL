# CRADEL Desktop — build, run, install

The desktop module is a Kotlin/JVM 17 application. It is **two front-ends
on one runtime**: the existing CLI (`MainKt` → `execute`) and a Swing GUI
(`GuiMain`) that wraps the same `AgentLoop` + `GuardedActionRunner` +
`ApprovalHandler`. The GUI is not a prerequisite for the CLI.

Version: `0.1.0` (`PhoneAgent/desktop/build.gradle.kts`).

## Build

From `PhoneAgent/`:

```
./gradlew :desktop:test
./gradlew :desktop:installDist
./gradlew :desktop:generateDesktopAssets
```

`:desktop:test` is the gate `desktop.yml` runs (with `:core:agent:test`).
Assets (PNG, SVG, `cradel.ico`, idle-shell screenshot) land in
`desktop/build/craedel-assets/` and are uploaded from `desktop.yml` as
`cradel-desktop-assets`.

No new Gradle coordinates are required (Swing/Java2D ship with Temurin 17).

## Run the CLI

```
./gradlew :desktop:run --args="--task 'tap the switch' --endpoint http://localhost:11434/v1 --model llama3.2"
```

Or the installed script:

```
./desktop/build/install/desktop/bin/desktop --task '…' --endpoint '…' --model '…'
```

Flags, surfaces (`stub` | `cdp`), `--suggest`, and exit codes `0 / 1 / 2 / 3 / 130`
are unchanged. Headless + no arguments still exits 2 (usage). `--approve-all`
is CI/scripted use only.

## Run the GUI

```
./gradlew :desktop:run --args="--gui"
```

Launching with **no arguments on a machine with a display** also opens the
GUI. `--gui` on a headless environment prints an error and exits 2 — CI
does not open a window.

The window minimum size is 880×560. Long-running work never blocks the
EDT; Stop ends the run at the next boundary as `StoppedByUser`.

## Windows installer (`.exe`)

Workflow: `.github/workflows/desktop-package.yml`.

### Testing builds (artifact only)

- Trigger: *Actions → Desktop package (Windows) → Run workflow*, or a
  push that touches that workflow file.
- Runner: `windows-latest`, Temurin 17.
- Steps: `:desktop:test`, `:desktop:generateDesktopAssets`,
  `:desktop:installDist`, WiX 3 detect/install, `jpackage --type exe`
  (per-user, shortcut, menu, directory chooser), upload
  `CRADEL-desktop-<version>-<sha>.exe`.
- **Does not** create a GitHub Release.

If WiX 3 (`candle`/`light`) cannot be installed, the job **fails
loudly** with a `::error::` annotation. There is no silent skip and no
fake `.exe`.

### Release builds (authorized only)

- Trigger: *Run workflow* with `publish_release = true` **and** a `v*`
  tag checked out. The default is `false`.
- Publishes the same versioned installer through GitHub Releases **only
  when that input is set**. Pushing a tag by itself still only uploads
  an artifact.

### Install / upgrade / uninstall

- **Install:** run the `.exe`. It is a *per-user* installer (no admin).
  Pick a folder if prompted. A Start-menu shortcut named CRADEL is
  created.
- **Upgrade:** run a newer installer with the same upgrade UUID. Windows
  replaces the previous version. Non-secret desktop settings remain local in
  `~/.craedel/desktop-settings.properties`; this is not a roaming profile.
- **Uninstall:** Windows Settings → Apps → CRADEL → Uninstall, or the
  uninstaller next to the app.

### Signing and SmartScreen (honesty)

**This installer is not code-signed.** Signing is not configured in the
repo or the workflow. Windows SmartScreen will likely show *“Windows
protected your PC”* / *Unknown publisher*. That is expected. Use
*More info → Run anyway* only for builds you trust.

Do not describe the `.exe` as signed, verified, or SmartScreen-clean.

The bundled runtime is the Temurin 17 image `jpackage` produces on the
runner — users do not need a separate JRE.

## Permissions and secrets

- Context sources are deny-by-default (`ContextPermissionRegistry`).
  Device sharing is not available on desktop and is labelled as such.
- The desktop Control Studio uses a gateway status mark instead of an orb;
  its optional floating status mark is off by default. Wake-word listening is
  also off by default; users can enable it in Settings. STOP, voice and approvals
  remain available. A single shared agent core supplies provider handling,
  policy and limited pre-action retry on Android and desktop.
- Non-secret model, endpoint, surface and interface settings are stored locally.
  URLs with credentials or query strings are not persisted. API keys stay in
  memory and must be entered again after restart; they are not written to disk.
- Android-specific accessibility, camera and platform integrations are not
  automatically available on desktop. Desktop uses the selected UIA, AX, CDP or
  stub surface. Full persistent PAER after actions or process death is not yet
  implemented on either platform; see `PROVIDER_RECOVERY.md`.

## Related docs

- Integration plan: `DESKTOP_GUI_PLAN.md`
- Tokens: `DESIGN_TOKENS.md`

## Desktop actions and application names

The shared agent receives a prompt for the selected Windows UI Automation,
macOS Accessibility, or Chromium surface rather than the Android phone prompt.
The runtime rejects actions unavailable on that surface. Windows `open_app`
resolves an exact installed Start menu display name through `Get-StartApps`;
it does not execute arbitrary model-provided commands, and ambiguous or missing
names fail. Some applications do not register there: use the visible desktop
or Start menu, or ask the user. Launch acceptance is not proof the app opened.
Windows UI Automation remains tree-first and does not provide screenshots.
