# Real-Teacher Guide — CRADEL-INTELLIGENCE

How to run **real teacher inference** (the configured registry models) on the GPU
box. This is the only way to produce a genuine teacher-generated dataset. Mock
teachers are for offline rehearsal only — `--teachers real` never falls back to
them.

## 0. Requirements (all mandatory)

| Requirement | Detail |
|---|---|
| GPU | ≥12 GB VRAM for teacher-c alone; teacher-a bf16 ≈68 GB VRAM (4-bit ≈22 GB); teacher-b mxfp4 ≈72–80 GB → plan A100-80 or 2×A100-40 with sequential loading |
| Disk | ≥172 GB downloads (4 models) + ≥80 GB scratch (`registry.py` storage fields) |
| Python | torch + transformers + accelerate + peft (GPU wheels) |
| Network | huggingface.co reachable; `HF_TOKEN` if a model is gated |
| Authorization | explicit approval before launching paid GPU (mission rule) |

## 1. Verify identifiers before downloading (never assume)

```bash
python3 -m cradelfactory check --online
```

This resolves each registry `hf_id` + `revision` and updates
`identifier_status` from `"unverified-sandbox"` to a verified value, and records
`resolved_sha`. **If an identifier fails to resolve, STOP** — fix the registry;
never substitute a different model silently.

Licenses: every registry entry carries `license_name` + `license_url` ("see model
card — verify before redistribution"). Read each model card before redistribution.

## 2. Download (SHA-verified, resumable, fail-closed)

```bash
export HF_TOKEN=...            # if needed
python3 -m cradelfactory download --online
```

Downloads are chunked to `.partial` files and checksummed into a per-model
`MANIFEST.json`. With no network and an empty cache the command **fails
explicitly** (by design — it never fakes a download).

## 3. Generate with real teachers

```bash
python3 -m cradelfactory dataset --teachers real --target 1000 --seed 1337 \
    --min-quality 0.6 --teacher-attempts 3 --out model/factory/out/dataset
```

- Teachers load **sequentially** (`TeacherPool`) — one model in VRAM at a time.
- Generation settings are fixed (`do_sample:false, temperature:0.0,
  max_new_tokens:200, seed:1337`) and recorded in every example's provenance
  along with each teacher's identity (model id, revision, backend
  `"transformers"`, license) — so a dataset built from real teachers is
  auditable per example.
- Failed generations retry up to `--teacher-attempts` and every failed attempt is
  logged to `errors.jsonl`. A stage that cannot run **fails loudly**; it never
  silently emits mock output.
- Examples below `--min-quality` are rejected; safety-sensitive and low-agreement
  examples are flagged into `review_queue.jsonl`.

### Sanity checks before trusting the output

```bash
python3 - <<'EOF'
import json
exs = [json.loads(l) for l in open("model/factory/out/dataset/examples.jsonl") if l.strip()]
assert all(e["provenance"]["teacher_identities"][0]["backend"] == "transformers" for e in exs[:10])
assert all(e["human_verified"] is False for e in exs)
print(len(exs), "real-teacher examples; provenance backends all transformers")
EOF
```

If any `backend` reads `"mock"` in a `--teachers real` run, treat the dataset as
corrupt and file a bug — that is a hard honesty violation.

## 4. Review → approve → distill

1. Open `model/factory/out/dataset/review_queue.jsonl`.
2. Review each flagged example (expected actions, safety-sensitive ones first).
3. Record the IDs you approve in `approved_ids.json` (a JSON list).
4. Build the dataset — flagged examples are included **only** with explicit IDs:

```bash
python3 -m cradelfactory distill --approved-ids-file approved_ids.json --version 1 --seed 1337
```

Rules (standing): never label an example human-verified unless a human actually
reviewed it; never auto-promote flagged examples; questionable examples stay out
of training splits until approved.

## 5. Preprocessing verification (now tokenizer-exact)

```bash
python3 -m cradelfactory prep --max-seq-len 8192
```

On the GPU box, inject real tokenizers to replace the offline
`approximate-chars-4` heuristic with exact counts (`prep.check_tokenizer_compat`
+ `prep.verify_dataset(tokenizer=...)`), and check teacher/student vocab
compatibility for real.

## 6. What "done" looks like

- `examples.jsonl` with `backend: transformers` provenance on every example
- review queue drained through explicit approvals (or explicitly left flagged)
- `dataset_manifest.json` with `leakage_check.ok: true`, full `integrity`,
  per-record `record_meta`
- `prep_report.json` with `length_method: tokenizer`, `ok: true`
- then the pilot: `GPU_EXECUTION_PLAN.md` §3
