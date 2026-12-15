# CRADEL 0.3.0 — phone daily-life + desktop

Same daily-life contract as desktop 0.2.0, now on Android. Unsigned Windows installer and a debug APK.

## Downloads

| File | What |
|---|---|
| **CRADEL-desktop-0.3.0.exe** | Windows per-user installer (jpackage, Temurin 17 bundled). Unsigned. |
| **CRADEL-android-debug-0.3.0.apk** | Android debug APK. Sideload; not Play Store. |

CI may suffix the installer with a git SHA (`CRADEL-desktop-0.3.0-<sha>.exe`). Same app.

## What's new (phone)

- **Wake on tap:** tap the mic or floating orb, then say **“CRADEL do …”**. Other speech still goes to chat. The microphone is **off** until you tap (not desktop always-on listen).
- **Natural TTS:** on-device voice picker scores out Pico / compact. Settings → Speak replies.
- **Life tab — Absorb:** writes `user.md` from Downloads / Documents / DCIM **names only** (not the whole phone, not photo pixels, not passwords). `tasks.md` marks each run done / not done.
- **Daily apps:** Gmail identity, Canvas API token **in memory** (never `user.md`). One-tap Gmail / Calendar / Drive / WhatsApp / Notion.
- Fast / Fastest pacing already in Settings.

## Desktop (unchanged from 0.2.0)

Wake word **“CRADEL do …”** (mic on while listening is enabled), Windows UI Automation, macOS Accessibility tree, Absorb from Desktop / Documents / Downloads, natural SAPI voice, daily apps.

## Install

### Windows

1. Download the `.exe` and run it (per-user, no admin).
2. **Not code-signed.** SmartScreen will likely warn. *More info → Run anyway* only if you trust this build.
3. Launch **CRADEL**. Say **“CRADEL do open notepad”**, or type a task and Run.

### Android

1. Download the `.apk`. Allow *Install unknown apps* for your browser/Files.
2. Open CRADEL → Setup: Accessibility, overlay, model endpoint.
3. Assistant: tap the mic and say **“CRADEL do open Settings”**. Life tab → Absorb if you want names-only memory.

## Not in this cut

- No live desktop/phone video into a frontier model (Skydive’s Screen Recording stream).
- No macOS `.dmg`. No production code signing. Not a Store app.
- Canvas token is not persisted (process memory only).

Source: https://github.com/Panelv4/CRADEL/tree/arena/c81ef63b-phone-agent
