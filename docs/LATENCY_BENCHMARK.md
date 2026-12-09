# Multimodal latency benchmark — before/after

Device baseline (LFM2.5-VL on low-end Android, Termux llama.cpp): `open_app Settings`
succeeds, next request hits the 120 s timeout; avg latency **107,542 ms**, avg TTFT
**67,516 ms**, prompt tokens **2,717** — with a full-resolution-class screenshot on
every vision request, prompt prefill (image encode + pixels) dominates.

This report covers the latency work only. The separate `Missing "action"` incident
was root-caused and fixed earlier (schema was never sent — see
`docs/audit-missing-action-investigation.md`); this device run confirms actions parse
and execute.

## What changed

| Lever | Before | After | Effect |
|---|---|---|---|
| Screenshot longest edge (default) | 1024 px | **768 px** (configurable 512–2048) | pixels ×0.563 — VL prefill work scales with pixels |
| JPEG quality (default) | 80 (hardcoded) | **70** (configurable 30–95, settings slider) | payload bytes −25% at equal size |
| Default payload (synthetic screen, measured) | 51,140 B / 68,188 b64 chars | **23,834 B / 31,780 b64 chars** | **−53.4% bytes** on the wire per vision request |
| 640 px option (benchmark mode) | — | 20,830 B @ q80 / 16,981 B @ q70 | pixels ×0.391 of the old default |
| Retry after a rejected reply | resent the identical image | **text-only** (tree + correction hint) | a retry no longer re-prefills the image |
| Vision user prompt note | 891 chars (vision scenario) | **806 chars** | VISION_NOTE de-duplicated (−85 chars) |
| System prompt | 2,164 chars (includes the action-format constraint added for the incident) | 2,164 → tightened OUTPUT/example lines (−~25 chars) | constraints kept verbatim; schema itself is out-of-band (`response_format`), never duplicated in the prompt |
| History | text lines only | unchanged | no previous screenshots are ever resent |
| Timeout | profile/setting configurable | unchanged | **not** used as the fix (120 s remains a guard, not a target) |

Measured payload table (Pillow/LANCZOS, deterministic synthetic 1080×2400 screen,
exact `CoordinateMapper.targetSize` scales): see
[`reports/benchmark/image-payload-benchmark.md`](reports/benchmark/image-payload-benchmark.md).
Prompt sizes: [`reports/benchmark/prompt-benchmark.md`](reports/benchmark/prompt-benchmark.md).

Pixel ratios (the dominant low-end prefill lever): **768 px = 56.3%**, **640 px = 39.1%**
of the old 1024 px pixel count.

## Per-request instrumentation (five stages)

Every model request now records:

1. **Screenshot grab** — `Observation.captureGrabMs` (system `takeScreenshot` wall time)
2. **Resize + marks + JPEG + base64** — `Observation.captureEncodeMs`
3. **Request serialization** — `LlmBackend.lastSerializeMs` (JSON encode of the payload)
4. **Server prefill vs token generation** — llama.cpp `timings.prompt_ms` /
   `timings.predicted_ms` parsed into `RunMetrics.prefillMsTotal` / `generationMsTotal`
   (plus the existing TTFT and total wall time)
5. Totals surface in the run screen metrics line
   (`capture=… encode=… serialize=… server prefill=… gen=…`)

Attribute totals are counted once per observation (first attempt of a step), not per
retry.

## Benchmark mode

**Unit side (CI, automatic):** `ImagePayloadBenchmarkTest` writes
`reports/benchmark/image-payload-benchmark.md` on every run (payload sizes, base64 expansion,
assembly timings; ordering asserted: 768 < 1024, 640 < 768, q70 < q80).

**Device side (real TTFT / latency / action accuracy):**

```bash
# on the Termux box, same server + model as the app (pkg install python python-pillow)
BASE_URL=http://127.0.0.1:8080/v1 MODEL=<your-alias> \
  ./scripts/latency_benchmark.sh --source screenshot.png --dims 1024,768,640 --n 3
```

The script resizes ONE screen to each size (same quality as the app), runs the same
task prompt + schema + `max_tokens=384`, and prints a comparison table:
avg/min/max latency and **action accuracy** (valid enum action per attempt).

| longest edge | avg s | min s | max s | action accuracy |
|---:|---:|---:|---:|---:|
| 1024 | _run the script on-device_ | | | |
| 768 | | | | |
| 640 | | | | |

## Not changed (on purpose)

- Action parser, action validation, and `GuardedActionRunner` safety spine — untouched;
  every action is still parsed and policy-checked before execution.
- Screenshot-based reasoning — kept (VISION/ADAPTIVE modes); the tree remains the
  primary source of state and password screens never capture.
- Non-streaming transport, endpoint defaults, grammar/schema behaviour.

## Verification

- CI: **274 tests, 0 failures, 27 suites** (run on this branch head).
- New regression tests: image defaults + quality clamps; vision-retry sends exactly one
  image request and the retry prompt contains no screenshot note; metrics plumbing for
  capture/serialize/prefill/generation; payload ordering assertions.
- APK: `dist/CRADEL-debug.apk` from the same run.
