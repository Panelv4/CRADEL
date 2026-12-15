# Phase-0 fresh audit (remediation round) — re-verification & comparison

Date: 2026-12-05 · Branch `arena/c81ef63b-phone-agent` · Method: code-level
re-verification in this session plus CI evidence; **no device runs this session**
(device-only claims stay [UNMEASURED]). Labels: **[VERIFIED]** = re-checked in
code with a test and a green CI run this session · **[REPORTED]** = claimed by
the assignment's quoted audit rows (no `phoneagent-audit.jsonl` exists in the
workspace to reproduce them) · **[ASSUMED]** / **[UNKNOWN]** = as defined in
`00-audit.md`. This document supersedes nothing — it compares against
`docs/audit/00-audit.md` row by row.

Baseline for this round: **410 tests / 43 suites, core 91.3 % PASS, gate ≥ 80 %**
(session start, CI `47535620044`).

---

## A. Remediation tasks P1–P9 (implementation order)

| Task | Outcome | Evidence (CI run · result) | Deviations from the assignment's proposal |
|---|---|---|---|
| **P1 approval authorization** | **FIXED AND VERIFIED** | `47543323834` · 429/0 (first try `47542795420` failed 1 fake-ledger test, fixed) | Id-checked broker responses instead of generation tokens (EXTRA_ID plumbing already existed); in-memory ledger (approvals die with the process = default-deny); enforcement between policy and execute, LLM has no say (R9) |
| **P2 task-state + action relevance** | **FIXED AND VERIFIED** | `47545332342` · 447/0 | Relevance is deterministic anchors + warnings only — **never blocks execution** (blocking stays PolicyEngine's job); classification untouched (R12) |
| **P3 loop detection & recovery** | **FIXED AND VERIFIED** | `47546894076` · 454/0 (first try `47546423267` — string-template compile error, fixed) | Oscillation detector limited to periods 2–3 by design (documented); unchanged-streak ceiling configurable, dry-run exempt |
| **P4 latency/KV-cache/timeouts** | **FIXED AND VERIFIED** (timeouts/context-budget found already complete) | `47603852181` · 457/0 (drift #8 recovered mid-task) | No derived "queue time" — would be speculative (R5); KV-cache values null (unmeasured) when the server omits them |
| **P5 timeout + cancellation (stale/duplicate execution)** | **NOT DONE — deferred by user instruction this turn** ("do p6-9") | — | — |
| **P6 verification stages + node validation** | **FIXED AND VERIFIED** | `47605446045` · 471/0 (first try `47605165075` — JUnit arg order, fixed) | Validator fails closed to an empty snapshot; stage contract enforced at record time (flags pulled back, never crash) |
| **P7 privacy-safe audit logging** | **FIXED AND VERIFIED** (tests pin an already-complete redaction surface) | `47605877847` · 474/0 | No derived-field redaction added: raw/parsed keep typed text byte-for-byte per **R11** — redacting only the derived `action` field would be theater |
| **P8 regression/benchmark framework** | **FIXED AND VERIFIED** | `47606646348` · 474/0 + gate: "all suites within frozen baseline" | Baselines = last accepted measurements, never invented targets; image timing columns excluded as noise; baselines move only by conscious `--update` (CI cannot edit `benchmarks/baseline/`) |
| **P9 fresh audit + comparison** | **DONE** — this document | next CI run | — |

Test growth this round: **410 → 474 (+64)**; suites 43 → 47; core coverage
**91.3 % → 91.3 %** (gate ≥ 80 % never lowered) [VERIFIED].

## B. Original risk register (00-audit.md §g) — fresh status

| # | Original finding | Fresh status | Evidence |
|---|---|---|---|
| **R1** | Context overflow silently truncating system prompt (default −c 4096 vs measured 4121) | **FIXED AND VERIFIED** | `TermuxGuide` default `contextSize = 8192`; `TokenBudget.contextContract` refuses `INSUFFICIENT_CONTEXT` before sending (tests: TokenBudgetTest) |
| **R2** | Task-adherence: policy gates risk, not relevance — unrelated `open_url` never rejected | **PARTIAL — FIXED, VERIFICATION PENDING a decision** | P2 now measures relevance and warns the model/audit (`relevance` field, TASK STATE line, OFF TASK warning); a *contract-level rejection* is deliberately not shipped — narrowing `OpenUrl`/SEND_WORDS classification is R12 (safety) and awaits user approval [VERIFIED present, decision open] |
| **R3** | No raw request capture / no rung recording | **FIXED AND VERIFIED** | `request_body` (redacted), `req_hash`, `req_chars`, `rung` on every audit line (AuditJsonTest) |
| **R4** | Vision screenshots can leave the device without consent | **FIXED AND VERIFIED** (JVM) | `VisionGate` consent + `localOnly` default; VisionGateTest; on-device behavior [UNMEASURED] |
| **R5** | Interruption: no persistence, task state lost | **FIXED AND VERIFIED** | `data/RunStateStore.kt` + Phase-3 transitions; RunStateStoreTest |
| **R6** | LoopGuard aborts only, no recovery ladder | **FIXED AND VERIFIED** | Recovery ladder T1–T3 wired in AgentLoop (LoopGuardTest); P3 adds cross-screen oscillation + unchanged-streak ceiling |
| **R7** | Approval fatigue: confirmations-off allows all non-hard-blocked risks | **UNCHANGED — decision D6 open** | Hard-block set intact; PolicyEngineTest proves password typing still denied with confirmations off [VERIFIED] |
| **R8** | Dual constraints (grammar + response_format) both sent | **UNCHANGED by design — rung now recorded** | `rung = grammar+json_schema` on the audit line makes any dual-send visible after the fact; enabling grammar stays opt-in (D14) [VERIFIED] |
| **R9** | No instrumented tests | **FIXED, EMULATOR PENDING** | androidTest suite (KeyStore/AuditLog) compiles every push; `emulator.yml` dispatch-only — **never run** [UNMEASURED] |
| **R10 / D13** | APK committed to git (rule 3.1 conflict) | **UNCHANGED — disposition open** | CI still publishes `dist/PhoneAgent-debug.apk` to the branch (build.yml:151-152) [VERIFIED]; D13 decision pending |

## C. Gap register (00-audit.md §h) — fresh status

| # | Original gap | Fresh status | Evidence |
|---|---|---|---|
| **G1** | On-device inference absent | **PARTIAL** | Phase 6 built the gate (`docs/ON_DEVICE_GATE.md`, ModelStore, native-engine workflow); engine choice (D4) not made [UNMEASURED] |
| **G2** | Provider config single-slot | **FIXED AND VERIFIED** | `ProviderRegistry` + templates + tests |
| **G3** | No cloud/account/telemetry | **CONFORMANT [VERIFIED]** | No telemetry code; no secrets in repo (grep) |
| **G4** | Multi-benchmark suite with medians/p90 | **FIXED (JVM) / DEVICE UNMEASURED** | suites.json + benchmark_report (p50/p90 nearest-rank) + **P8 frozen-baseline gate**; device suites need on-device runs |
| **G5** | State machine persistence/RESUME | **FIXED AND VERIFIED** | Phase 3: INTERRUPTED → RESUME, RunStateStoreTest |
| **G6** | Task/state persistence absent | **FIXED AND VERIFIED** | same as G5 |
| **G7** | Action vocabulary drift vs §17.1 | **FIXED (D16/P1-5)** | `press enter` + Shizuku validation ✓; `scroll node_id` ✓; wait clamped 100..10_000 ms (deliberate deviation recorded in P1-5); `request_screenshot` ✓ [VERIFIED] |
| **G8** | No p50/p90/ETA performance screen | **FIXED AND VERIFIED** | PerfStats nearest-rank + ETA projection (D23–D26); PerfStatsTest |
| **G9** | No coverage gates, no multi-module | **FIXED AND VERIFIED** | CI coverage gate ≥ 80 % on core groups; `:core:geometry` module (Phase 9) with `git mv` history |
| **G10** | Native tool-calls first-class | **BUILT, DEFAULT OFF, UNMEASURED** | `toolCallsExperiment = false` default; ToolCallsExperimentTest; on-device numbers pending [UNMEASURED] |

## D. New findings this round (all fixed or recorded here)

1. **Audit approval field never logged "granted"** (chain-of-conditions bug) — fixed P1 [VERIFIED].
2. **Cross-request approval hazard** — stale dialog/notification response could authorize a newer request (`EXTRA_ID` ignored) — fixed P1 (id-bound respond, mismatch → ignored → timeout → deny) [VERIFIED].
3. **Off-task wandering invisible** — no task-state model existed — fixed P2 [VERIFIED].
4. **A↔B oscillation invisible to LoopGuard** (`onScreenChanged` cleared the ladder every step) — fixed P3 [VERIFIED].
5. **KV-cache reuse silently discarded** (`cached_n`/`cached_ms` dropped by the parser) — fixed P4 [VERIFIED].
6. **Synthetic WindowRoot took id `n0`** while the counter already owned it (latent duplicate-id; masked only because WindowRoot is not "interesting") — fixed P6 + validator fail-closed [VERIFIED].
7. **No executable execution-verification stage contract** — fixed P6 (`stageViolation`/`enforceStages`, all 8 combinations tested) [VERIFIED].
8. **Benchmarks published but never compared** — fixed P8 [VERIFIED].
9. **Process:** JUnit `assertTrue(message, condition)` argument order and Kotlin string-template qualification each cost one CI run — both fixed in-follow-up commits; recorded so they are not repeated.

## E. Open items (honest — nothing here is claimed done)

| Item | State |
|---|---|
| **P5** stale/duplicate execution on timeout | **Not started** (user directed p6–p9 this turn) |
| Classification precision (R12): SENSITIVE label "sends something"; screen-wide SEND_WORDS false positives | Investigated, **awaiting user decision** — will not ship unilaterally |
| Crash fix (`adb logcat -d -b crash`) | Deferred by user until after all phases; no adb in sandbox |
| Emulator instrumented suite | Workflow exists, **never dispatched** [UNMEASURED] |
| G4 external publish / D4 engine choice / D6 confirmations / D13 APK-in-git | Decisions explicitly out of scope for this round |
| Assignment-quoted audit rows (example.com latencies etc.) | **[REPORTED by assignment]** — no `phoneagent-audit.jsonl` exists to reproduce; root causes were verified in code instead |

## F. Comparison summary

| Measure | 00-audit (2026-12-03) | This audit (2026-12-05) |
|---|---|---|
| Tests | 274 / 27 files | **474 / 47 suites** [VERIFIED] |
| Coverage gate | none | ≥ 80 % core, enforced in CI [VERIFIED] |
| Instrumented tests | none | 6 tests, compile-enforced; emulator never run [UNMEASURED] |
| Gradle modules | `:app` only | `:app` + `:core:geometry` [VERIFIED] |
| Risk register | R1–R10 open | 5 fixed+verified, 1 partial (R12 decision), 2 unchanged-by-decision (R7/R8), 1 fixed-pending-device (R9), 1 open (D13) |
| Gap register | G1–G10 open | 7 fixed+verified, 2 partial/unmeasured (G1/G10), 1 device-pending (G4 device suites) |
| Benchmark integrity | published only | published **+ frozen-baseline regression gate** [VERIFIED] |
| Approval integrity | Boolean, unaudited | fingerprint-bound, single-use, id-checked, audited [VERIFIED] |
