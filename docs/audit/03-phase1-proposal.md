# Phase 0 — Proposed Phase 1 task list & open decisions (for approval)

Date: 2026-12-03 · ~~Nothing below has been started.~~ **Superseded 2026-12-05: approved
("approve Phase 1") and executed — see `04-phase1-report.md` for per-task CI evidence.**
Open: P1-9 device run + P1-1/P1-7 device audit file (need a phone; R6).

Per master prompt §29.5 this proposal was presented for
human approval before any production code changes. Estimates are expert-hours (reference only, not commitments).

## Phase 1 goal (from master prompt §1–2)

> “Get one task that takes real steps right without a human babysitting every action — and publish a multi-
> benchmark with medians/p90 and honest reports.”
> Phone-only mission is **release-blocking**; P0 reliability before P1 onboarding, P2 providers, P6 multi-model.

## Proposed tasks (each ships as code + test + pasted CI output, rule R4)

| ID | Task | What “done” means (acceptance test) | Est. |
|---|---|---|---|
| **P1-1** | **Task contract & StepRecord completion** (§19.1) — store `raw_request_body` (or hash), `rung`, `policy_decision`, `context_contract_tokens`, `execution_started`, `settled`, `verified`, `retry_of`, `budget_ms`, `latencies_ms[]` per step | Unit tests over `AuditLog.toJson` for every field; one real audit file from a device run shows all fields | 16 h |
| **P1-2** | **Context contract pre-flight** (§13) — before every request assert `system + task + history + image + max_tokens ≤ context`; refuse with `INSUFFICIENT_CONTEXT` | Tests: over-budget prompt blocked with reason; under-budget passes; default Termux ctx raised to 8192 (closes H6/R1) | 8 h |
| **P1-3** | **Recovery ladder** (§14) — T1 shorter prompt → T2 re-observe → T3 ask user → T4 stop; LoopGuard verdicts feed the ladder instead of only aborting | JVM tests: 3× same action on same screen ⇒ ladder steps fire in order; `repeated_action_triggers_recovery_not_infinite_loop` (§30) green | 16 h |
| **P1-4** | **Verification quality** — node-level change detection (not just `sameHash`), screen settle already present (SettleWatcher), `done` must carry a human-readable success condition that the verifier checks | Tests for screen-change detection; `done` without condition → run recorded UNVERIFIED | 16 h |
| **P1-5** | **Scroll/press semantics contract** — extract pure `scrollToGesture(direction)` (finger-up = scroll down) + exhaustive unit tests; align `press` keys with §17.1 (`enter` added, decide on extras); `wait` clamp decision | `scroll_up_and_scroll_down_move_opposite_directions` (§30) green; parser tests for every press key | 12 h |
| **P1-6** | **Failure taxonomy + RunStatus machine** (§6) — `NOT_STARTED/RUNNING/SUCCEEDED/FAILED/TIMED_OUT/CANCELLED/RECOVERING/INTERRUPTED/UNVERIFIED` mapped from every error path | Exhaustive `when` tests over error paths; no path returns an unmapped status | 12 h |
| **P1-7** | **Diagnosability** — capture raw **request** body (redacted: no Authorization) + record enforcement **rung**; optional grammar/response_format split behind a flag | Audit line contains rung + request hash; E4 experiment closed | 12 h |
| **P1-8** | **Multi-benchmark suite** (§29) — `benchmarks/*.yaml` runner (JSON output, medians/p90), including the existing image-payload + prompt + throughput suites | One command produces `docs/BENCHMARKS.md` with p50/p90; numbers labeled with device/server/model/prompt-revision | 16 h |
| **P1-9** | **Phone-only smoke proof** — scripted device run: start app → speak task → real multi-step task → stop; screenshot + audit zip attached to the report | Task completes without babysitting; screenshots + audit in the report (rule R6) | 8 h |
| **P1-10** | **Coverage gate** on `:app` core packages (parser, policy, loop, backend) ≥80% (§13), CI-enforced | CI fails below threshold; current baseline measured first | 8 h |

Total reference estimate ≈ **124 h**. Order: P1-2 → P1-1 → P1-7 (diagnosability) → P1-3 → P1-5 → P1-6 → P1-4 →
P1-8 → P1-9 → P1-10 (each independently mergeable, R7).

**Not in Phase 1** (explicitly deferred): provider registry/onboarding (P2), on-device engine (P6/Phase 6),
native tool-calls rung, cloud screenshot consent UI (P1-adjacent but product-facing — see D7), persistence/Room.

## Open decisions (master prompt §27 + conflicts found in audit) — need human answers

| ID | Decision | Options | My recommendation |
|---|---|---|---|
| D1 | License | (repo already Apache-2.0) keep / change | **Keep Apache-2.0** [VERIFIED current] |
| D2 | Distribution | Play (age-gated) / F-Droid + sideload / GitHub Releases / notarized iOS later | F-Droid + GitHub Releases first (autonomy users), Play after age-gate policy review |
| D3 | Provider shortlist (Phase 2) | llama.cpp/Termux · KoboldCpp/Ollama/llama.cpp on PC · OpenRouter · Ollama+cloud key · OpenAI-compatible cloud · provider OAuth | **Shortlist:** Termux llama.cpp (default, local-only), OpenRouter, generic OpenAI-compatible cloud; OAuth later |
| D4 | On-device engine | llama.cpp NPU-first / fastest Android CPU build / don’t decide until Phase 6 | Defer to Phase 6 with a benchmark gate (never decide by assumption) |
| D5 | PC-agent language | none (defer) / Java+ADB / Python+ADB / Kotlin+adb / C+++adb | Defer (not release-blocking); if forced: **Python+ADB** for iteration speed |
| D6 | Approval strictness | paranoid / hybrid / least-friction / per-task | **Current = hybrid** (confirm risky + hard-block set). Keep as default; expose strictness switch later |
| D7 | Cloud screenshots | per-provider consent, default **no cloud** | Keep **no-cloud default** (localOnly=true) [VERIFIED current]; consent UI in Phase 2 |
| D8 | Min Android API | 30+ / 31+ / 33+ | **30+** — matches current minSdk (takeScreenshot needs 30) [VERIFIED] |
| D9 | App name & package | Public name: **CRADEL**; Android ID: `dev.phoneagent` | Use CRADEL publicly; retain the existing technical package/application ID for compatibility. |
| D10 | Audit retention | 30/90/365 days / keep forever | **90 days default + manual export keeps forever** (privacy vs debugging) |
| D11 | First-run path | permissions first / speak first / connect model first / install local model first | **Speak first** with graceful fallbacks (matches “talk to it before it does anything”) |
| D12 | Openness labels | full OSS / core-open + optional packs / open-core | Full OSS (matches Apache-2.0 + autonomy pillar) |
| **D13** | **APK committed to git** (audit conflict with rule 3.1) | keep committing / move to Actions artifacts only | **Move to Actions artifacts + Releases**; stop committing `dist/*.apk` |
| **D14** | **grammar + response_format sent together** (rule 9.2 conflict) | test matrix first / disable grammar until tested | **Disable grammar by default until E2 matrix passes**; never both at once |
| **D16** | Action vocabulary drift (G7: `enter` missing, `lock`/`notifications` extra, wait 10 s vs 5 s, no `request_screenshot`) | align to §17.1 / ratify current set as the contract | **Add `enter`, ratify the extra press keys, keep wait clamp at 10 s (safer than 5 s), defer `request_screenshot` to Phase 5** — ratify in tests either way |

## Approval requested

Reply with **“approve Phase 1”** (plus any decision overrides) and implementation starts with P1-2 → P1-1.
Until then: **no production code will be changed** (§29.5).
