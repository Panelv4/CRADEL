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

## What we did not fake

- No live video tokens into a frontier model. Observation is still tree-first
  (with optional screenshots on Deliberate/Balanced/Fast).
- No 300 clicks/minute claim. Fastest is *our* loop with waits at zero; the
  model and the app still set the floor.
- Overlay drawings on *other* Windows apps would need JNI; the HUD is CRADEL's
  own always-on-top strip.

## How to use it

Desktop: Settings → Action speed = Fast (default) or Fastest. Run a task.
While it runs, type a correction and press **Steer**. Move the mouse to take
the pointer back; pause, then the agent continues. Esc Esc stops.

Android: Settings → Observation card → Action speed chips. Overlay STOP
unchanged; touching the screen pauses the agent briefly.

## Tests

`SpeculativeStartTest`, `ActionSpeedTest`, and two `AgentLoopTest` cases
(speculative tap skips the model; live directive lands in the prompt).
This sandbox may not have a JDK — do not treat this file as a green CI run.
