# CRADEL-INTELLIGENCE — GPU-day training runbook

**Purpose:** the exact, ordered path to train the ONE unified student model
(Qwen3-VL-8B → CRADEL-INTELLIGENCE) the moment GPU spend is approved. Every step
below was rehearsed offline end-to-end with mock teachers and a dry-run trainer
(`make factory-rehearse`, evidence in `REHEARSAL_REPORT.md`); **no step has been
executed on real GPU hardware yet**. Figures marked *(estimate)* are estimates.

> **Honesty rules for this runbook (binding):**
> 1. Never record a stage as done without its artifact (manifest, checkpoint, metric file).
> 2. Synthetic/mock data is labelled as such and is never presented as model quality.
> 3. No silent model substitution — if an identifier cannot be verified, STOP (see step 1).
> 4. No auto-promotion. Production promotion requires explicit human approval.
> 5. CRADEL's policy engine keeps all permission/STOP/approval authority. The model
>    is a decision aid and never self-authorises.

---

## 1. Decision gates (before any money moves)

| Gate | Requirement |
|---|---|
| Spend approval | Human approval of the budget envelope in §3. |
| Budget caps | `resources.Budget` defaults: **max 8 GPU-hours, max 3 improvement iterations, $2.00/h tracking** — the training code raises `BudgetExceeded` past the cap. |
| Pilot first | Run the 50-step pilot (§4 step 6) and use its measured throughput/cost before committing the full run. |
| Promotion | `improve.promote(candidate, approved=True)` only after a human decision — the pipeline raises `PromotionDenied` otherwise. |

## 2. GPU box requirements

| Requirement | Value | Enforced by |
|---|---|---|
| GPU VRAM | **≥ 9 GB** free-class total (4-bit QLoRA on an 8B student) | `train.check_or_reject(min_vram_gb=9.0)` |
| Free disk | **≥ 40 GB** (weights + checkpoints + logs; the storage estimate is 37.4 GB) | `train.check_or_reject(min_disk_gb=40.0)` |
| Host RAM | ≥ 16 GB recommended *(estimate)* — host RAM is **not** interchangeable with VRAM | `resources.check_environment` |
| Software | Python 3.11, CUDA driver, `torch`, `transformers`, `trl`, `peft`, `datasets`, `bitsandbytes`, `accelerate`, plus `pyyaml`, `jsonschema` | import gates fail closed with a pointer here |
| Network | Hugging Face Hub access to the four registry ids (teacher-a/b/c + student) | `factory-check --online` |

The gate is fail-closed: on an under-resourced box `check_or_reject()` raises
`EnvironmentRejected` and training refuses to start (rehearsed — the sandbox box is
correctly rejected on GPU/VRAM/disk).

## 3. Budget envelope

- **Code estimate for the training stage itself** (`resources.estimate_training_job`,
  student, `4bit_qloRA`, 2000 steps, 1 GPU, $2.00/h): **0.4 GPU-hours ≈ $0.80**,
  VRAM 9.0 GB, storage 37.4 GB. The code tags this *"estimates only — measure with
  a 50-step pilot run before committing budget"*.
- **Planning envelope for the whole first pass** *(estimate — assumptions stated)*:
  downloads (~35 GB transfer, one-time), real-teacher dataset generation
  (dominant variable cost; the 16-scenario catalog is the minimum, scale
  deliberately), 50-step pilot, 2000-step training, evaluation, up to 3 improvement
  iterations. At $2–4/GPU-hour this is typically **4–24 GPU-hours ≈ $8–95**, which is
  why the pilot measurement comes first. Measure, then re-quote — do not treat this
  paragraph as a quote.

## 4. Command sequence (exact order)

```bash
# 0. setup — GPU box
git clone https://github.com/Panelv4/CRADEL && cd CRADEL
python3 -m venv .venv && . .venv/bin/activate
pip install torch transformers trl peft datasets bitsandbytes accelerate pyyaml jsonschema

# 1. verify registry identifiers ONLINE (resolves real SHAs)
make factory-check                      # offline report first
python3 -m cradelfactory check --online  # MUST print verified + resolved_sha per model
#    STOP if any identifier is unresolved or a KNOWN_ISSUE conflicts
#    (known: qwen3-vl-7b-identity — PR #44's 7B id is suspect; 8B is the student)

# 2. download teacher + student weights (resumable, checksummed, deduplicated)
make factory-download

# 3. REAL teacher knowledge generation -> validated, provenanced examples
python3 -m cradelfactory dataset --teachers real
#    (mock is the default and is never silently substituted for real — the
#     real path fails closed without torch/transformers)

# 4. review the human queue (flagged = safety-sensitive scenarios)
#    dataset/review_queue.jsonl lists example_ids awaiting review.
make factory-distill                    # flagged examples stay EXCLUDED by default
python3 -m cradelfactory distill --approved-ids <example_id> [more ids...]
#    include only what a human actually approved

# 5. dry-run sanity: plan + GPU gate (must pass on the GPU box)
python3 -m cradelfactory train --dry-run

# 6. 50-step PILOT — measure before committing budget
python3 -m cradelfactory train --steps 50
#    record wall time + cost from the pilot, then re-quote the full run

# 7. real training (2000 steps; checkpointed; resume-safe)
python3 -m cradelfactory train --resume
#    train/train_manifest.json must end status="trained" with finite metrics

# 8. held-out evaluation
make factory-evaluate
#    evaluation_report.md covers the held-out split it was measured on, nothing more

# 9. bounded improvement loop (≤3 iterations per approval)
python3 -m cradelfactory improve --iterations 2

# 10. merge the trained adapter into the base model (compatibility-gated)
python3 -m cradelfactory merge --adapter model/factory/out/train/adapter \
                               --out model/factory/out/merged
#    merge refuses adapters whose base_model/peft_type do not match the student

# 11. export the ONE bundle WITH weights
python3 -m cradelfactory export --version 0.1.0 --weights model/factory/out/merged
#    VERSION.json weights_status must read "present: ..." (never PENDING-GPU)

# 12. serve (explicit approval required before production use)
export CRADEL_INTELLIGENCE_TOKEN=<token>
python3 -m cradelfactory deploy --port 8090 --token "$CRADEL_INTELLIGENCE_TOKEN"
```

## 5. Verification checklist (proof the training actually happened)

- [ ] `check --online` output: all four ids `verified` with `resolved_sha` set.
- [ ] `dataset/` — `examples.jsonl` record count matches `generation_summary.json`;
      every record `provenance.synthetic` reflects the real run (real teachers →
      the flag records mock/synthetic provenance accurately as used).
- [ ] `datasets/v1/dataset_manifest.json` — `examples_used`, split `records` +
      `sha256` per file; `skipped.needs_review_unapproved` only counts un-approved flags.
- [ ] `train/train_manifest.json` — `status: "trained"`, `metrics` with finite
      `train_loss`, `adapter` path present on disk.
- [ ] `evaluation_report.json` — held-out `n` > 0 and honest; a changed screen or a
      self-test is never counted as model capability.
- [ ] `merge` output dir contains merged `config.json` + safetensors; `validate_merge`
      returned no errors.
- [ ] Export `VERSION.json` — `weights_status: "present: …"`, model card intact.
- [ ] Device-level proof (the only real-world evidence): serve the merged model and run
      the real-device harness — `make device-test DEVICE_TASK=nav-open-app
      DEVICE_ENDPOINT=http://<host>:8090`, then `make device-evaluate` /
      `make device-compare` (see `docs/DEVICE_EVAL.md`). Unverified outcomes never
      count as success.

## 6. Failure handling

| Failure | Behaviour |
|---|---|
| Missing GPU stack | Import gates fail closed with a pointer to this runbook — never a silent mock fallback. |
| Insufficient resources | `EnvironmentRejected` with the failing checks listed; nothing starts. |
| Budget cap hit | `BudgetExceeded`; the loop stops. |
| Training interruption | Checkpoints (`CheckpointManager`, keeps 3) + `train --resume`. |
| Adapter mismatch | `merge` refuses with the exact compatibility error. |
| Promotion request | `PromotionDenied` unless a human passed `approved=True`. |

## 7. Promotion & rollback

- Promotion is a **human decision**: `improve.promote(candidate, approved=True)` with an
  audit record. The policy engine remains the authority in the app — the model never
  grants itself permissions regardless of which weights are deployed.
- Rollback: keep the previous exported bundle version; `deploy --version <old>` serves
  it. Compare before/after with the device harness (`make device-compare`).

## 8. Never

- Never fabricate downloads, training, evaluations, or benchmarks. `dry-run` outputs
  say `dry-run`; missing metrics say `unavailable`; weights that do not exist say
  `PENDING-GPU`.
- Never substitute a model id without a recorded, verified resolution.
- Never exceed the configured resource limits or extend the improvement loop past the
  approved iterations.
