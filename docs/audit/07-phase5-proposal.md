# Phase 5 proposal — performance screen & `request_screenshot` (G8 / D16)

**Status: approved for immediate build** (user: "Start phase 5" — 2026-12-03, same standing
mode as Phase 3). Rules unchanged: R7, R3, R4 (code + test + pasted CI per task), R5 labels,
coverage gate ≥ 80 %.

## Why (from `00-audit.md`)

| Ref | Gap | Evidence |
|---|---|---|
| **G8** | Performance screen with p50/p90/ETA — `RunScreen` shows step count + duration only | [VERIFIED] |
| **D16** | `request_screenshot` deferred from Phase 1 ("ratify in tests either way") — model cannot ask for an image when the mode would not send one | [VERIFIED absent] |

## Design decisions (recorded before code)

- **D23 — percentiles follow the established §29 policy**: nearest-rank from raw samples;
  n = 0 → `unmeasured` (null), n = 1 → p50 = p90 = value, n ≥ 2 → real percentiles.
  Nothing interpolated (same rule as `benchmark_report.py`).
- **D24 — ETA is a projection, labeled as such**: `step-p50 × remaining steps`
  (`maxSteps − stepCount`), null (unmeasured) when either side is unknown. It is never
  presented as a measurement.
- **D25 — percentiles come from data the run already records**: step durations =
  deltas of `StepRecord.atMillis`; model latency = per-step `latenciesMs["model"]`.
  No new measurement plumbing, no estimated numbers.
- **D26 — `request_screenshot` semantics**: the model may ask for a fresh screenshot for
  the *next* observation even in TEXT_ONLY mode. It is **not** a device action: risk stays
  BENIGN (policy default), the executor returns a no-op result, and the capture still goes
  through the password-screen gate (never) and the P2-4 VisionGate consent gate (R4 — a
  cloud provider without consent gets the consent reason, not an image).

## Tasks

| # | Task | Acceptance |
|---|---|---|
| **P5-1** | `agent/PerfStats.kt`: nearest-rank p50/p90, step durations, model latencies, ETA projection; `RunSnapshot.maxSteps` filled from loop config | `PerfStatsTest`: D23/D24/D25 cases (n=0/1/≥2, empty latencies, ETA null paths, monotonicity) |
| **P5-2** | RunScreen "Performance" card: step n/p50/p90, model n/p50/p90, ETA projection, honest `unmeasured` labels | compiles; card only reads PerfStats (no inline math) |
| **P5-3** | `request_screenshot` end-to-end: Action + parser + schema/GBNF enum + executor no-op + policy Unit branch + signature/describe + loop hook → runtime force-once capture (password gate wins; VisionGate applies) | parser/grammar/policy/strategy/loop tests green; `ACTION_NAMES` stays the single vocabulary source |

Estimates: P5-1 4 h, P5-2 4 h, P5-3 8 h (16 h total).

## Out of scope

- Historical cross-run percentiles (would read audit JSONL; separate decision).
- ETA based on historical runs (needs persisted history beyond the active-run record).
- On-device benchmark screens (Phase 6/9).
