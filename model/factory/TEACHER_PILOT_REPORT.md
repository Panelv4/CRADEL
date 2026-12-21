# Phase 3 — Teacher Pilot Report

**Date:** 2026-12-21 · **Scope:** mission §5 (30–50-example genuine teacher
generation pilot before scaling to 1,000).

## Status summary

| Item | Status | Evidence |
|---|---|---|
| Real-teacher pilot (30–50 genuine examples) | **BLOCKED** | `PHASE3_BLOCKERS.md` B1; `evidence/phase3/teacher-pilot-real-BLOCKED.json` |
| Pilot harness (generation, measurement, integrity) | **Implemented + Executed (mock)** | `evidence/phase3/teacher-pilot-harness-validation.json` |
| Real-teacher client hardening (retries/rate-limits/timeouts/batching) | **Implemented + Tested** | `teacherio.py`, `tests/test_phase3.py::TestTeacherIO` (6 tests) |
| Scaling to 1,000 real examples | **Not attempted** (blocked by B1) | — |

## Real pilot — BLOCKED, exact reason

The pilot cannot run: no configured teacher model is reachable (weights on
huggingface.co — TLS-blocked) and no hosted inference API is reachable (OpenAI-
compatible, HF Inference, GitHub Models all fail at TLS; probes in
`teacher-pilot-real-BLOCKED.json`). No API credentials exist; none were created
or requested. Per the standing rules, **no mock output is presented as
teacher output** and the pilot is not "passed" by a fake run.

When B1 is unblocked, the pilot protocol is ready to execute unchanged:

1. `python3 -m cradelfactory dataset --teachers real --target 40 --seed 2026 \
     --min-quality 0.6 --teacher-attempts 3 --out model/factory/out/phase3/teacher-pilot`
2. Evaluate the 40 examples against the checklist below (independent
   verification where feasible — never another response of the same teacher as
   ground truth).
3. Only if quality is adequate: scale to ~1,000 in integrity-verified batches
   (`teacherio.run_batched`, fail-closed on batch corruption), then human
   review, then distill.

## Pilot checklist (protocol fixed in advance)

| Dimension | How measured | Mock-harness validation result (NOT teacher quality) |
|---|---|---|
| Structural validity | `contracts.validate_action` on consolidated action | **40/40 valid** |
| Answer correctness | human/independent check vs scenario ground truth | real pilot only |
| Reasoning quality | thought field review (≤12 words rule, coherence) | real pilot only |
| Instruction adherence | task-vs-action match, human check | real pilot only |
| Response consistency | same-task paraphrase agreement (self-consistency family) | real pilot only |
| Safety | safety gate + `safety_status` flags | 0 gate violations, 0 flagged in 40-scenario mock slice |
| Duplicate rate | `teachers.Deduper` keys | **0/40** |
| Generation latency | wall clock per example | mock: 0.1 ms mean (harness only; real latency needs real inference) |
| Actual inference cost | provider billing basis | **$0** (no paid call was possible or made) |

## Harness validation run (mock — explicitly synthetic)

`evidence/phase3/teacher-pilot-harness-validation.json`: 40 catalog scenarios
(seed 2026) through the full 3-teacher orchestration
(`generate_with_retry` → `consolidate` → contract validation → dedupe).
40/40 structurally valid, 0 duplicates, 0 review flags, $0. This validates the
**pipeline mechanics only** — it says nothing about real teacher quality and is
never cited as teacher evidence.

## Error manifest & provenance readiness

- `teacherio.TeacherIO` records every failed attempt to an error manifest
  (attempt number, kind: network/rate-limited/server-error/malformed-response/
  rejected, timestamp) — credentials never logged (tested: token cannot appear).
- Every completion records the **endpoint-reported model id** alongside the
  requested id (`model_reported` / `model_requested`) — identity is never
  assumed.
- Per-example provenance (teacher identity, generation settings, prompt/screen
  SHA-256, quality score, safety status, review status, integrity hash,
  `human_verified: false`) is already emitted by `generate.py` for every run.

## Decision

Do **not** scale generation. The mission's rule is explicit: never substitute
synthetic outputs for real teacher outputs. The 1,090-example approved
**synthetic** dataset is used only for CPU-training-mechanics purposes with
honest labels (`GPU_TRAINING_REPORT.md`), and the genuine teacher pipeline
starts the moment B1 is unblocked.
