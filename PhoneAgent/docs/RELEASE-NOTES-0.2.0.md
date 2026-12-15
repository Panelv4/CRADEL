# CRADEL 0.2.0 — desktop

Hands-free desktop agent from branch `arena/c81ef63b-phone-agent`.

## Downloads

| File | What |
|---|---|
| **CRADEL-desktop-0.2.0.exe** | Windows per-user installer (jpackage, Temurin 17 bundled). Unsigned. |

The installer filename from CI may include a git SHA (`CRADEL-desktop-0.2.0-<sha>.exe`). Same app.

## What's new

- **Wake word:** say **“CRADEL do …”** (Hey Google style). Mic stays on while wake listening is enabled. Talk / Ctrl+Space remain fallback.
- **Windows UI Automation** (`--surface uia`, GUI default on Windows): native apps, tree-first, same `n0 Button "Save"` grammar as the phone. Not a screenshot loop.
- **macOS Accessibility** (`--surface ax`): System Events UI tree. Not Skydive live video.
- **Natural TTS:** picks a non-robotic installed SAPI voice (not David/Zira).
- **Life tab — Absorb:** writes `user.md` from Desktop / Documents / Downloads **names only** (not the whole disk, not passwords). `tasks.md` logs each run as done / not done.
- **Daily apps:** Gmail identity, Canvas token (in memory), one-click Gmail / Calendar / Drive / WhatsApp / Notion.
- Fast/Fastest pacing, Steer, Esc Esc, live HUD (from 0.1.x Live Drive).

## Windows

1. Download the `.exe` and run it (per-user, no admin).
2. **Not code-signed.** SmartScreen will likely warn. *More info → Run anyway* only if you trust this build.
3. Launch **CRADEL**. Say **“CRADEL do open notepad”**, or type a task and Run.
4. Settings → Surface = **uia**. Life → Absorb after you connect Gmail/Canvas if you want memory.
5. Uninstall: Settings → Apps → CRADEL.

## Phone (same branch, not a new tag)

The Android app now shares the 0.2.0 daily-life contract:

- Tap the mic or orb, then say **“CRADEL do …”** (mic stays **off** until you tap).
- Natural on-device TTS (Pico / compact voices scored out).
- Life tab **Absorb**: Downloads / Documents / DCIM **names only**. `tasks.md` on each run.
- Gmail identity + Canvas token in memory (never `user.md`). Daily-app buttons.

No second desktop tag. No live video.

## Not in this cut

- No live desktop video into a frontier model (Skydive’s Screen Recording stream).
- No macOS `.dmg` installer yet (`ax` surface is in the JVM app).
- No production code signing. Not a Store app.

Source: https://github.com/Panelv4/CRADEL/tree/arena/c81ef63b-phone-agent
