# CRADEL-INTELLIGENCE — Phase 2 Report
## Real-Teacher Data Generation & First GPU Training

**Date:** 2026-12-20 · **Branch:** `arena/68173db6-cradel` · **Base:** PR #47 merge `20ed3cd`
**Verdict:** every offline-feasible Phase-2 task is IMPLEMENTED, TESTED and EXECUTED
(92/92 tests; canonical 1,200-example evidence run completed). The three
GPU/network-dependent goals — real-teacher inference, the 50-step GPU pilot, and
student training — are **BLOCKED in this environment** (exact blockers below),
with a ready-to-run GPU execution plan (`GPU_EXECUTION_PLAN.md`).

> **Honesty labels used throughout.** "executed" = this sandbox actually ran it.
> "blocked" = impossible here, with the failing probe recorded. Nothing in this
> report is mock output presented as real, and no example is labelled
> human-verified.

---

## 1. Ground truth established before modifying anything (mission §1)

| Check | Result (verified 2026-12-20) |
|---|---|
| Branch / base | `arena/68173db6-cradel` @ `20ed3cd` = PR #47 merge commit |
| Working tree at start | clean |
| PR #47 | merged 2026-12-20T15:16:17Z (`gh pr view 47`) |
| Factory baseline | `make factory-test` → **66/66 OK** before any Phase-2 edit; rehearsal report read and its claims spot-checked |
| Teacher configs + identifiers | `registry.py` read first-hand: teacher-a `Qwen/Qwen3-VL-30B-A3B-Instruct`, teacher-b `openai/gpt-oss-120b`, teacher-c `deepseek-ai/DeepSeek-VL2-Small`, student `Qwen/Qwen3-VL-8B-Instruct`; every entry carries `license_name` + `license_url` ("see model card — verify before redistribution") and `identifier_status: "unverified-sandbox"` until `check --online` |
| Download requirements | 4 registry models ≈ 172 GB total (`registry.py` storage fields) |
| `TRAINING_RUNBOOK.md` | exists; steps re-read and used as the pilot template in `GPU_EXECUTION_PLAN.md` |
| Existing tests + smoke | 66/66 + `make factory-smoke` green at baseline |
| **HF hub reachable?** | **NO** — `curl -o /dev/null -w "%{http_code}" https://huggingface.co` → `000` (SSL_ERROR_SYSCALL) |
| **GPU?** | **NO** — `nvidia-smi` absent; `check_or_reject` reports 0 GB VRAM |
| **torch/transformers?** | **NO** — `import torch` fails; pypi is reachable but CPU wheels cannot host 30B/120B teachers |
| **Paid-GPU authorization?** | **NO** — mission forbids spending without explicit approval; none given |

## 2. Real-teacher readiness (mission §2)

**Implemented** (`teachers.py`, `generate.py`, `cli.py`, `catalog.py`):

- **Multiple teachers with role separation** — teacher-a perception / teacher-b plan /
  teacher-c critic, sequential loading via `TeacherPool` (never assumes models fit
  in VRAM together). `TransformersTeacher` for the GPU box; `MockTeacher` /
  `ScriptedTeacher` for offline rehearsal.
- **Never silently substitute mocks** — `dataset --teachers real` calls
  `_pool_real()`, which hard-fails (exit 2) without the GPU stack. Regression test
  `TestRealTeacherFailClosed` pins this. There is no code path that serves mock
  output when real was requested.
- **Structured generation + schema validation** — every teacher response is
  validated against `cadel.action-schema` v1 (`contracts.validate_action`), exact
  one-JSON-object output rule enforced (`_parse_json`).
- **Reproducible generation settings** — `teachers.GEN_SETTINGS`
  (`do_sample:false, temperature:0.0, max_new_tokens:200, seed:1337`) recorded in
  every example's provenance.
- **Teacher identity + version per example** — `BaseTeacher.identity()` →
  `{name, role, backend, model_id, model_revision, tokenizer_id, params,
  license_name, generation}` stored under `provenance.teacher_identities` (×3).
  `backend` is explicit (`mock`/`scripted`/`transformers`) — mock examples can
  never claim a real backend (pinned by test).
- **Input provenance** — `provenance.prompt_sha256` (SHA-256 of the exact model
  input rendering) + `provenance.screen_sha256` + `generated_at` per example.
- **Error logging + bounded retry** — `teachers.generate_with_retry` (default 3
  attempts) logs every failed attempt to `errors.jsonl` with attempt numbers;
  never hides a failed stage. (Clean mock runs produce no error file — the policy
  is exercised by `TestRetryPolicy` and `test_errors_jsonl_written_for_retries`.)
- **Duplicate detection** — `teachers.Deduper` on normalized
  (task, screen, action) keys. Catalog verified collision-free at 1,200 with the
  real `dedupe_key` before the run; the run dropped 0 duplicates.
- **Quality filtering** — `--min-quality` threshold rejects below-threshold
  examples (`quality_filtered` counter + audit entries); test proves rejection.
- **Safety filtering** — per-action safety gate (`safety.action_safety_gate`),
  plus scenario-level `safety_sensitive` flagging into the human review queue.

**Executed:** only with the mock/scripted teachers (offline). **Blocked:** actual
teacher inference with the configured models — requires HF weights (~172 GB
download), torch/transformers, and a ≥12 GB VRAM GPU (see blockers table).

## 3. Real training dataset (mission §3)

**Executed (canonical evidence run, 2026-12-20T15:51Z, `model/factory/out/dataset/`
+ `model/factory/out/datasets/v1/`):**

| Stage | Result |
|---|---|
| Catalog (`catalog.py`) | 1,200 parameterized scenarios, seed 1337, **30 categories** = 16 legacy + 14 mission areas, 133 leakage groups; deterministic (tested); every hint contract-valid (build-time self-check) |
| Generation | `--teachers mock --target 1200 --min-quality 0.6 --teacher-attempts 3` → **1,200 generated**, 0 rejected, 0 quality-filtered, **110 flagged** → review queue (110 entries) |
| Approved (unflagged) | **1,090 ≥ 1,000 target** |
| Distill v1 | 1,090 used / 110 skipped (`needs_review_unapproved`) — **flagged examples are never auto-promoted** |
| Splits (group-aware) | train **1,016** / val **40** / test **34** |
| Leakage check | `ok: true`, 133 groups, zero groups in >1 split (independently re-verified in tests) |
| Integrity | 1,090/1,090 examples carry valid SHA-256 (recomputed in tests); `human_verified: false` on 100% of examples |
| Curriculum | stage1 223 / stage2 757 / stage3 110 |
| Preprocessing (`prep.py`) | 1,090 records: 0 overlong @8,192, 0 label-masking failures; length method **approximate-chars-4** (honestly labelled — exact tokenizer counts run on the GPU box) |

**Per-example fields (all present, tested):** unique `example_id`, teacher
provenance (responses + identities), `category`, `task` (input), `expected_output`,
`quality_score`, `safety_status`, `group`, `split` (via manifest), `sha256`
integrity hash, `human_verified: false`, history where applicable.

**Coverage gap (honest):** all 108 `safety_refusal` scenarios are flagged for
human review by design (safety-sensitive), so v1 trains on 27 categories but
**0 safety/refusal examples**. They sit in `review_queue.jsonl`; a human
approving their IDs via `distill --approved-ids-file` produces v2 with them
(rescue path implemented + tested). Nothing was auto-promoted.

**Labelled synthetic.** Every example is `provenance.synthetic: true`,
`source: teacher-distillation:synthetic`. These are NOT real-world data and the
dataset is never presented as real-world performance.

## 4. Distillation preparation (mission §4)

**Implemented + executed:** student architecture confirmed in registry
(Qwen3-VL-8B dense, unified multimodal — unchanged from PR #44/45 decisions);
teacher/student compatibility documented (`prep.check_tokenizer_compat`, honest
`offline-unverified` verdict offline; exact comparison on the GPU box);
sequence-length validation + assistant-span label-masking checks + padding/batch
invariants (`prep.py`, `make factory-prep`); curriculum staging; approval gates
preserved (flagged → review queue → explicit `--approved-ids[-file]`); QLoRA
training config (`resolve_plan`: 4-bit, r32/α64, lr 1e-4, 3 epochs, max_seq 8192,
grad-accum 16, bf16, seed 1337); checkpoint save/resume/rotation implemented and
tested (`CheckpointManager`, `TestCheckpointRecovery`).

## 5. First GPU pilot (mission §5)

**Blocked here** (no GPU, no torch, HF unreachable, no spend authorization).
**Offline prep completed:** pre-spend gate `check_or_reject`
(min 9 GB VRAM / 40 GB disk) enforced by `train --steps`; cost estimate envelope
from `TRAINING_RUNBOOK.md` (budget 8 GPU-h · $2/h ceiling · 3 improvement
iterations). **Exact pilot protocol:** `GPU_EXECUTION_PLAN.md` §3 — 50-step pilot
first, record measured GPU utilization, peak VRAM, throughput, train/val loss,
checkpoint size, elapsed time and actual cost; no full training without explicit
expenditure approval.

## 6–9. Full training, evaluation, improvement loop, export

- **Full training (§6):** blocked (needs pilot pass + expenditure approval).
  Repro config, fixed seed, checkpoints, resume and failure recovery are ready
  and tested; `REPRODUCE.md` in the export bundle documents the exact commands.
- **Evaluation (§7):** implemented (`exact_match` metric, per-category accuracy,
  regression `compare()`). **Executed scorer self-test on the untouched test
  split (n=34, 3 categories):** perfect-mode 1.000 / noisy-mode 0.559 overall
  (per-category 0.80 / 0.57 / 0.30) — this validates the *scorer*, it is **NOT
  model performance** and is labelled so in `evaluation_report.json`. No trained
  student exists to evaluate.
- **Improvement loop (§8):** machinery exists (`improve.py`); the loop itself
  needs trained-model measurements. No improvement is claimed.
- **Export (§9):** executed — bundle `model/factory/out/CRADEL-INTELLIGENCE/0.2.0/`
  with `VERSION.json`, `model_config.json`, `deployment.json`, `MODEL_CARD.md`,
  `dataset_manifest.json`, `evaluation_report.json`, **`SHA256SUMS`** (8 files,
  `sha256sum -c` all OK) and **`REPRODUCE.md`**. `weights_status:
  "PENDING-GPU — no trained weights in this environment"` — no fabricated
  weights. Promotion gate: bundle is not promoted (no approval, no weights).

## 10–11. Testing & delivery

**Executed:** `make factory-test` → **92/92 OK** (66 baseline + 26 Phase-2).
New `tests/test_phase2.py` covers: catalog determinism/contract-validity/mission
coverage · retry policy bounds + `errors.jsonl` · provenance + identity + backend
honesty · SHA-256 integrity recomputation · min-quality rejection · dataset
integrity + split-leakage (independent re-check) · flagged-gate + approved-ids
rescue · preprocessing checks · checkpoint save/resume/rotation · exact-match +
per-category eval · export `SHA256SUMS` self-validation · real-teacher fail-closed.

**Regression tests for issues discovered in Phase 2:**
1. `test_history_rendered_in_prompt` — SFT prompts silently dropped history
   (user_prompt's history-cap argument was fed `0`); fixed in `distill.py` with a
   test pinning full history rendering.
2. `test_balancer_moves_whole_group` — the small-sample split balancer moved a
   single record and could split a near-duplicate group across splits; fixed to
   move whole groups (leakage-safe).
3. Catalog hint validity (thought ≤12 words, exact param shapes) — enforced at
   catalog build time; `test_catalog_deterministic_and_contract_valid` pins it.
4. Dedupe collisions in parameterized families (birthday repeats) — values are
   now variant-unique; verified collision-free at 1,200 with the real
   `dedupe_key`.
5. `cmd_dataset` wrote to CWD when `--out` was unset (`Path("")` is truthy) —
   fixed + exercised by the canonical run.

**Offline device tests + smoke:** `make factory-smoke` green; `make device-smoke`
untouched and green. **Real-teacher integration tests:** cannot run (blockers) —
the fail-closed behaviour is tested instead.

## 12. Exact remaining blockers (probes recorded 2026-12-20)

| Blocker | Probe | Consequence |
|---|---|---|
| Hugging Face unreachable | `curl … https://huggingface.co` → HTTP `000`, SSL_ERROR_SYSCALL | no teacher/student weight downloads (`download` is fail-closed) |
| No GPU | `nvidia-smi` absent; `check_or_reject` → 0 GB VRAM | no real inference, no pilot, no training |
| No torch/transformers | `import torch` → ModuleNotFoundError | GPU stack absent (CPU wheels useless for 30B/120B) |
| No expenditure authorization | mission rule (standing) | paid GPU cannot be launched |

**What that blocks:** genuine teacher-generated dataset, GPU pilot, trained
student, real-model evaluation. Everything else in Phase 2 is done above.

## 13. Real resource requirements & expenditure

- **Real expenditure to date: $0.00** (no GPU launched, no downloads).
- GPU-day needs (from `GPU_EXECUTION_PLAN.md`): A100-80 or 2×A100-40 (teacher-b
  mxfp4 needs 72–80 GB VRAM), ~172 GB downloads + ≥80 GB scratch, pilot ≈1–2
  GPU-h, full run envelope ≤8 GPU-h at the configured ceiling.

## 14. Deliverable map

| File | Contents |
|---|---|
| `model/factory/cradelfactory/catalog.py` | 14-area parameterized scenario catalog (1,200 @ seed 1337) |
| `model/factory/cradelfactory/prep.py` | seq-len / label-masking / tokenizer-compat verification |
| `model/factory/cradelfactory/{teachers,generate,distill,evaluate,export,cli}.py` | Phase-2 upgrades (provenance, retry, group splits, leakage check, exact-match, SHA256SUMS, `prep` CLI) |
| `model/factory/tests/test_phase2.py` | 26 acceptance + regression tests |
| `model/factory/REAL_TEACHER_GUIDE.md` | running real teachers on the GPU box |
| `model/factory/GPU_EXECUTION_PLAN.md` | exact pilot-first GPU execution plan |
| `model/factory/DATASET_CARD.md` | dataset card for CRADEL-INT-distill v1 |
| `model/factory/out/…` (gitignored) | canonical run: `dataset/` (1,200 ex + review queue), `datasets/v1/` (manifest + splits), `prep_report.json`, `evaluation_report.*`, `CRADEL-INTELLIGENCE/0.2.0/` bundle |
