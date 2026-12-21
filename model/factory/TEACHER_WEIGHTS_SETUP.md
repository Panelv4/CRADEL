# Teacher Weight Setup — CRADEL intelligence factory

Status: **teacher weights are NOT available in this sandbox** (network allowlist +
hardware). This document records the exact procedure to fetch them (the procedure
directed on 2026-12-20), what was executed here and with which result, and which
weight format fits which hardware. Follow it on a machine with huggingface.co
access; everything below is fail-closed and records provenance.

## 1. Install the Hugging Face CLI

The directed procedure, executed verbatim in this sandbox on 2026-12-21:

```bash
# Option A (directed) — standalone installer
curl -LsSf https://hf.co/cli/install.sh | bash

# Option B (directed) — Python package
python3 -m pip install -U huggingface_hub
```

Sandbox results (evidence: `evidence/phase4/teacher-access-probe-20261221.txt`):

| step | result |
|------|--------|
| A. `curl -LsSf https://hf.co/cli/install.sh` | **FAILED** — `curl: (35) SSL_ERROR_SYSCALL` (hf.co TLS-blocked by sandbox allowlist). Installer not downloaded; did NOT pipe to bash. |
| B. `python3 -m pip install -U huggingface_hub` | **OK** — `huggingface_hub 2.8.0` from pypi (allowlisted); `hf` binary at `~/.local/bin/hf`. |

## 2. Download the teacher weights

The registries' teacher identities (`model/factory/registry.py`, `identifier_status:
"unverified-sandbox"` for all — pinned revisions must be confirmed on a networked
machine before production use):

| registry role | HF repo | download size | VRAM (bf16 / quant) | license (verify before use) |
|---|---|---|---|---|
| teacher-a | `Qwen/Qwen3-VL-30B-A3B-Instruct` | ~60 GB | 68 / 22 GB (4-bit QLoRA) | Apache-2.0 (check) |
| teacher-b | `openai/gpt-oss-120b` | ~63 GB | 72 / 80 GB (mxfp4 / 4-bit) | Apache-2.0 (check) |
| teacher-c | `deepseek-ai/DeepSeek-VL2-Small` | ~32 GB | 38 / 12 GB (4-bit QLoRA) | DeepSeek license (check) |
| student (registry) | `Qwen/Qwen3-VL-8B-Instruct` | ~17 GB | 21 / 9 GB (4-bit QLoRA) | Apache-2.0 (check) |

### Choose the weight format for YOUR hardware

`hf download` pulls whole repos; `--exclude` keeps only the format you need:

```bash
# NVIDIA / datacenter GPU, bf16 — standard safetensors (the directed example)
hf download openai/gpt-oss-120b --exclude "original/*" "metal/*" --local-dir ./gpt-oss-120b

# Metal (Apple) — the metal/ tree instead of original/
hf download openai/gpt-oss-120b --exclude "original/*" --local-dir ./gpt-oss-120b

# Low VRAM — prefer the repo's quantized/4-bit/mlx or gguf mirror if published;
# see each model card. QLoRA serving needs >= the "quant" VRAM column above.
```

Same pattern for the other teachers:

```bash
hf download Qwen/Qwen3-VL-30B-A3B-Instruct --exclude "original/*" --local-dir ./qwen3-vl-30b
hf download deepseek-ai/DeepSeek-VL2-Small   --exclude "original/*" --local-dir ./deepseek-vl2-small
```

## 3. Verify & run

```bash
pip install gpt-oss                       # only for gpt-oss-* models
python -m gpt_oss.chat --model-path ./gpt-oss-120b   # sanity-check the weights

# generic path (any HF-format weights):
pip install -U transformers accelerate
python -c "from transformers import AutoModelForCausalLM as M; \
           m=M.from_pretrained('./gpt-oss-120b', device_map='auto'); print(m.name_or_path)"
```

Sandbox results: `pip install gpt-oss` → **"No matching distribution found"**
(pypi has no such distribution here). `transformers`/`accelerate` install fine.
Verification could not run: no weights exist here (see §4).

## 4. Why nothing could be fetched in this sandbox (2026-12-21)

Executed `~/.local/bin/hf download openai/gpt-oss-120b --exclude "original/*" "metal/*"
--local-dir ./gpt-oss-120b` exactly as directed. Result: **5 retries, then
"TLS/SSL connection has been closed (EOF)"** on every request to
`huggingface.co` — the sandbox network allowlist permits only
`github.com`, `codeload.github.com`, `api.github.com`, `registry.npmjs.org`,
`pypi.org`, `files.pythonhosted.org`. `hf.co` fails the same way (`curl: (35)`).

Alternatives investigated and exhausted (all recorded in the evidence file):

1. huggingface.co / hf.co direct — TLS blocked (rc=35).
2. HF Inference Endpoints (`api-inference.endpoints.huggingface.cloud`) — blocked.
3. OpenAI / Together APIs — blocked (and not licensed for this use without keys).
4. GitHub Git-LFS copies of small weights (TinyLlama-1.1B-Chat-v1.0, gpt2 Q8,
   gemma-3-270m-it in `Lagrange-Labs/deep-prove`) — LFS batch API returns
   403 "Resource not accessible by integration"; `media.githubusercontent.com`
   is not allowlisted; `codeload` tarballs exclude LFS blobs (10 MB tarball =
   pointers only).
5. Non-LFS weights committed to GitHub (code search across `*.safetensors`,
   `*.gguf`, GPT-2/Qwen config trees) — every candidate was a config, tokenizer,
   or a stub ("please download the model from hugging face platform").
6. pypi wheels bundling a generative LM — none exist (checked gpt-oss, textgenrnn,
   gpt-2-simple, chatterbot and friends).
7. Connected Google Drive (user's own files) — no weights present.

Hardware reality (even with the network opened): this box has **20 GB disk /
3.8 GB RAM / no GPU**. The SMALLEST configured registry model needs 17 GB
download + 9 GB VRAM (4-bit). None of the four configured models fits or runs
here. A machine for teacher-b (gpt-oss-120b) needs ≥ 80 GB free disk and a
≥ 80 GB-VRAM GPU (or its official CPU/Metal paths at reduced speed).

## 5. Bring the data back

Once weights run on a suitable machine, produce teacher generations there and
return the JSONL (see `PHASE3_REPORT.md` "bring-back path"). The factory's
`teacherio.TeacherIO` + `generate.run_generation` accept real teacher outputs
without code changes; provenance, review (`review queue|approve`), distill and
training all proceed locally. Tokens go ONLY in `CRADEL_INFERENCE_API_KEY` —
never in files, commits, or scripts.
