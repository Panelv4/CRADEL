# GPU Execution Plan — CRADEL-INTELLIGENCE

The exact, ready-to-run plan for the first GPU pilot and full student training.
Nothing here has run yet — it requires a GPU box, downloaded weights, and
explicit authorization before any spend. Pre-spend gates and budget ceilings are
enforced in code (`train.check_or_reject`, `resources.Budget`), not just prose.

**Estimated envelope (from `TRAINING_RUNBOOK.md`):** pilot ≈1–2 GPU-h;
full training ≤8 GPU-h total; improvement loop ≤3 iterations; cost ceiling
$2 GPU-h⁻¹ · budget 8 GPU-h. **Stop and re-approve if actuals exceed the
envelope.**

## 1. Pre-spend checklist (run on the GPU box; every line must pass)

- [ ] `nvidia-smi` — record GPU model + total VRAM (need ≥9 GB for student
      4-bit training; ≥80 GB class for full teacher generation)
- [ ] `df -h` — ≥40 GB free for training scratch; ≥172 GB for downloads
- [ ] `python3 -c "import torch; print(torch.__version__, torch.cuda.is_available())"` — CUDA build
- [ ] `python3 -m cradelfactory check --online` — all 4 registry identifiers
      resolved (`identifier_status` verified, `resolved_sha` recorded)
- [ ] `python3 -m cradelfactory download --online` — manifests verify (SHA-256)
- [ ] Cost estimate refreshed against the runbook envelope
- [ ] **Explicit expenditure authorization recorded** (who/when/ceiling)

The CLI gate rejects runs without resources:

```bash
python3 -m cradelfactory train --steps 50 --dry-run     # plan resolution only
python3 -m cradelfactory train --steps 50               # gate: VRAM/disk checks
```

## 2. Dataset in place

If real teachers are authorized, run the real generation first
(`REAL_TEACHER_GUIDE.md` §3–5). A mock-labelled dataset can be used to rehearse
the training plumbing, but its results are rehearsal-only.

## 3. 50-step pilot (mandatory before anything larger)

```bash
python3 -m cradelfactory train --steps 50 --seed 1337
```

Record these **measured** values (never estimates) in the run log:

| Measurement | Value |
|---|---|
| GPU model / driver / CUDA | _measure_ |
| Peak VRAM (`nvidia-smi --query-gpu=memory.used --format=csv -l 1`) | _measure_ |
| GPU utilization (mean/peak) | _measure_ |
| Throughput (steps/s, examples/s) | _measure_ |
| Train loss @ step 50 | _measure_ |
| Validation loss (held-out val split) | _measure_ |
| Checkpoint size on disk | _measure_ |
| Elapsed wall time | _measure_ |
| Actual cost (provider invoice basis) | _measure_ |

**Pilot pass criteria:** training loss decreases from init; val loss finite and
not diverging; peak VRAM within the card; checkpoint resumes cleanly
(`--resume` → `CheckpointManager.resume_state()`); no safety-gate errors.

**If the pilot fails:** stop, write the failure to the run log, do not launch
full training. Recovery options: lower `max_seq_len`, raise `grad_accum`, switch
precision per `resolve_plan`, or re-approve with a different GPU class.

## 4. Full training (only after pilot pass + expenditure approval)

```bash
python3 -m cradelfactory train --steps 2000 --seed 1337        # full run
python3 -m cradelfactory train --resume <out/train> --steps 2000  # failure recovery
```

- Fixed seed 1337; QLoRA config from `resolve_plan` (4-bit, r32/α64, lr 1e-4,
  3 epochs, max_seq 8192, grad-accum 16, bf16).
- Checkpoints rotate (keep 3) with `state.json` + resume state; periodic eval on
  the validation split each 100 steps (config in `train.py`).
- Early stopping on val loss (patience per runbook); resource monitoring via
  `nvidia-smi` sampling into the run log.
- Do not optimize for training loss alone — watch val loss, per-category eval,
  and safety behaviour.

## 5. Evaluation on untouched test split

```bash
python3 -m cradelfactory evaluate --predictions <model_outputs.jsonl>
```

- Test split only; never tuned on. Reports: overall accuracy, exact-match,
  per-category accuracy, safety violations, instruction-following, latency.
- Compare against baseline (base student zero-shot) via `evaluate.compare()`.
- Label everything with sample sizes + methodology + limitations. Synthetic
  benchmark accuracy is never presented as real-world intelligence.

## 6. Improvement loop (≤3 iterations, budget-gated)

Weakest categories from §5 → targeted dataset additions (real teachers) →
retrain → re-evaluate. Eval sets stay untouched. No improvement claim without
measured before/after numbers.

## 7. Merge + export + promotion

```bash
python3 -m cradelfactory merge --adapter <adapter_dir> --out <merged_dir>
python3 -m cradelfactory export --version 0.2.0 --weights <merged_dir>
```

- `merge` refuses if compatibility validation fails (fail-closed).
- Export writes `SHA256SUMS` + `REPRODUCE.md`; verify with `sha256sum -c`.
- **Promotion only after explicit approval + successful validation** (policy
  engine keeps all authority; the model never self-authorizes).
- Rollback: previous bundle versions remain valid; `deployment.json` + VERSION
  pin the serving state.

## 8. If any step cannot run

Record the exact blocker (command + output) in `PHASE2_REPORT.md` §12 and stop
that stage — never simulate success, never spend without approval, never label
mock output as real.
