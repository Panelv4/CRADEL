# Phase 1 — completion report

Date: 2026-12-05 · Branch: `arena/c81ef63b-phone-agent` · Approved by user
("approve Phase 1") · Format: claim / status / evidence (audit §b style).
Every count below is copied from `docs/reports/ci/test-results.txt` or `docs/reports/ci/coverage.txt`
as published by CI — nothing is estimated (R5).

## Status by task

| Task | Status | Evidence |
|---|---|---|
| **P1-2** context pre-flight + tests | **DONE** | CI `47494723275` success |
| **P1-1** StepRecord completion + JSON tests | **DONE** | CI `47495824603`, tests=288 · device audit file still owed (R6, needs a phone run) |
| **P1-7** redacted request body + rung + schema/grammar split behind flag | **DONE** | CI `47496879206`, tests=290 · device audit file still owed (R6) |
| **P1-3** recovery ladder T1→T4 + §30 test | **DONE** | CI `47497588885`, tests=290 |
| **P1-5** pure `scrollToGesture` + `enter` press (D16) | **DONE** | CI `47498632128`, tests=295 |
| **P1-6** RunStatus taxonomy + `RunOutcome.TimedOut` | **DONE** | CI `47499736915`, tests=301 |
| **P1-4** node-level change detection (ScreenDiff) | **DONE** | CI `47500222110`, tests=307 |
| **P1-8** benchmark suite runner → `docs/BENCHMARKS.md` | **DONE** | CI `47500994644`, tests=307; report regenerated on every run with commit + CI-run labels |
| **P1-9** phone-only scripted device smoke | **HARNESS READY — DEVICE RUN PENDING** | CI `47501548812` success (script + self-tests); no screenshots/audit exist yet, so no completion claim is made (R6) |
| **P1-10** 80% coverage gate on core packages | **DONE, ENFORCED** | CI `47504460638` success, tests=326 · gate output below |

## Pasted CI output (latest, run `47504460638`)

```
tests=326 failures=0 errors=0 skipped=0 suites=32
all tests passed
```

```
coverage gate — line coverage from PhoneAgent/app/build/reports/jacoco/coverageReport/coverageReport.xml
group       covered   missed    total     pct
parser          373        5      378   98.7% OK
loop            423       42      465   91.0% OK
policy          217       41      258   84.1% OK
backend         507       88      595   85.2% OK
core           1520      176     1696   89.6% OK
app            2396     3425     5821   41.2% (informational)
PASS: every core group and the combined core coverage >= 80.0%
```

Coverage baseline before the fix work: parser **77.8%** (measured first, per
the proposal) → raised to 98.7% by `ActionParserCoverageTest` (19 tests
targeting exactly the lines the gate reported missed in `docs/reports/ci/coverage.txt`).
No threshold was ever lowered (R3). Gate: `scripts/coverage_gate.py
--threshold 80 --enforce`, wired as a failing CI step.

## P1-8 — what the report contains and its honest limits

- `docs/BENCHMARKS.md` is produced by `scripts/benchmark_report.py` (stdlib
  only) from the suite registry `benchmarks/suites.json` on every CI run and
  carries: generation date, commit, CI run id, prompt revision (system prompt
  2170 chars), and per-suite device/server/model labels.
- Percentile policy (printed in the report): p50/p90 only from raw samples
  (n ≥ 2, nearest-rank); single measurements print `n=1 (p50 = p90 = value)`;
  missing data prints `unmeasured` with the command that produces it.
- **Deviation from the proposal (R5):** the proposal said `benchmarks/*.yaml`;
  the registry is JSON because PyYAML availability on minimal runners was
  unverified — same structure, stdlib-only. Recorded in the registry itself.
- Device latency percentiles: **unmeasured** until
  `scripts/latency_benchmark.sh --json-out docs/reports/benchmark/device-latency.json` runs
  on a phone. The report says so; it does not invent numbers.

## P1-9 — what exists and what is still required

Ready now: `scripts/device_smoke.sh` (install → grants → launch → Task tab →
type task → Start task → STEPS screenshots → STOP → pull `files/audit` via
`run-as` → `REPORT.md` whose verdicts derive only from that evidence) plus
`scripts/smoke_ui.py` with a fixture-backed self-test (CI-run). Usage:
`docs/DEVICE_SMOKE.md`.

**Still required to close P1-9:** one run on a real phone with the app
installed, producing `smoke-artifacts/<ts>/{screenshots/,audit.tar,REPORT.md}`
with ≥3 screenshots and a non-empty audit, attached to this report (R6:
text-only status is not evidence). The sandbox has no USB-attached device, so
this cannot be fabricated here.

**Still owed from P1-1/P1-1 StepRecord acceptance:** one real device audit
file showing the new per-step fields (`req_hash`, `req_chars`,
`request_body`, `rung`, `latencies_ms`, …) — same phone-run dependency.

## Decisions applied (no user overrides)

D1–D16 as ratified in `03-phase1-proposal.md`: Apache-2.0, hybrid approvals,
no-cloud default, minSdk 30, grammar default-off (D14), `enter` added +
lock/notifications/quick_settings ratified + wait clamp 10 s kept (D16),
`request_screenshot` deferred. D13 (stop committing APKs) noted but not in
Phase-1 scope. Phase-1 order executed: P1-2 → P1-1 → P1-7 → P1-3 → P1-5 →
P1-6 → P1-4 → P1-8 → P1-9 → P1-10, each independently mergeable (R7).

## Deferred (unchanged)

P2 providers, Phase 6 on-device engine, native tool-calls, cloud consent UI,
Room/persistence — see `03-phase1-proposal.md` "Not in Phase 1".

## Open items summary

1. **P1-9 device run** (blocking its acceptance) — needs the phone.
2. **P1-1/P1-7 device audit file** — same phone session can produce both.
3. Everything else in the approved Phase-1 list is code-complete with green
   CI evidence as of run `47504460638`.
