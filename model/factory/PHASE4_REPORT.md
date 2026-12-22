# Phase 4 — 50k-step training & teacher-weight acquisition (2026-12-21)

Branch `arena/160938f5-cradel` @ `fad780f`. Follows the merged Phase 3
(PR #49, student v0.1, test em 0.7353 on SYNTHETIC benchmark).

## What was demanded (2026-12-20)

1. **"train it minimum 50k steps. This is the least."** — a hard floor of
   50,000 optimizer steps; never early-stop below it; report overfitting honestly.
2. **"use teacher to train"** — training on teacher-generated data.
3. Execute the directed HF-CLI procedure: install `hf`, download
   `openai/gpt-oss-120b` ("pull the specific weight format your hardware needs").

## Status at PR open

| item | status |
|------|--------|
| HF CLI installed (pypi route) | **DONE** — `huggingface_hub 2.8.0`, `hf` binary verified |
| Teacher weights downloaded | **BLOCKED** — see below; exhaustive evidence in `evidence/phase4/` |
| Teacher-generated training data | **BLOCKED** — physically impossible in this sandbox |
| ≥50,000-step CPU training run | **COMPLETE** — `steps_run: 50000`, `early_stopped: false` (manifest: `evidence/phase4/train-v02-50k-manifest.json`) |
| Data label honesty | **DONE** — every artifact keeps `SYNTHETIC` labels; no artifact claims teacher provenance |

## Why teacher data is blocked (all routes executed, not assumed)

Full probe transcript with verbatim outputs:
`evidence/phase4/teacher-access-probe-20261221.txt`. Summary:

1. **The directed download was executed exactly as instructed** —
   `~/.local/bin/hf download openai/gpt-oss-120b --exclude "original/*" "metal/*"
   --local-dir ./gpt-oss-120b` → 5 retries, `TLS/SSL connection has been closed
   (EOF)` on every request to huggingface.co. The sandbox allowlist permits only
   github.com / codeload / api.github.com / npm / pypi / files.pythonhosted.
2. **Every alternative source was investigated**: HF Inference Endpoints,
   OpenAI/Together APIs (blocked), GitHub Git-LFS weight mirrors (403 for the
   integration token; media/raw hosts not allowlisted; codeload tarballs carry
   only LFS pointers), non-LFS weights committed to GitHub (configs/tokenizers/
   stubs only), pypi weight bundles (none exist), the user's connected Google
   Drive (no weights present).
3. **Hardware**: 20 GB volume / 3.8 GB RAM / no GPU. The smallest configured
   registry model (student Qwen3-VL-8B) needs a 17 GB download + 9 GB VRAM;
   teacher-b needs ≥ 80 GB disk. Even with the network opened, no configured
   model fits this machine.

Per the standing rule ("never fake teacher inference; never silently substitute
mock output"), the 50k run therefore uses the canonical SYNTHETIC dataset —
explicitly labelled as such in every manifest — and this report states plainly
that the "use teacher to train" requirement is **unmet** and remains so until
weights reach a suitable machine. `TEACHER_WEIGHTS_SETUP.md` +
`scripts/fetch_teacher_weights.sh` make that machine step turnkey.

## The 50k-step run

Command (deterministic, resumable; run from `model/factory`):

```bash
PYTHONPATH=. python3 -m cradelfactory train --device cpu --steps 50000 \
  --out out/phase4/train-v02-50k --eval-every 500 --patience 0
```

- **Data**: canonical splits, regenerated deterministically this session and
  SHA-256-verified byte-identical to the Phase-3 evidence
  (train `2cbb92d59ab4…` / val `8bf1d16889a7…` / test `d20233d41801…`;
  1,016 / 40 / 34 records; 110 safety-flagged rows excluded pending human
  approval; leakage check 133 groups clean). Same data as student v0.1, so the
  50k run isolates the effect of the step budget.
- **Recipe**: unchanged v0.1 recipe (no oversampling — v0.1.1's oversampling
  degraded test performance and is not repeated), seed 1337, AdamW 3e-4 cosine,
  batch 2 × accum 2, assistant-span masking, CPU only.
- **Floor guarantee**: `--patience 0` disables early stopping entirely (new
  behaviour: `patience <= 0` never triggers the stop path). Regression tests in
  `tests/test_phase4.py` prove both directions: patience 0 runs to `max_steps`
  even when val never improves; patience > 0 still early-stops as before.
  `--eval-every 500` gives 100 val evaluations + checkpoints over the run.
- **Wall time**: ≈ 0.55–0.65 s/step ⇒ ≈ 8–9 h of **active compute**. Important
  environment fact learned on 2026-12-21: this sandbox **freezes between
  turns** — the trainer receives no CPU while nothing is running, so wall-clock
  hours do not equal training hours. The run is one continuous process
  (metrics.jsonl steps are gap-free from 1); progress is fed by long in-turn
  blocking waits. Rolling checkpoints keep only the last 3 sidecars, so each
  checkpoint's `state.json` is appended to `evidence/phase4/val-curve.jsonl`.
- **Overfitting pre-declaration**: 50,000 steps ≈ 196 epochs over 1,016 train
  records. Val loss is expected to bottom early and rise; the full
  `metrics.jsonl` curve and the honest `early_stopped`/`best_step` manifest
  fields will be reported at completion, with no attempt to hide regression.
  The untouched test set is evaluated once at the end.

Final `train_manifest.json` (`steps_run: 50000`, `early_stopped: false`),
evaluation report, and the v0.2.0 bundle export (SHA256SUMS verified) are in
this PR — see §Results. Validation: **116/116 tests** + smokes green.

## Results (2026-12-21/22, run completed)

The mandated floor was met exactly: **50,000 optimizer steps, `early_stopped:
false`**, no early-stop path ever triggered. Runtime: median 0.605 s/step
(≈ 8.4 h of actual compute, delivered across sandbox sessions; wall clock was
longer because the environment freezes when idle). Full honest curve:
`evidence/phase4/val-curve.jsonl` (every 500-step eval).

### Overfitting — measured and reported honestly (as pre-declared)

- train loss: 0.0000 from ~step 15k (complete memorization of 1,016 records)
- val loss: **best 0.0422 @ step 10,000**, then monotone drift to 0.0834 by
  step 50,000 (~2× worse than the best)
- limitation: rolling checkpoint retention (3 sidecars) discarded the step-10k
  weights, so the best-val checkpoint cannot be test-evaluated — only the
  mandated 50k-floor weights were evaluated.

### Test-set evaluation (untouched until one final evaluation)

| model | steps | test exact-match [95% CI] | action acc | json valid | safety violations |
|---|---|---|---|---|---|
| v0.1 (Phase 3) | 600 | 0.7353 [0.5688, 0.854] | 1.0 | 1.0 | 0 |
| **v0.2 (this run)** | **50,000** | **0.7353 [0.5688, 0.854]** | **1.0** | **1.0** | **0** |
| baseline random-init | 0 | 0.0 | 0.0 | 0.0 | 0 |

By-category test (both runs identical): error_detection 1.0, programming 1.0,
planning_decision 0.357 (n=14). Val: 50k model reaches 1.0 exact-match (vs
0.475 at 600 steps) — i.e. **83× more steps bought perfect memorization and
zero measurable generalization gain** on this SYNTHETIC benchmark. Conclusion:
step count is not the binding constraint; **teacher-generated data is** — which
is exactly the requirement this sandbox cannot meet (see §"Why teacher data is
blocked").

### Identity-integrity fix (found while exporting)

The Phase-2 export template stamped the REGISTRY student's identity
("Qwen3-VL 8B", `qwen3_vl_for_causal_lm`, vision-enabled) onto exported
bundles regardless of the actual weights — a misrepresentation present in the
v0.1.0 bundle too. Fixed: bundle identity fields now derive from the training
manifest's honest labels ("verified-from-training-manifest"), registry fields
are demoted to `registry_target`, and manifest-less exports are explicitly
marked `REGISTRY-TARGET-DESCRIPTION-UNVERIFIED`. Regression tests:
`tests/test_phase4.py::TestExportIdentityHonesty`. The v0.2.0 bundle
(`out/CRADEL-INTELLIGENCE/0.2.0/`, SHA256SUMS verified) carries the true
identity: GPT-2-architecture 6L/256d, 5,391,872 params, from scratch, CPU.

## Files in this PR

- `cradelfactory/cpu_student.py` — `patience <= 0` disables early stopping.
- `cradelfactory/cli.py` — `train --eval-every`, `train --patience` wiring.
- `tests/test_phase4.py` — 5 regression tests (floor mechanics + CLI wiring +
  label honesty). Suite: **114/114**.
- `TEACHER_WEIGHTS_SETUP.md` — the directed HF procedure per registry model,
  hardware-format selection, blocked-route evidence.
- `scripts/fetch_teacher_weights.sh` — fail-closed fetcher (disk precheck,
  format selection, SHA-256 provenance manifest) for a networked machine.
- `evidence/phase4/` — verbatim probe transcript, full val curve
  (9,000–50,000), final `train_manifest.json`, evaluation report, bundle
  VERSION.json.
- `PHASE4_REPORT.md` — this file.

Do not merge if validation fails.

Co-authored-by: arena-ai-coding-agent[bot] <298482267+arena-ai-coding-agent[bot]@users.noreply.github.com>
