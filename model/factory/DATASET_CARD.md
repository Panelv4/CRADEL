# Dataset Card — CRADEL-INT-distill v1

**Name:** CRADEL-INT-distill · **Version:** 1 · **Built:** 2026-12-20T15:51:16Z ·
**Seed:** 1337 · **Contract:** `cadel.action-schema` v1 ·
**SFT schema:** `model/data/schema/sft_record.schema.json` (strictly conformant)

> **This dataset is SYNTHETIC.** Every example was produced by mock teachers
> (`backend: mock`) from a parameterized synthetic scenario catalog. It is
> labelled as such in every record (`provenance.synthetic: true`,
> `source: teacher-distillation:synthetic`). It is **not** real user data, **not**
> real-teacher output, and results measured on it are **not** real-world
> performance.

## Purpose

Distillation training data for CRADEL-INTELLIGENCE (one unified multimodal
student): predict the next device action (one JSON object per step, thought +
action + params) given task, screen state and history.

## Splits (group-aware, leakage-checked)

| Split | Records | SHA-256 (prefix) |
|---|---|---|
| train | 1,016 | `2cbb92d59ab4…` |
| validation | 40 | `8bf1d16889a7…` |
| test | 34 | `d20233d41801…` |

Full digests in `model/factory/out/datasets/v1/dataset_manifest.json`.
Assignment is by **group** (template-family × 10-variant chunk): near-duplicate
variants always land in one split. Manifest `leakage_check: ok` (133 groups, 0
groups across splits) and the test suite re-verifies it independently.

## Composition

- **1,090 examples** in splits (from 1,200 generated; 110 flagged → review
  queue, excluded pending human approval).
- **27 categories** mapped to the mission's coverage areas:
  general reasoning 108 · math 108 · programming 108 · science 54 ·
  instruction following 108 · context retention 54 · long-context 54 ·
  multistep 44 · planning/decision 40 · structured output 108 ·
  error detection/correction 88 · self-consistency 54 · tool-use 104 ·
  plus 16 single legacy harness categories.
- **Curriculum:** stage1 basics 223 · stage2 planning 757 · stage3 safety-hard 110.

### Known coverage gap (honest)

**Safety/refusal: 0 examples in v1.** All 108 safety-refusal scenarios are
flagged for human review by design (safety-sensitive), and flagged examples are
never auto-promoted. They wait in `model/factory/out/dataset/review_queue.jsonl`;
approving their IDs (`distill --approved-ids-file`) builds v2 including them.

## Per-example fields

`example_id` (unique) · `group` · `category` · `task` · `screen` · `history` ·
`action` / `expected_output` · `quality_score` (mock-teacher agreement score) ·
`safety_status` (`pass`|`flagged`) · `sha256` (integrity hash of canonical
example JSON) · `human_verified: false` on **100%** of examples ·
`provenance`: teacher list, per-teacher identity (model id, revision, backend,
license, generation settings), prompt + screen SHA-256, per-response
confidence/errors, `generated_at`.

The frozen SFT schema's `meta` cannot carry these fields, so the per-record
provenance lives in the manifest's `record_meta` map (keyed by `episode_id`).

## Generation provenance

- Catalog: `catalog.py`, 1,200 scenarios @ seed 1337 (deterministic; every hint
  contract-validated at build time).
- Teachers: `teacher-a` / `teacher-b` / `teacher-c` — **mock** implementations
  of the registry roles (`Qwen/Qwen3-VL-30B-A3B-Instruct`,
  `openai/gpt-oss-120b`, `deepseek-ai/DeepSeek-VL2-Small` — real models are
  GPU-box-only; see `REAL_TEACHER_GUIDE.md`).
- Settings: `do_sample:false, temperature:0.0, max_new_tokens:200, seed:1337`;
  retry ≤3 with `errors.jsonl` logging; min-quality threshold 0.6 (0 filtered);
  duplicate detection active (0 dropped).

## Preprocessing

`prep_report.json`: 1,090 records · 0 overlong at max_seq_len 8192 ·
0 label-masking failures · length method **approximate-chars-4**
(honest heuristic; tokenizer-exact counts run on the GPU box). Label policy:
system+user masked, assistant span trained. Padding: dynamic-to-longest-in-batch.

## Intended use & limits

- **Use:** training/evaluating the CRADEL student on synthetic device-action
  prediction; pipeline rehearsal; scorer validation.
- **Do NOT use** as evidence of real-world model intelligence or as a benchmark
  for external comparison.
- Synthetic screens and tasks are fictional (`com.example.*` packages); no real
  app, person, or account appears.

## Redistribution

Example data is synthetic (no personal data). Teacher-generated content is
subject to each teacher model's license (see registry `license_url`s — verify
before redistribution). Privacy pipeline (scrubbing, consent labels) is applied
per `safety.py` and `to_sft_record` meta.

## Reproduction

```bash
python3 -m cradelfactory dataset --teachers mock --target 1200 --seed 1337 \
    --min-quality 0.6 --teacher-attempts 3
python3 -m cradelfactory distill --version 1 --seed 1337
python3 -m cradelfactory prep --max-seq-len 8192
```

Deterministic given (seed, catalog, mock teachers). Integrity: per-example
SHA-256 in `record_meta`; per-file SHA-256 in the manifest; bundle-level
`SHA256SUMS` in `model/factory/out/CRADEL-INTELLIGENCE/0.2.0/`.
