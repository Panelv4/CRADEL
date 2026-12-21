# CRADEL Model Factory — one unified intelligence model

Builds **CRADEL-INTELLIGENCE**: ONE multimodal student (Qwen3-VL-8B) distilled and
fine-tuned from three development-time teachers. Teachers are knowledge sources
only — **not** inference dependencies. The student speaks the shipping CRADEL
contract (`shared/contract/action-schema.json` v1) natively.

```
teacher-a Qwen3-VL-30B-A3B   ─┐ perception / grounding
teacher-b gpt-oss-120b       ─┼─> consolidate + validate ─> distill ─> train ─> evaluate
teacher-c DeepSeek-VL2-Small ─┘ critic / independent solve      │
                                              ONE student: CRADEL-INTELLIGENCE
```

## Commands (from the repo root)

| Command | Stage |
|---|---|
| `make factory-check` | registry + identifier verification + resource report |
| `make factory-download` | resumable, checksummed downloads (GPU box) |
| `make factory-dataset` | teacher generation → validated, provenanced examples (`dataset --teachers real` on GPU box) |
| `make factory-teachers` | one-shot teacher orchestration demo |
| `make factory-distill` | curriculum SFT dataset (stages 1–3) |
| `make factory-train` | automated student training (`--dry-run` here) |
| `make factory-evaluate` | held-out evaluation + comparison report |
| `make factory-improve` | bounded TRAIN→EVAL→WEAKNESS→DATA→RETRAIN loop |
| `make factory-export` | export the CRADEL-INTELLIGENCE bundle |
| `make factory-deploy` | serve the unified model (approval-gated) |
| `make factory-all` | full pipeline in dependency order |
| `make factory-smoke` | end-to-end smoke, no GPU / no big downloads |
| `make factory-rehearse` | evidence-grade full-pipeline rehearsal (mock teachers, labelled) |
| `make factory-prep` | preprocessing verification (seq-len, label masking, tokenizer compat) |
| `make factory-test` | offline acceptance tests (mission §17) |

Phase-2: `dataset` builds a deterministic 14-area catalog (`catalog.py`,
1,200 scenarios @ seed 1337) with per-example provenance (teacher identity +
version, prompt/screen SHA-256, quality score, safety status, integrity hash,
`human_verified: false`), bounded retries + `errors.jsonl`, and min-quality
rejection; `distill` splits GROUP-aware (leakage-checked, per-record meta in the
manifest). See **`PHASE2_REPORT.md`** (status + exact blockers),
**`REAL_TEACHER_GUIDE.md`**, **`GPU_EXECUTION_PLAN.md`**, **`DATASET_CARD.md`**.

Phase-3: `train --device cpu` trains the from-scratch CPU student
(`cpu_student.py`, assistant-span label masking, checkpoint resume) and
`evaluate --model-dir` produces honest held-out metrics; `review` runs the
human-approval workflow (`queue`/`approve`/`safety-subset`, never
auto-promotes); `teacherio.py` hardens real-teacher I/O (retries, rate limits,
timeouts, batch integrity). See **`PHASE3_REPORT.md`**, **`PHASE3_BLOCKERS.md`**,
**`TEACHER_PILOT_REPORT.md`**, **`REAL_DATASET_REPORT.md`**,
**`GPU_TRAINING_REPORT.md`**, **`STUDENT_V0_1_EVALUATION.md`** (durable
evidence in `evidence/phase3/`).

Phase-4: the mandated >=50k-step run (`train --device cpu --steps 50000
--patience 0`; `patience <= 0` disables early stopping so a step floor can
never be cut short — `tests/test_phase4.py`) and the teacher-weight acquisition
attempt. Teacher weights/data are **blocked in this sandbox** (exhaustive
evidence in `evidence/phase4/`); see **`PHASE4_REPORT.md`**, the per-model HF
procedure in **`TEACHER_WEIGHTS_SETUP.md`**, and the fail-closed fetcher
**`scripts/fetch_teacher_weights.sh`**.

GPU-day additions: `distill --approved-ids` (human review queue), `train --steps`
(50-step pilot first), `merge --adapter/--out` (adapter → weights, compatibility
gated). The exact ordered path is **`TRAINING_RUNBOOK.md`**; the executed offline
rehearsal is **`REHEARSAL_REPORT.md`**.

## Principles the code enforces

- **No silent substitution** — model ids carry `unverified-sandbox` status until
  `factory-check --online` verifies them against the official repos.
- **No incompatible weight merging** — cross-arch teachers transfer knowledge at
  the OUTPUT level; only the same-family teacher (Qwen3-VL) could support logits KD.
- **Fail-closed privacy & safety** — PII scrubbing, sensitive-screen exclusion, and
  an action gate that prevents unsafe actions from becoming training positives.
- **The policy engine stays the authority** — the model never grants permissions.
- **No faked results** — weights/train/eval statuses say PENDING-GPU until real
  runs produce them; dry-run outputs are labelled.

## Honesty labels

- **ready** — registry, safety, contracts, teachers (mocked), generation,
  distillation, evaluation, improvement loop, export, serving: implemented and
  tested offline (`make factory-test` = 66 tests, `make factory-smoke` green,
  `make factory-rehearse` 9/9 stages).
- **gpu** — `factory-download`, real `factory-train` (torch/transformers/trl),
  real teacher inference: implemented, require a GPU box with hub access.

See `REPORT.md` for the full engineering report; see `TRAINING_RUNBOOK.md` for the
GPU-box training runbook and `REHEARSAL_REPORT.md` for the executed rehearsal.
