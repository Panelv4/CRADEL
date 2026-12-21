# Phase 3 — Training Report (CPU)

**Date:** 2026-12-21 · **Device directive:** "Use cpu" (user) ·
**Actual device:** 2-core Intel Xeon @ 2.60 GHz (4 threads), 3.8 GB RAM,
11 GB free disk · **PyTorch:** 2.16.0 (CPU execution; `cuda.is_available()=False`) ·
**Real expenditure: $0.00** (no paid GPU/API; CPU time on the existing sandbox).

The GPU-path items in this report follow `GPU_EXECUTION_PLAN.md` §3's protocol,
executed on CPU per the user directive. The registry Qwen student remains
GPU-box-only (`PHASE3_BLOCKERS.md` B2); the trained artifact is the CPU-viable
student (mission §6, hardware-driven architecture change — see
`PHASE3_REPORT.md` §6 for identity honesty labels).

## 1. Pre-run environment record (measured, not assumed)

| Check (GPU_EXECUTION_PLAN §1) | Measured | Pass |
|---|---|---|
| GPU model / VRAM | none (`nvidia-smi` absent) | n/a (CPU directive) |
| RAM | 3.8 GB total | ✓ for 5.4M-param model |
| Free disk | 11 GB (20 GB volume) | ✓ for small checkpoints |
| PyTorch + CUDA check | torch 2.16.0, CUDA n/a (CPU run) | ✓ |
| Model/tokenizer identifiers | local from-scratch (`CRADEL-INT-student-cpu-v0.1`), nothing downloaded | ✓ |
| Cost estimate refreshed | CPU = $0/h; GPU ceilings untouched | ✓ |
| Expenditure authorization | not needed at $0 | ✓ |

## 2. 50-step training pilot (mission §8) — **PASSED**

Run: `python3 -m cradelfactory train --device cpu --steps 50 --out model/factory/out/phase3/pilot-50`

| Measurement (protocol §3) | Measured |
|---|---|
| GPU utilization / peak VRAM | **unavailable** (no GPU — CPU run; never zero) |
| Training throughput | **1.31 steps/s** (0.76 s/step mean) |
| Train loss @ step 1 | 7.39 |
| Train loss @ step 50 | 3.73 (monotone decrease: 7.39→6.29→4.74→4.59→4.44→3.73) |
| Validation loss (held-out val, 40 records) | 4.22 @ step 50 (finite, improving) |
| Checkpoint size on disk | 23.5 MB per checkpoint (model + AdamW state) |
| Elapsed wall time | 44.3 s |
| Actual cost | **$0.00** |
| Gradient stability | no NaN/Inf; grad-clip 1.0; losses smooth |
| Checkpoint recovery | **verified**: resume continued 50→60 with restored model+optimizer state |

Pilot pass criteria (loss decrease ✓, val finite ✓, resume ✓, within resources ✓)
met → full run authorized (still $0).

## 3. Full training run — student v0.1

Run: `python3 -m cradelfactory train --device cpu --steps 600 --out model/factory/out/phase3/train-v01`
(config in `train-v01/run_config.json`; per-step log in `train-v01/metrics.jsonl`)

| Item | Value |
|---|---|
| Model | GPT-2-architecture, 6 layers / 256 dim / 4 heads, **5,391,872 params**, from scratch |
| Data | approved synthetic distillation v1: train 1,016 / val 40 / test 34 (test untouched) |
| Tokenizer | byte-level BPE 2,048 vocab, trained on TRAIN split only |
| Objective | causal LM, assistant-span label masking (system+user = -100) |
| Optimizer | AdamW (0.9, 0.95), wd 0.1, lr 3e-4 cosine + 20 warmup, grad clip 1.0 |
| Batching | 2 × 2 grad-accum (4 records/step), seq 1024 |
| Seed | 1337 (torch + python) |
| Steps run | **600 / 600** (no early stop needed) |
| Final train loss | **0.552** |
| Best val loss | **0.477** @ step 600 (still improving at cutoff) |
| Sequence truncations | **0** (train/val/test) |
| Mean step time | 0.584 s (1.71 steps/s) |
| Elapsed | **357.2 s** (~6 min) |
| Checkpoints | every 50 steps, keep-3 rotation, `tensors.pt` sidecar + `state.json` |
| Failure recovery | `--resume` verified on the pilot run |

## 4. Improvement loop run (mission §11) — controlled retraining

Weak categories from the first evaluation: `planning_decision`,
`tool_use_reasoning`, `error_detection_correction`. Targeted dataset
improvement: 3× oversampling of those categories in the TRAIN split only
(val/test untouched — measured and reported), identical config/seed otherwise.

Run: `python3 -m cradelfactory train --device cpu --steps 600 --out model/factory/out/phase3/train-v011-improved --oversample planning_decision,tool_use_reasoning,error_detection_correction`

Comparison table (baseline = random-init same architecture, evaluated
identically) lives in `STUDENT_V0_1_EVALUATION.md`.

## 5. What this is NOT

- NOT training of the registry multimodal student (Qwen3-VL-8B) — that needs
  the GPU box + HF access (`PHASE3_BLOCKERS.md`).
- NOT training on real-teacher data — the dataset is synthetic mock-teacher
  output, labelled so in every artifact.
- NOT real-world performance evidence — evaluation is on synthetic held-out
  splits only (`STUDENT_V0_1_EVALUATION.md`).
