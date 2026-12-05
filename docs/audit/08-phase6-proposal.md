# Phase 6 proposal — on-device inference (G1 / D4)

**Status: approved for build** (user: "Go" — 2026-12-03, same standing mode as Phases 3/5).
Rules unchanged: R7, R3, R4, R5 labels, coverage gate ≥ 80 %.

## Why (from `00-audit.md` / D4)

| Ref | Gap | Evidence |
|---|---|---|
| **G1** | On-device inference absent — local model = Termux llama.cpp sidecar; no in-app engine | [VERIFIED] |
| **D4** | Engine choice (llama.cpp NPU-first vs fastest Android CPU build vs MLC/MediaPipe/LiteRT) was **deliberately deferred**: "benchmark gate, never decide by assumption" | [VERIFIED decision] |

Also found in recon: `BackendKind.ON_DEVICE` ships copy promising *"falls back to refusing
to run rather than pretending"* — but the claim is **unimplemented** (picker chips are
display-only; no run-path gate). Phase 6 starts by making the honest claim true.

## Hard constraints of this environment (stated up front, R5)

- **No device / no adb in the build sandbox** → the D4 benchmark gate can be *specified
  and instrumented* here, but its numbers stay **[UNKNOWN / unmeasured]** until a real
  device run. The engine choice is NOT made in this phase (D4).
- **No NDK/cmake in the current CI pipeline** → native `.so` work is a separate,
  manual-dispatch spike, never allowed to break the main build (R7).

## Tasks

| # | Task | Acceptance |
|---|---|---|
| **P6-1** | **Honest ON_DEVICE gate**: `BackendKind.runRefusal()`; `AppSettings.backendKind` (default `LLAMA_SERVER`, DataStore key); selectable chips + `explain()` line in LocalModelSettings; `AgentService` refuses to start a run when ON_DEVICE is selected (mirrors the endpoint-blocked pattern) | `BackendKindTest`: refusal matrix (ON_DEVICE → non-null mentioning "not in this build"; others → null), default setting = LLAMA_SERVER, every kind has non-blank explain |
| **P6-2** | **ModelStore** — GGUF artifact management for any future engine: expected path, sha256 verification, missing/corrupt/ok states (pure logic) | `ModelStoreTest`: hash mismatch → corrupt, missing → missing, ok path, path traversal rejected |
| **P6-3** | **D4 benchmark-gate spec** — what will be measured (tok/s, TTFT, RSS, action-parity vs the Termux baseline), on which fixture model, with pass/fail thresholds recorded BEFORE any engine is picked; suite entry marked unmeasured | doc + suite entry; no fabricated numbers (R5) |
| **P6-4** | **Native spike (manual dispatch only)** — separate workflow that attempts a llama.cpp Android `.so` build via NDK; success or failure is recorded honestly and never gates PR CI | workflow exists; main `build.yml` untouched |

Estimates: P6-1 4 h, P6-2 6 h, P6-3 4 h, P6-4 8 h (spike; may fail honestly).

## Out of scope (blocked or deferred)

- Actual in-app inference + engine enablement → needs P6-2 + P6-4 + a **device** for the
  D4 gate; enablement is its own later decision with numbers attached.
- Model download UI (store-side distribution is a licensing decision, not code).
