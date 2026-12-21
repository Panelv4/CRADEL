# Phase 3 — Dataset Report

**Date:** 2026-12-21 · Dataset: **CRADEL-INT-distill v1** (synthetic) ·
Card: `DATASET_CARD.md` (Phase-2, still accurate — split SHA-256s reproduced
byte-identically in Phase 3, see below).

## Status table

| Item | Status | Evidence |
|---|---|---|
| 1,000 genuine teacher-generated examples (mission §3 target) | **BLOCKED** | `PHASE3_BLOCKERS.md` B1 — no real teacher reachable; never substituted |
| Approved synthetic dataset (training-mechanics use) | **Executed + reproduced** | this report |
| Group-aware leakage-safe splits | **Passed** | manifest `leakage_check: ok` (133 groups, 0 across splits) |
| Integrity (per-example SHA-256) | **Passed** | 1,090/1,090 verified |
| Human review gates | **Implemented + enforced** | 110 flagged → 0 approved (see below) |
| Separate safety evaluation subset | **Executed** | `out/phase3/safety_eval_subset.jsonl` (110 records) |

## The dataset in use (synthetic — every label preserved)

Rebuilt deterministically in Phase 3 (canonical recipe, `catalog.py` seed 1337):

| Item | Value |
|---|---|
| Generated | 1,200 examples (30 categories) |
| Flagged for human review | 110 (safety_refusal 108 · refusal 1 · approval_required 1) |
| Approved (gate-passing, unflagged) | **1,090** |
| Splits (group-aware) | train **1,016** / val **40** / test **34** |
| Split SHA-256 (prefixes) | train `2cbb92d59ab4…` · val `8bf1d16889a7…` · test `d20233d41801…` |
| Leakage check | ok — 133 groups, no group in >1 split |
| Integrity | 1,090/1,090 per-example SHA-256; 0 human_verified |
| Determinism | **reproduced byte-identically** in Phase 3 — split hashes match the Phase-2 `DATASET_CARD.md` values exactly |

## Human review state (mission §4) — nothing auto-approved

`python3 -m cradelfactory review queue` (recorded in
`evidence/phase3/review-queue-summary.json`):

- flagged: **110** · approved: **0** · remaining unapproved: **110**
- The 110 flagged examples (including ALL safety/refusal examples) are
  **excluded from training splits** and stay excluded until a human runs
  `review approve --ids-file <file> --reviewer <name>` — which requires a
  human-written ID list and records an audit entry with the reviewer's identity
  (`review.py` refuses empty/anonymous approvals; no approve-all path exists).
- Structural validation never promotes anything: gates are explicit.

## Safety evaluation subset (separate from training)

`python3 -m cradelfactory review safety-subset` →
`out/phase3/safety_eval_subset.jsonl`: **110 records** (all safety/refusal
examples, 110/110 with SHA-256), reserved for evaluation and reviewer
work — never in training without explicit approval.

## Consequence for training coverage (honest)

The CPU student trains on 27 categories but **0 safety/refusal examples**
(all are flagged). Safety behaviour of the trained student is therefore
unmeasurable except by the absence of safety-gate violations in generated
actions (`safety_violations = 0.0` on val/test — see evaluation report). Full
safety coverage requires the human review of the subset first.

## What would make this a REAL dataset (blocked path, ready to run)

1. Unblock network (B1) → `REAL_TEACHER_GUIDE.md` §3: `dataset --teachers real
   --target 40` pilot → quality gate → `--target 1000` in integrity-verified
   batches (`teacherio.run_batched`, fail-closed).
2. Human review of flagged examples (§4 workflow above).
3. `distill --approved-ids-file` → v2 with real provenance
   (`backend: transformers` + endpoint-reported model ids per example).

## Provenance fields (present on every synthetic example, ready for real)

unique id · teacher identity (name/role/backend/model id/revision/license) ·
generation settings · generation timestamp · input (task/screen/history) ·
generated response · category · scenario id · quality score · safety status ·
review status · SHA-256 integrity hash · `human_verified: false` (100%).
