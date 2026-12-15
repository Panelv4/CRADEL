# CRADEL Live (Skydive-class computer use)

OpenAI Skydive (2026-12-14) is a macOS ChatGPT feature: live desktop video
into GPT-6.1 Terra, voice tokens in parallel, overlay drawings, 17–26× faster
see-to-click than their old screenshot loop. We cannot ship that model or
that video stack. We **can** delete the same waits Skydive deleted, and we
did.

## What we matched

| Skydive | CRADEL Live |
|---|---|
| No screenshot-request loop tax | Default **Fast**: 40ms post-action, **no extra settle pass** |
| Fastest tier | **Fastest**: 0ms wait, **no vision payload** |
| Start first step while you talk | **Speculative first tap** when the tree has a unique labeled target |
| Steer mid-task | Type in the box and **Steer** (barge-in on the next step) |
| Mouse takes priority | User pointer/touch pauses acting ~0.5–1.5s |
| Esc Esc / STOP | Esc twice (desktop) + existing STOP overlay |
| On-screen status / annotations | Live HUD + highlight of the node about to be used |
| Deliberate / Balanced / Fast cursor | Settings → Action speed |
| Voice / floating orb | Desktop: always-on-top orb. Say **“CRADEL do …”** (Hey Google style). Mic stays on while wake listening is enabled. Talk / Ctrl+Space is fallback. Windows Speech only. |
| Native desktop control | **UI Automation** on Windows (`uia`), **Accessibility** on Mac (`ax`). Same `n0 Button "Save"` grammar. No screenshot loop. |
| Daily memory | **Absorb** (opt-in) writes `user.md` from Desktop/Documents/Downloads **names**. `tasks.md` logs done / not done. |

## What we did not fake

- No live video tokens into a frontier model. Observation is still tree-first
  (with optional screenshots on Deliberate/Balanced/Fast).
- No 300 clicks/minute claim. Fastest is *our* loop with waits at zero; the
  model and the app still set the floor.
- Overlay drawings on *other* Windows apps would need JNI; the HUD is CRADEL's
  own always-on-top strip. Native **clicks** go through UI Automation (Invoke /
  clickable point), not through a video model.
- Skydive on Mac is **Screen Recording** (live video into the model) plus
  **Accessibility** (click/type). We take the Accessibility tree. We do not
  send a live desktop video feed anywhere.
- Absorb does **not** read the whole disk.

## How to use it

Desktop: Settings → Surface = **uia** (default on Windows) and Action speed =
Fast or Fastest. Say **“CRADEL do open notepad”** — no tap. While it runs,
type a correction and press **Steer**. Move the mouse to take the pointer
back; pause, then the agent continues. Esc Esc stops.

Voice (Windows): wake word **CRADEL** (then your task). The microphone stays
on while Settings → “Listen for CRADEL” is checked (default). Background
speech without the wake word is ignored. **Talk** / Ctrl+Space is push-to-talk
fallback. Linux/mac never open the mic. Settings can hide the orb, mute
spoken results, or turn the wake word off.

Android: Settings → Observation card → Action speed chips. Overlay STOP
unchanged; touching the screen pauses the agent briefly. The floating orb is
**tap-to-talk** (mic off until you tap); after STT, **“CRADEL do …”** starts a
task. Life tab Absorb is Downloads / Documents / DCIM **names only**.

## Tests

`SpeculativeStartTest`, `ActionSpeedTest`, two `AgentLoopTest` cases
(speculative tap skips the model; live directive lands in the prompt),
`DesktopSpeechTest`, `DesktopVoiceTest`, `WakeCommandParserTest`, `UiaSurfaceTest`,
`UserMemoryTest`, `TaskLogTest`, `VoicePickerTest`, and `MacAxSurfaceTest`.
This sandbox may not have a JDK — do not treat this file as a green CI run.

Desktop **0.2.0**: [RELEASE-NOTES-0.2.0.md](RELEASE-NOTES-0.2.0.md),
[GitHub release v0.2.0](https://github.com/Panelv4/CRADEL/releases/tag/v0.2.0).
Phone daily-life **0.3.0**: [RELEASE-NOTES-0.3.0.md](RELEASE-NOTES-0.3.0.md).
