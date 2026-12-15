# On-device engine benchmark gate (D4)

**Status: SPEC ONLY — all numbers [UNKNOWN / unmeasured] until a device run exists.**
Nothing on this page is a measurement. The engine choice (D4: "llama.cpp NPU-first /
fastest Android CPU build / don't decide until Phase 6 — benchmark gate, never decide
by assumption") is **not made**; this document fixes *what* will be measured and
*what counts as passing* BEFORE any candidate exists, so the gate cannot be moved
afterwards to fit a preferred answer (R5).

## Candidates (from D4, order = evaluation order, not preference)

1. **llama.cpp Android CPU** (in-process JNI build — the P6-4 spike produces the `.so`)
2. llama.cpp NPU-first build (only if/when an NPU backend for this device exists)
3. MLC / MediaPipe LLM / LiteRT (only if candidates 1–2 fail the gate)

A candidate that cannot run the fixture model at all fails with that reason recorded —
failure is a result, not a blocker (R5).

## Fixture (fixed before measurement)

| Item | Value | Why |
|---|---|---|
| Model | `LFM2.5-1.2B-Instruct` Q4_K_M GGUF | the app's documented local-model class (Termux path) |
| Prompt set | 5 action prompts from `benchmarks/` fixtures (tap/scroll/type/done mix) | same task class the agent actually runs |
| Device | the phone used for `docs/LATENCY_BENCHMARK.md` baseline | same-hardware comparison |
| App build | release, screen on, airplane-mode radios untouched | matches real use |

## Metrics (per candidate, n ≥ 5 runs, nearest-rank p50/p90 like §29)

- **Generation speed**: tok/s (p50, p90)
- **TTFT**: ms (p50, p90)
- **Peak RSS**: MB while generating
- **Action validity**: fraction of replies that parse to a valid action (ActionParser)
- **Parity**: same valid-action set as the Termux-loopback baseline for the same prompts

## Pass rule (recorded BEFORE any candidate number exists)

A candidate **passes** only if, **on the same device**:

1. **Speed**: p50 TTFT ≤ p50 TTFT of the current Termux llama.cpp loopback baseline
   (from `docs/LATENCY_BENCHMARK.md`: avg 107,542 ms / avg TTFT 67,516 ms — the
   baseline itself is re-measured on gate day; the *rule* is relative, not this number), **and**
2. **Quality**: valid-action rate ≥ baseline rate for the same prompt set, **and**
3. **Memory**: peak RSS leaves the app usable (no OOM kill on the test device), **and**
4. **Safety**: the run path still passes the full JVM suite (policy, VisionGate,
   validation unchanged — an engine never earns a pass by weakening checks, R3).

Fail any row → the candidate fails; the Termux sidecar stays the local path.

## How a gate run produces numbers

`scripts/` harness (device-side, like `latency_benchmark.sh`) writes
`benchmark/on-device-gate.md` + JSON with `meta.device`, `meta.model`, `meta.n`.
Until that file exists, the suite below renders **unmeasured** — by design.

## Log

| Date | Event |
|---|---|
| 2026-12-03 | Gate spec written (Phase 6 / P6-3). No candidates built. No numbers. |
