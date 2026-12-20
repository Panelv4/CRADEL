# CRADEL Model Family — fine-tuning pipeline

This directory is the complete, runnable pipeline for building the **CRADEL** model
family: small fine-tuned agents that speak the shipping CRADEL contract
(`../shared/contract/action-schema.json` + `../shared/contract/prompt-contract.md`)
natively — one JSON action per step, no markdown, no prose.

| Your step | Target | What runs |
|---|---|---|
| **1. Download and configure base models** | `configs/base_models.yaml` + `scripts/01_download_base_models.sh` | pulls Qwen3-VL, GPT-OSS-120B and DeepSeek-VL2 checkpoints, pins revisions, writes a sha256 manifest |
| **2. Prepare CRADEL training datasets** | `scripts/02_prepare_dataset.py` + `data/` | raw session logs → privacy-scrubbed, contract-valid SFT JSONL with deterministic splits |
| **3. Fine-tune Qwen3-VL** | `make step-3` → **CRADEL-VL** | QLoRA SFT via `train/train.py` |
| **4. Fine-tune GPT-OSS-120B** | `make step-4` → **CRADEL-OSS** | QLoRA SFT (multi-GPU) |
| **5. Fine-tune DeepSeek comparison model** | `make step-5` → **CRADEL-DS** | identical recipe on DeepSeek-VL2 — an apples-to-apples baseline |
| *(compare)* | `make compare` | `eval/evaluate.py` + `eval/compare.py` → leaderboard |

## The models

| Name | Base | Role | Modality | Hardware (QLoRA) |
|---|---|---|---|---|
| **CRADEL-VL** | `Qwen/Qwen3-VL-7B-Instruct` | primary candidate (device/edge friendly) | text + screenshot | 1× 24 GB (bf16: 1× 48 GB) |
| **CRADEL-OSS** | `openai/gpt-oss-120b` | server-grade brain (MoE, 5.1B active) | text (tree screen) | 1× 80 GB (bf16 LoRA: 2× 80 GB) |
| **CRADEL-DS** | `deepseek-ai/DeepSeek-VL2-Small` | comparison baseline | text + screenshot | 1× 24–48 GB |

Base model ids, revisions and notes live in `configs/base_models.yaml`. **Verify each
base model's license before redistribution** — the registry records where to check.
All three are trained on the *same* dataset and recipe so the comparison is honest.

## Dataset — CRADEL-Train v0

Episodes are step-level records of the real agent loop, conformant to the shared
contracts:

```
TASK → CURRENT SCREEN (<<<SCREEN_DATA>>> tree) + HISTORY → exactly one action JSON:
{"thought":"<short>","action":"<name>","params":{...}}
```

- Raw logs land in `data/raw/` (one JSONL episode per line, see
  `data/schema/raw_session.schema.json`).
- `scripts/02_prepare_dataset.py` **scrubs PII** (emails, phones, card-like numbers,
  tokens, credential fields), **drops any episode that touches a blocklisted
  app/screen** (banking, passwords, payments — fail closed), validates every action
  against `shared/contract/action-schema.json`, and splits train/val/test
  deterministically (90/5/5 by episode hash).
- Provenance is mandatory: every episode carries `consent` + `source`. Synthetic
  episodes ship in `data/samples/` so the whole pipeline runs end-to-end today.
- Dataset card: `data/DATASET_CARD.md`.

## Quickstart (GPU box — needs internet for model hubs)

```bash
# 0. deps (training box)
python -m pip install -U "huggingface_hub[cli]" torch transformers trl peft \
    accelerate datasets bitsandbytes pillow pyyaml jsonschema

make step-1        # download + pin + checksum base models
make step-2        # raw → scrubbed SFT splits (uses data/samples/ by default)
make step-3        # fine-tune CRADEL-VL   (Qwen3-VL)
make step-4        # fine-tune CRADEL-OSS  (GPT-OSS-120B, multi-GPU)
make step-5        # fine-tune CRADEL-DS   (DeepSeek comparison)
make compare       # evaluate all three on the held-out test split → leaderboard
make smoke         # offline sanity: schemas, data pipeline, scoring (no GPU needed)
```

Checkpoints land in `model/out/<variant>/` with a training manifest (config hash,
dataset hashes, base revision). Inference adapters load with plain
`peft.AutoPeftModelForCausalLM` (or `ForConditionalGeneration` for VL bases) and can
be served with vLLM/SGLang.

## Honesty labels (same culture as `shared/contract/`)

- **ready**: `scripts/`, `data/`, `eval/`, configs — validated offline (`make smoke`).
- **gpu**: `train/train.py` + `scripts/01_download_base_models.sh` — correct code,
  written to run on a training box; this site sandbox has no GPU and no model-hub
  access, so they have not been executed here.
- The model is a **decision aid inside the agent loop, not a safety boundary** — the
  policy layer and human approvals remain authoritative (see the site's safety copy).
