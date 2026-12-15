# Live desktop video — how Skydive does it, how CRADEL can

Skydive (ChatGPT Mac app, 2026-12-14) is not a faster screenshot loop.
It **streams a continuous video of the whole desktop** plus **microphone
audio tokens** into **one** model (GPT-6.1 Terra) that sees, hears, thinks,
and clicks in parallel. That is why they quote 17× / 26× vs old computer
use and ~2 min vs ~11 min on OSWorld 2.1. Video/audio are **not retained**.

CRADEL 0.2.0 is tree-first (UIA / AX). This note is the research for
**adding live frames without faking Terra**.

## What Skydive actually is

Sources: [OpenAI](https://openai.com/index/meet-skydive/),
[Help Center](https://help.openai.com/en/articles/20001745-using-skydive-on-your-mac),
[VentureBeat](https://venturebeat.com/orchestration/openai-unveils-skydive-a-persistent-audio-visual-agent-that-controls-your-entire-computer-by-voice-in-near-realtime),
[MacStories](https://www.macstories.net/stories/openais-skydive-redefines-computer-use-again/).

| Piece | Skydive | Why it is fast |
|---|---|---|
| See | Live **Screen Recording** of the desktop, while actions run | No “ask for screenshot → wait → ask again” |
| Hear | Mic as **audio tokens**, not a separate STT round-trip | Act while the user is still talking |
| Act | Accessibility clicks/keys | Same permission CRADEL `ax` already uses |
| Model | GPT-6.1 Terra only | Visual + realtime, not a local 3B |
| Overlay | Draw/annotate on top of other apps | Separate compositing window |
| Safety | Probe + reasoner **ahead of** each action; pause before send/delete | Fast loop still gated |
| Privacy | No Full Disk Access; no retain of video/audio | Transcript/summary only if safety flags |

Mac permissions: **Screen Recording** (see) + **Accessibility** (click) +
optional **Microphone**. Windows Skydive is promised, not shipping.

We already match: tree observe, Fast/Fastest waits, Steer, mouse-wins,
Esc×2, HUD, wake word. We do **not** match: video tokens, audio tokens,
overlay draw on other apps, Terra.

## Capture APIs we can actually call

### Windows

1. **DXGI Desktop Duplication** (`IDXGIOutputDuplication::AcquireNextFrame`)
   — GPU texture of the composited desktop. What Zoom/Teams-class apps used.
   Fast. Whole monitor only.
2. **Windows.Graphics.Capture (WGC)** — monitor *or* one HWND. Current OBS /
   Snipping Tool path. Best default for “this window” vs whole desk.
3. **GDI BitBlt** — old, CPU-heavy. Fallback only.
4. **Java `Robot.createScreenCapture`** — easy, slow, no dirty-rects.
   Fine for a prototype at 1 fps, not Skydive-class.

JVM cannot talk DXGI/WGC without **JNA/JNI or a small C# sidecar** (same
pattern as our PowerShell UIA worker).

### macOS

1. **ScreenCaptureKit** (`SCStream`) — the Skydive-shaped API: stream of
   frames, window include/exclude, cursor optional. Needs Screen Recording.
2. **CGWindowListCreateImage** — one-shot, legacy.
3. **JXA/osascript** — not a video path.

JVM needs a **Swift/ObjC helper** (or JNA to ScreenCaptureKit).

### Linux

PipeWire / xdg-desktop-portal. Out of scope until Windows/Mac streams work.

## How to implement it in CRADEL (phased)

Keep **tree-first as the control plane**. Video is extra eyes, not a
replacement for `tap_node`. Fastest stays “no vision payload”.

### Phase L1 — live *frames* (do this first)

- Sidecar (`craedel-capture`): DXGI/WGC on Windows, ScreenCaptureKit on Mac.
- Protocol: the sidecar writes JPEG (or NV12) frames to a shared memory /
  named pipe. Desktop `LiveFrameObserver` reads the latest frame, never a
  queue of seconds (that would be retention).
- 2–5 fps when the desktop is still; ramp to ~15 fps on motion. 1280px
  long side, JPEG q=40–60. That is enough for buttons, not 60 fps cinema.
- `Observation.screenshotBase64` already exists. Fill it on Deliberate /
  Balanced / Fast **without waiting for `request_screenshot`**. Fastest:
  tree only.
- HiDPI: map click coords from image pixels → screen pixels (we already
  rescale vision taps in the loop).
- Exclude CRADEL HUD/orb from the capture (`WDA_EXCLUDEFROMCAPTURE` /
  ScreenCaptureKit filter) so the model does not click our chrome.
- Consent: first use shows “CRADEL will capture the screen while a run is
  live. Frames are not written to disk.” No capture when idle.

This is **not** video tokens. It is a rolling screenshot that does not
wait for the model to ask. Most of the “loop tax” dies here.

### Phase L2 — act while frames flow

- Do not block observe() on JPEG encode. Capture thread always has
  `latestFrame`; the loop copies it.
- Speculative tap (already shipped) + live frames = start moving before
  the next model call returns.
- Overlay: keep `LiveDriveHud`; real draw-on-other-apps still needs JNI
  layered windows. Do not fake annotations on foreign HWNDs.

### Phase L3 — audio tokens (only with a realtime API)

SAPI / `say` is STT+TTS, not audio tokens. To match Skydive’s “act while
you speak” we need a **Realtime / Live** endpoint (OpenAI Realtime, Gemini
Live, or equivalent) that accepts PCM and returns actions.

Wake word “CRADEL” can stay local (cheap). After wake, stream PCM into
the realtime session. If the user only has llama.cpp HTTP, we keep SAPI.

### Phase L4 — true video tokens

Only when a provider accepts a continuous video MIME (or a websocket of
frames as a native video stream), not `image_url` JPEGs. Local GGUF
vision is still frame-at-a-time. **Do not claim 17×/26×** until we
measure our loop against our old screenshot path.

## What we will not do

- Stream the desktop anywhere while the user is idle.
- Keep a ring buffer of video on disk (“not retained” means not retained).
- Bypass FLAG_SECURE / Screen Recording prompts.
- Send Full Disk Access or Absorb-the-whole-PC as a substitute for video.
- Point Robot.screenCapture at 30 fps and call it Skydive.

## Suggested next code (not in 0.2.0)

1. `desktop/capture/` — `LiveCapturer` interface + `RobotCapturer` (tests /
   headless no-op).
2. Tiny `capture-win` C# (`Windows.Graphics.Capture`) talking JSON-lines
   like the UIA worker.
3. Wire `AgentLoop` to `latestFrame` when `ActionSpeed.allowVision`.
4. Settings: “Live screen (this run only)” default off until L1 is stable.

Until a realtime video model is in the user’s endpoint, L1+tree is the
honest way to get Skydive-*shaped* speed on CRADEL.
