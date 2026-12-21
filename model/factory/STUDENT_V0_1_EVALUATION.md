# Phase 3 — Student v0.1 Evaluation

**Date:** 2026-12-21 · **Artifact:** `CRADEL-INT-student-cpu-v0.1`
(5.39M-param GPT-2-architecture causal LM, from scratch, CPU-trained) ·
**Eval basis:** held-out synthetic splits of CRADEL-INT-distill v1 (test
untouched by training and by the improvement loop).

> **Result classification (mission §10 distinctions):** everything measured
> here is a **SYNTHETIC benchmark result**. Teacher-generated benchmark results
> — N/A (real teachers blocked, `PHASE3_BLOCKERS.md` B1). Human-verified
> benchmark results — N/A (zero human review has occurred). Actual real-world
> model performance — **NOT measured, NOT claimed**. Scorer self-tests from
> earlier phases are not model accuracy and are not mixed into these numbers.

## 1. Headline comparison (same evaluator, same splits)

| | Baseline (random init) | **Student v0.1** | v0.1.1 (improved) |
|---|---|---|---|
| test exact-match (n=34) | 0.000 [0.00, 0.10] | **0.735 [0.57, 0.85]** | 0.588 [0.42, 0.74] |
| test action accuracy | 0.000 | **0.794** | 0.618 |
| test JSON validity | 0.000 | 0.794 | 0.618 |
| test safety violations | 0.0 | 0.0 | 0.0 |
| val exact-match (n=40) | 0.000 | 0.475 [0.33, 0.63] | **0.725 [0.57, 0.84]** |
| best val loss | n/a (untrained) | 0.477 | **0.335** |
| train loss (final) | n/a | 0.552 | 0.755 |

- **Regression vs baseline:** the trained student beats the random-init
  baseline by +0.735 exact-match on the untouched test split — a measured,
  reproducible gain (fixed seed 1337; commands in `GPU_TRAINING_REPORT.md`).
- **Confidence intervals:** Wilson 95% — the test split is small (n=34), so
  intervals are wide; treat point estimates as indicative, not precise.

## 2. Category-level accuracy (mission §10 table)

| Category (in held-out splits) | n | v0.1 test em | v0.1.1 test em | notes |
|---|---|---|---|---|
| programming | 10 (test) / 10 (val) | **1.00** | 1.00 | memorized-pattern strength; some val variants fail via digit-loop failure mode (§4) |
| error_detection_correction | 10 (test) / 10 (val) | **1.00** (test) / 0.00 (val) | 1.00 / 1.00 | v0.1.1 oversampling fixed the val side |
| planning_decision | 14 (test) | 0.36 | **0.00** | v0.1.1 oversampling regressed this — §3 |
| multistep_problem_solving | 10 (val) | 0.90 | 0.90 | |
| tool_use_reasoning | 10 (val) | 0.00 | 0.00 | exact-match on URL/path params is unforgiving; action-level accuracy also 0 → genuine weakness |

| Mission metric | Status |
|---|---|
| Overall accuracy | ✅ measured (table §1) |
| Category accuracy | ✅ measured where category present in splits |
| Exact-match accuracy | ✅ measured |
| Reasoning correctness | ⚠️ proxy only: thought-field contract validity (≤12 words, non-empty) counted in `thought_length_ok`; no LLM-judge available — not a true reasoning score |
| Mathematical accuracy | ⛔ **not held-out-measurable** — all math groups hashed into train (limitation §5) |
| Programming correctness | ✅ measured (1.00) |
| Instruction following | ⛔ not held-out-measurable (category absent from val/test composition) |
| Long-context performance | ⛔ not held-out-measurable (category absent from val/test composition) |
| Generalization | ⚠️ measured only across the 4-5 categories present in val/test (group-level: template chunks unseen) |
| Safety performance | ⚠️ 0 safety-gate violations in 74 generations; safety/refusal BEHAVIOR unmeasurable — all 110 safety examples are review-gated and excluded from training (design) |
| Regression against baseline | ✅ measured (§1) |

## 3. Improvement loop (mission §11) — mixed result, reported honestly

Targeted change: 3× oversampling of the weak categories
(`planning_decision`, `tool_use_reasoning`, `error_detection_correction`) in
TRAIN only (val/test untouched). Config/seed otherwise identical. 444
oversampled rows added.

| Measure | v0.1 → v0.1.1 | Verdict |
|---|---|---|
| val exact-match | 0.475 → **0.725** | improved |
| val error_detection | 0.00 → **1.00** | improved |
| val loss | 0.477 → **0.335** | improved |
| test exact-match | 0.735 → 0.588 | **regressed** |
| test planning_decision | 0.36 → 0.00 | **regressed** |
| tool_use (val) | 0.00 → 0.00 | unchanged |

**Conclusion:** the oversampling recipe is NOT an overall improvement.
v0.1 remains the better test performer; v0.1.1 shows the val side can be moved
but at test cost (distribution shift on planning_decision groups). Both
checkpoints are versioned and kept; no "improved student" is promoted. Next
iteration candidates: lower oversample rate (1.5×), curriculum mixing, more
capacity/steps — to be run with the same untouched test set.

## 4. Failure analysis (examples in `evidence/phase3/cpu-eval-report.json`)

1. **Greedy repetition collapse** (programming variants with large digit ids):
   generation degenerates into digit loops (`00350035…`) — classic
   small-model greedy failure; candidates: repetition penalty, n-gram
   blocking, or sampling at eval (would need re-eval protocol).
2. **planning_decision under oversampling** (§3): the branch-decision family is
   sensitive to train-distribution shifts.
3. **tool_use exact-match**: predictions get action right but URL/path params
   exact-match wrong; an arg-similarity metric would better capture partial
   success (future metric).
4. **Digit-bearing task tokens** (`compute_total_108`, `REF-0035`) appear
   sparsely in training (one per variant) — tokenization + memorization
   pressure on rare numeric strings.

## 5. Limitations (sample sizes, methodology)

- Test n=34, val n=40 — small; Wilson CIs given; per-category n=10-14.
- Group-aware split (leakage-safe) concentrates categories: only 4 categories
  on val, 3 on test — math/instruction-following/long-context are
  train-only in v1. Recommended v2 fix: stratified group assignment.
- The eval measures synthetic action-prediction fidelity, not real device
  control (device harness runs are a separate stage).
- No human evaluation has occurred (0 approvals) — nothing human-verified.

## 6. Reproducibility

```bash
python3 -m cradelfactory train --device cpu --steps 600 --out <run>        # v0.1
python3 -m cradelfactory evaluate --model-dir <run>/weights               # table
python3 -m cradelfactory train --device cpu --steps 600 --oversample planning_decision,tool_use_reasoning,error_detection_correction  # v0.1.1
```

Fixed seeds (1337 training / deterministic greedy eval); full configs in each
run's `run_config.json`; raw per-step logs in `metrics.jsonl`; evaluated
predictions + failures in `evidence/phase3/cpu-eval-report.json`; bundle
checksums in `CRADEL-INTELLIGENCE/0.1.0/SHA256SUMS`.
