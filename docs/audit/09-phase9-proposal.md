# Phase 9 proposal — instrumented proof, emulator CI, first `:core:*` module (G4/G9, R9)

**Status: approved for build** (user: "Start phase 9." — 2026-12-03, standing mode of
Phases 3/5/6). Rules unchanged: R7, R3, R4, R5, coverage gate ≥ 80 %.

## Why (from `00-audit.md`)

| Ref | Gap | Evidence |
|---|---|---|
| **R9/G9** | No `androidTest/` — executor/gesture/keystore behavior has **no on-device automated proof**; single `:app` module; coverage gate exists (P1-10) but no `:core:*` split | [VERIFIED] |
| **G4** | Benchmark suite published in P1-8 (suites.json + medians/p90 reports); Phase-9 remainder was "publish" | [VERIFIED partial] |

## Tasks

| # | Task | Acceptance |
|---|---|---|
| **P9-1** | **Instrumented suite + compile gate**: `androidx.test` deps; `KeyStoreInstrumentedTest` (AndroidKeyStore round-trip, per-profile isolation, masked/redacted) + `AuditLogInstrumentedTest` (append→read→export, retention on a real FS); CI builds `assembleDebugAndroidTest` on every push so the suite can never rot silently | CI green with androidTest compiled; tests use only public APIs |
| **P9-2** | **Emulator workflow** (dispatch-only): KVM + `connectedDebugAndroidTest` on API 30 — the R9 proof run | workflow exists; main PR CI unaffected until we choose to enable it |
| **P9-3** | **First `:core:*` module**: extract `:core:geometry` (ScrollGeometry + CoordinateMapper — pure, zero import churn: packages unchanged) behind the same interface; app depends on it | CI green, coverage gate still ≥ 80 %, tests stay in `:app` exercising the same classes |

**G4 (publish)**: out of scope here — publishing a release APK is an external, user-facing
action needing its own decision (D13 direction), not code.

## Out of scope

- Full `:core:*` decomposition (incremental, one module per future task — R7).
- Enabling the emulator job on every push (flakiness decision after first dispatch run).
- Shizuku/gesture instrumentation on physical devices (needs the P1-9 device session).
