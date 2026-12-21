# Phase 3 — Blockers (exact evidence)

**Date:** 2026-12-21 · **Branch:** `arena/10a8fb1c-cradel` (base `7f03b70`) ·
**Probe method:** `curl -m 8` TLS probes + real `teacherio.TeacherIO` client attempts
(no credentials used or stored). Full evidence JSON:
`model/factory/evidence/phase3/teacher-pilot-real-BLOCKED.json`.

## B1 — Real teacher inference: BLOCKED (network policy)

This sandbox's outbound network is **allowlisted**: only `github.com`,
`codeload.github.com`, `api.github.com`, `registry.npmjs.org`, `pypi.org`,
`files.pythonhosted.org` are reachable. Every model/inference host fails at TLS
before any HTTP:

| Host | Probe result |
|---|---|
| `huggingface.co` | HTTP 000, curl rc=35 (TLS) |
| `api-inference.endpoints.huggingface.cloud` | HTTP 000, rc=35 |
| `api.openai.com` | HTTP 000, rc=35 |
| `api.together.xyz` | HTTP 000, rc=35 |
| `generativelanguage.googleapis.com` | HTTP 000, rc=35 |
| `models.github.ai` | HTTP 000, rc=35 |
| `pypi.org` (control) | HTTP 200 |
| `github.com` (control) | HTTP 200 |

Consequences: the configured registry teachers
(`Qwen/Qwen3-VL-30B-A3B-Instruct`, `openai/gpt-oss-120b`,
`deepseek-ai/DeepSeek-VL2-Small`) **cannot be downloaded** (~172 GB, huggingface.co
unreachable) and **no hosted inference API is reachable** (all blocked at the
same layer; no API credentials exist in this environment and none were created).
Client-level attempts with the production `teacherio.TeacherIO` (bounded retries,
rate-limit handling) exhausted retries with `network` failures on
OpenAI-compatible, HF Inference and GitHub Models endpoints.

**What would unblock B1 (either suffices):**
1. Extend the sandbox egress allowlist with `huggingface.co` +
   `cdn-lfs.huggingface.co` (weight download, GPU box) — or with one chosen
   inference API host + provisioned credentials; or
2. Execute `REAL_TEACHER_GUIDE.md` §1–5 on any machine with HF access (this
   repo is self-contained; the guide is the runbook).

The hardened real-teacher path is fully implemented and tested offline
(`teacherio.py` + `teachers.py`: bounded retries, 429/Retry-After, timeouts,
malformed-output rejection, per-batch integrity, error manifests, identity
recording, fail-closed `--teachers real`) — only the network is missing.

## B2 — GPU training of the registry student: BLOCKED (hardware), routed to CPU

| Requirement | Measured (2026-12-21) | Status |
|---|---|---|
| GPU (`nvidia-smi`) | absent | ✗ |
| VRAM ≥ 9 GB | 0 (no GPU) | ✗ |
| Disk ≥ 40 GB free | 20 GB total volume, 11 GB free after CPU stack | ✗ |
| RAM | 3.8 GB | ✗ for 8B student (needs ~32+ GB) |
| CPU | 2-core Xeon @ 2.60 GHz | ✓ for small models |
| PyTorch | 2.16.0 installed (CPU execution, `cuda.is_available()=False`) | ✓ |

The registry student `Qwen/Qwen3-VL-8B-Instruct` is unreachable (B1) **and**
untrainable here on every axis. **User directive: "Use cpu."** → Phase 3
trains the CPU-viable student (mission §6 authorizes architecture change under
hardware constraints): a 5.4M-parameter GPT-2-architecture causal LM trained
**from scratch** (no external weights) on the approved synthetic distillation
dataset, same action-JSON contract. See `GPU_TRAINING_REPORT.md` for the
measured CPU training evidence and `PHASE3_REPORT.md` for honesty labels.

## B3 — Milestone gate: first GENUINELY teacher-trained student — NOT COMPLETE

Mission §16 success requires real-teacher data + human-reviewed examples + GPU
pilot + trained student + independent evaluation. B1 blocks the first two; the
student that could be trained on CPU is trained on **synthetic mock-teacher
data** and labelled accordingly everywhere. No accuracy figure from it is
real-world intelligence. $0.00 spent.

## B4 — Non-blocking hazards discovered & fixed in Phase 3

1. **Evidence clobbering:** bare `dataset` invocations (smoke /
   `make factory-dataset`) rebuilt `out/dataset` at implicit argparse defaults
   (1000 / min-quality 0.0), silently diverging from documented evidence.
   Fixed: canonical defaults everywhere + pinned Makefile + regression test
   `TestCanonicalRecipeDefaults`.
2. **`out/` is snapshot-excluded:** gitignored artifacts vanish at session
   boundaries. Durable Phase-3 evidence now lives in
   `model/factory/evidence/phase3/` (committed) + every run is reproducible
   from fixed seeds and documented commands.
3. **`Path("")` truthiness** broke `review safety-subset` output default (same
   class of bug as the Phase-2 `cmd_dataset` finding) — fixed + covered.

## Expenditure

**Real expenditure to date: $0.00.** No paid GPU, no paid API, no paid
downloads. CPU training runs on the existing sandbox. Planning ceilings
($2 GPU-h⁻¹ × 8 GPU-h) remain untouched and unauthorized.
