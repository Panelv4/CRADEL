# CRADEL-INTELLIGENCE — pipeline rehearsal report (executed)

**Run:** `model/factory/out/rehearsal-20261220-151100/` (gitignored artifact dir) ·
**Executed:** 2026-12-20T15:11:00Z on this repo's sandbox (Python 3.11.2, no GPU) ·
**Command:** `make factory-rehearse` (= `python3 -m cradelfactory rehearse`) ·
**Result:** **9/9 stages OK** ·
`rehearsal_manifest.json` sha256 `04ce808435c2a6d8bda470667aba5f4cd5be8a4177d57d95eed59db43e72799d`

> This rehearsal ran REAL pipeline code with MOCK teachers and a DRY-RUN trainer.
> No GPU training was performed, no real teacher model was loaded, and no trained
> weights exist. The dataset is SYNTHETIC (labelled per record). Evaluation numbers
> are SIMULATED self-tests of the scoring code, NOT model performance.

## Stage evidence

| Stage | Backend stand-in | Status | What actually ran |
|---|---|---|---|
| registry_check | real-code | ok | `registry.verify_identifiers(online=False)` — statuses honestly stay `unverified-sandbox` until `check --online` on the GPU box; KNOWN_ISSUE `qwen3-vl-7b-identity` carried |
| contract_and_safety | real-code | ok | `shared/contract` `cadel.action-schema` v1 loaded (14 actions); deterministic safety gate rejects password typing |
| dataset_generation | **mock-teachers** | ok | `generate.run_generation` over the 16-scenario SYNTHETIC catalog with `MockTeacher` ×3 → 16 examples, 0 rejected, 2 flagged `needs_review` |
| distillation | real-code | ok | `distill.build_dataset` — 16 in → **14 used** (2 flagged held out pending human approval), splits **train 12 / val 1 / test 1**, small-sample balanced |
| training | **dry-run** | ok | `resolve_plan` + `run_training(dry_run=True)` — **NO training performed**; GPU gate proven to REJECT this box (no GPU, 0 GB VRAM, 20.6 GB disk < 40 GB) |
| evaluation | **simulated** | ok | scoring code over `evaluate.simulate()` self-tests: perfect candidate n=1 action_accuracy 1.0; noisy n=1 action_accuracy 0.0 — scoring-code proof only |
| improvement_loop | **dry-run** | ok | `improve.improve_loop(iterations=2, dry_run=True)` — machinery executed; promotion stays approval-gated |
| export | real-code | ok | bundle `CRADEL-INTELLIGENCE 0.1.0` exported, `VERSION.json` `weights_status: "PENDING-GPU — no trained weights in this environment"` |
| serve_roundtrip | **mock-backend** | ok | real HTTP server (`/v1/health`, `/v1/action` with text+image) — responses from the mock backend; contract-shaped roundtrip |

## Dataset evidence (SYNTHETIC — not real-world data)

- `dataset/examples.jsonl` — **16 records**, sha256
  `26907e9c4a9412df1a889b2a9334a3824d043384a1dcc23a3fd5e70ef18b3b8c`; every record
  carries `provenance.synthetic: true` and per-teacher provenance.
- Categories (16): navigation, open_app, find_element, typing, scrolling, menus,
  dialogs, multi_step, task_completion, recovery, refusal, failed_actions,
  ambiguous, approval_required, incomplete_task, windows_navigation.
- Review queue: 2 safety-sensitive examples flagged `needs_review` and **excluded
  from training splits** until a human approves them (`distill --approved-ids`).
- Splits (sha256 stable across runs — SFT records carry no timestamps):
  train 12 `381efa6a6e5abc25…` · val 1 `4d760849a943fd12…` · test 1 `19c9d3949688f4eb…`.
- Curriculum: stage1_basics 7 · stage2_planning 5 · stage3_safety_hard 2.

## Training evidence (dry-run)

- Plan resolved: student `Qwen/Qwen3-VL-8B-Instruct`, QLoRA 4-bit, lora_r 32,
  lr 1e-4, 3 epochs, seed 1337, curriculum order stage1→2→3.
- Code estimate: 2000 steps ≈ **0.4 GPU-hours ≈ $0.80** at the $2.00/h heuristic,
  VRAM 9.0 GB, storage 37.4 GB — tagged *estimates only; measure with a 50-step
  pilot first* (see `TRAINING_RUNBOOK.md` §3 for the honest planning envelope).
- **No weights were trained.** `train_manifest.json` status: `dry-run`.

## What this proves — and what it does not

**Proves:** every pipeline stage executes end-to-end in order; the synthetic dataset
is really generated, split, hashed and provenance-labelled; the GPU gate is
fail-closed; the export bundle tells the truth about weights; the serving stack
round-trips contract-shaped requests; flagged data cannot leak into training
without explicit human approval.

**Does not prove:** anything about model quality, real teacher output, training
convergence, or device behaviour. Those require the GPU-day run
(`TRAINING_RUNBOOK.md`) and the real-device harness (`docs/DEVICE_EVAL.md`).

## Reproduce

```bash
make factory-test       # 66 offline tests (38 factory incl. rehearsal, 28 device)
make factory-rehearse   # regenerates out/rehearsal-<timestamp>/ with manifest + report
```
