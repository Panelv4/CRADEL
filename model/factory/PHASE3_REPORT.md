# CRADEL-INTELLIGENCE — Phase 3 Report
## Real-Teacher Activation & First Student Model v0.1

**Date:** 2026-12-21 · **Branch:** `arena/10a8fb1c-cradel` · **Base:** `7f03b70`
(PR #48 merge, verified) · **User directive:** "Use cpu" ·
**Real expenditure: $0.00**

## Verdict

| Milestone component (mission §16) | Status |
|---|---|
| Real teacher inference | ❌ **BLOCKED** (network allowlist — `PHASE3_BLOCKERS.md` B1) |
| Genuine teacher-generated data | ❌ **BLOCKED** (same) — never substituted |
| Human-reviewed training examples | ❌ **NOT DONE** — 0 approvals by design (needs a human) |
| Leakage-safe dataset splits | ✅ **Passed** (133 groups, 0 leakage, reproduced byte-identically) |
| Training pilot (50 steps, measured) | ✅ **PASSED** (CPU, per user directive) |
| Completed student training | ✅ **Executed** — CPU student v0.1 (600 steps, real gradients) on **synthetic** data |
| Independent evaluation | ✅ **Executed** — held-out synthetic test split, baseline comparison, CIs |
| Verified model weights | ✅ **Verified** — `CRADEL-INTELLIGENCE/0.1.0` bundle, 15/15 SHA-256 |
| Reproducible training evidence | ✅ (configs, seeds, per-step logs, manifests, checksums) |

**"CRADEL-INTELLIGENCE STUDENT v0.1 — FIRST GENUINELY TRAINED MODEL": NOT
COMPLETE as defined** (real-teacher data requirement unmet). What exists is
the first **genuinely CPU-trained** student with verified weights and honest
labels — trained on synthetic mock-teacher data, evaluated on synthetic
benchmarks, never presented as more than that.

## 1. Ground truth (mission §1) — verified before any change

- Branch/base: `arena/10a8fb1c-cradel` @ `7f03b70` = PR #48 merge (Phase 1
  PR #47, Phase 2 PR #48 in history). Baseline tests re-run: 92/92.
- Phase-2 claims audited against the repo: documented canonical run
  (1,200/1,090/110/133 groups/1,090 SHA-256) verified in merged reports AND
  **reproduced byte-identically in Phase 3** (split SHA-256s match the
  DATASET_CARD). All Phase-2 docs read (PHASE2_REPORT, REAL_TEACHER_GUIDE,
  GPU_EXECUTION_PLAN, TRAINING_RUNBOOK, DATASET_CARD); registry/configs
  inspected. Baseline smoke green.
- Newly discovered & fixed (regression-tested): smoke/pipeline default-args
  clobbering of `out/dataset` (`TestCanonicalRecipeDefaults`); `out/`
  snapshot-exclusion hazard → durable evidence now committed under
  `model/factory/evidence/phase3/`; `Path("")` truthiness in `cmd_train`/`review`.

## 2–5. Real teachers, real data, review, teacher pilot

- **Real-teacher access (§2):** investigated exhaustively — HF + 5 hosted
  inference APIs all fail at TLS (HTTP 000, rc=35); sandbox egress allowlist is
  the cause; no credentials exist or were created. Registry identifiers/licenses
  recorded; the hardened client (`teacherio.py`: bounded retries, 429
  handling, timeouts, batching, error manifests, identity recording) is
  implemented and tested (6 tests). **Nothing mock ever substituted.**
- **Real data (§3 target 1,000):** **BLOCKED**. The approved synthetic dataset
  (1,090) is used only for training-mechanics with labels. Full per-example
  provenance fields are implemented and present.
- **Human review (§4):** workflow implemented (`review.py` + CLI: queue /
  approve / safety-subset); 110 flagged remain **0 approved** (audit-logged,
  identity-required approval; no auto-promote path exists). Separate safety
  evaluation subset established (110 records, digest in evidence).
- **Teacher pilot (§5):** real pilot **BLOCKED** (B1); harness validated on
  mock (40/40 structurally valid, 0 dupes — explicitly not teacher-quality
  evidence). Protocol frozen in `TEACHER_PILOT_REPORT.md`.

## 6. Student readiness (mission §6) — architecture change, honestly

The registry student (Qwen3-VL-8B) is unreachable (B1) and untrainable here
(no GPU per hardware record; 3.8 GB RAM; 11 GB disk). Mission §6 authorizes
change under hardware constraints → CPU student: GPT-2-architecture
5,391,872 params, from-scratch init (no external weights), byte-level BPE
2,048 vocab (trained on train split only), max_seq 1024 (0 truncations),
same one-action-JSON contract. Regression-tested
(`tests/test_phase3.py::TestCpuStudent`). It is labelled `CRADEL-INT-student-cpu-v0.1`
everywhere and is **not** presented as the registry student or the final
unified multimodal student.

## 7–9. Hardware, pilot, training

- **GPU/hardware (§7):** exact resources measured (`PHASE3_BLOCKERS.md` B2:
  2-core Xeon 2.6 GHz, 3.8 GB RAM, no GPU, 11 GB disk). CPU directive honored;
  $0 spend; no free-tier claims made without verification.
- **Pilot (§8):** 50 steps — loss 7.39→3.73, val 4.22, 1.31 steps/s, 44.3 s,
  checkpoint resume verified 50→60. **Passed** → full run.
- **Training (§9):** v0.1 600/600 steps, train loss 0.552, best val loss
  0.477, 0.58 s/step, 357 s, checkpoints every 50 (keep-3), resume-capable,
  seed 1337. Untouched test set never seen by training.

## 10–11. Evaluation & improvement loop

- Independent evaluation on held-out splits with Wilson CIs, per-category
  accuracy, exact-match, safety violations, failure examples, and a
  random-init baseline: **test exact-match 0.735 [0.57, 0.85] vs baseline
  0.000** — synthetic-benchmark-labelled throughout
  (`STUDENT_V0_1_EVALUATION.md`).
- Improvement loop (§11) ran one controlled iteration (3× oversampling of
  weak categories): val 0.475→0.725 but test 0.735→0.588 — **mixed, reported
  honestly, no blanket improvement claimed**; v0.1 retained as the better
  test performer; both versions kept.

## 12. Export (mission §12)

`model/factory/out/CRADEL-INTELLIGENCE/0.1.0/`: real weights
(`model.safetensors` + `config.json` + `tokenizer.json` +
`tokenizer_config.json` + `generation_config.json`), `VERSION.json`,
`model_config.json`, `training_manifest.json`, `dataset_manifest.json`,
`teacher_provenance_manifest.json` (synthetic-labelled),
`evaluation_report.json`, `MODEL_CARD.md`, `REPRODUCE.md`, `SHA256SUMS`
(**15/15 verified**). No pending artifact is labelled as trained.

## 13. Documentation (mission §13)

`PHASE3_REPORT.md` (this) · `TEACHER_PILOT_REPORT.md` · `REAL_DATASET_REPORT.md`
· `GPU_TRAINING_REPORT.md` · `STUDENT_V0_1_EVALUATION.md` ·
`PHASE3_BLOCKERS.md`. Status labels used throughout: implemented / executed /
passed / failed / blocked / not-attempted. Evidence: `evidence/phase3/`
(12 committed files) + reproducible commands with fixed seeds.

## 14. Testing (mission §14)

**109/109 tests green** (92 prior + 17 Phase-3: CPU training/masking/resume/
eval shapes, teacher-I/O retry/rate-limit/timeout/credential policy, batch
integrity fail-closed, review workflow, canonical-recipe regression,
real-teacher fail-closed in both environment states). Smoke + device smoke
green. Regression tests added for every discovered issue (§1 list).
Real-teacher integration tests: blocked (B1) — fail-closed tests cover the
gate.

## 15. What is blocked vs done (one-line summary)

- **Done:** everything feasible — readiness audits, hardening, review
  workflow, canonical dataset reproduction, CPU pilot + real training +
  independent eval + verified export + six reports + 109 tests.
- **Blocked (exact):** real teacher inference/data (network allowlist — needs
  `huggingface.co` or one inference API host + credentials, or any
  HF-reachable machine running `REAL_TEACHER_GUIDE.md`), GPU-box training of
  the registry student, and human review approval (needs a human decision).
- **Spent:** $0.00. Ceilings ($2/h × 8 GPU-h) untouched.
