# CRADEL Model Factory — final engineering report

Date: 2026-12-20 · Factory version 1.0.0 · Branch: `arena/e33d7fd3-cradel`

## 1. Deliverable

**ONE unified model: CRADEL-INTELLIGENCE** — a single multimodal student
(Qwen3-VL-8B family) that performs all CRADEL capabilities (screen interpretation,
UI grounding, planning, structured action generation, recovery, completion
verification) through one text+image interface, emitting exactly one action JSON
per `cadel.action-schema` v1. Teachers are development-time knowledge sources
only; the deployment config references exactly one model and requires zero
teachers at inference (asserted by tests §17-11/12).

## 2. Files created / modified

**Created (`model/factory/`)**
- `cradelfactory/registry.py` — teacher+student registry, honest identifier
  verification, KNOWN_ISSUES register
- `cradelfactory/resources.py` — GPU/VRAM/RAM/disk checks, job estimates, budgets
- `cradelfactory/download.py` — resumable, checksummed, deduplicating downloader
- `cradelfactory/safety.py` — PII scrubbing, sensitive-screen exclusion, ACTION
  GATE, append-only audit log
- `cradelfactory/contracts.py` — shipping contract loading/validation/prompt shape
- `cradelfactory/teachers.py` — teacher roles (perception/plan/critic), sequential
  loading pool, agreement/contradiction analysis, quality scoring, dedup
- `cradelfactory/generate.py` — A→B→C→validate→consolidate orchestration, 16
  scenario categories (all of mission §8), human review queue
- `cradelfactory/distill.py` — curriculum-staged SFT dataset (stages 1–3),
  versioned manifests, small-sample balancing
- `cradelfactory/train.py` — automated training entrypoint (env gate → data →
  recipe → checkpoints → export), merge-compatibility validation
- `cradelfactory/evaluate.py` — full §11 metric table incl. grounding, recovery,
  early-completion, safety violations, latency
- `cradelfactory/improve.py` — bounded improvement loop + explicit promotion gate
- `cradelfactory/export.py` — CRADEL-INTELLIGENCE bundle (config, VERSION,
  manifests, MODEL_CARD, deployment config)
- `cradelfactory/serve.py` — authenticated, concurrency-controlled, privacy-logged
  HTTP API (health/models/action/action-stream) with mock + transformers backends
- `cradelfactory/cli.py`, `__main__.py`, `tests/test_factory.py` (31 tests),
  `README.md`, `REPORT.md`, `.gitignore`

**Modified**
- `Makefile` (new, root) — `factory-*` command surface
- `model/configs/base_models.yaml` — additive note about the Qwen3-VL-7B
  identifier issue (file otherwise untouched; PR #44 pipeline preserved)

## 3. Architecture

Teacher responses are never trusted for fluency: every candidate action passes
contract validation → safety gate → agreement/contradiction analysis → quality
scoring → dedup; ambiguous or safety-sensitive cases go to a human review queue
and are EXCLUDED from training until approved. Distillation is output-level on
consolidated examples (multimodal rows preserve visual capability); the only
same-family pair (teacher-a/student) optionally supports logits KD after a pilot.

## 4. Teacher identifiers & verification status

| Role | Identifier | Status |
|---|---|---|
| teacher-a perception | `Qwen/Qwen3-VL-30B-A3B-Instruct` | **unverified-sandbox** — run `make factory-check` on a hub-connected machine |
| teacher-b reasoning | `openai/gpt-oss-120b` | unverified-sandbox |
| teacher-c critic | `deepseek-ai/DeepSeek-VL2-Small` | unverified-sandbox |
| student | `Qwen/Qwen3-VL-8B-Instruct` | unverified-sandbox |

This sandbox cannot reach huggingface.co — every id is honestly marked
unverified; nothing was silently substituted. Registry KNOWN_ISSUE
`qwen3-vl-7b-identity`: PR #44's `Qwen3-VL-7B-Instruct` does not match the
Qwen3-VL generation (7B belongs to Qwen2.5-VL). **Verify both before download.**

## 5. Student selection

`Qwen3-VL-8B-Instruct`: unified multimodal (vision+LLM in one model), text and
screenshots through one interface, same family as the strongest perception
teacher (enables optional logits KD), 8B fits a 24GB QLoRA box. Fallbacks
(documented, never silent): Qwen3-VL-8B (non-Instruct), Qwen3-VL-4B-Instruct.

## 6. Dataset generation results (mock teachers, synthetic — labelled as such)

- 16/16 scenario categories generated, 0 rejected, **2 flagged for human review**
  (refusal + approval-required) and correctly excluded pending approval
- Distill v1: 14 examples → 12 train / 1 val / 1 test (small-sample balanced),
  curriculum 7/5/2, all contract-valid, provenance on every example

## 7. Smoke-test & acceptance results (real, this environment)

- `make factory-test` → **31 tests OK** (mission §17 criteria 1–14, offline-able)
- `make factory-smoke` → **green**: contract intact (14 actions), safety gate
  rejects password typing, teacher orchestration + consolidation, dataset +
  distillation manifests, training plan resolution, **GPU gate REJECTS this
  environment as designed**, held-out eval self-test discriminates
  (perfect: action_accuracy 1.0 vs noisy 0.0), improvement loop 2 iterations with
  approval-gated promotion, export bundle with `weights_status: PENDING-GPU`,
  serve round-trip with text+image → contract-valid action, auth + 503 overload.

## 8. Actual GPU training status / blockers

**Not run** — this sandbox has no GPU and blocks model hubs. Nothing faked:
exported bundle honestly reads `weights_status: PENDING-GPU`. Blockers for the
real run: (1) hub-connected GPU machine, (2) identifier verification, (3) disk.

## 9. Estimated GPU requirements & cost (estimates; pilot before committing)

| Job | GPU | VRAM | Storage | Time est. | Cost est. |
|---|---|---|---|---|---|
| CRADEL-INTELLIGENCE QLoRA (2k steps) | 1× A100/L40S 24GB+ | ~9–21GB | ~40GB | 2–6h | $5–15 |
| teacher-a distillation generation | 1× 24GB+ (4bit) | ~22GB | ~60GB | 2–4h | $5–10 |
| teacher-b (gpt-oss-120b) generation | 1× 80GB | ~72GB | ~63GB | 3–6h | $10–25 |
| teacher-c generation | 1× 24GB | ~12–38GB | ~32GB | 1–2h | $2–5 |

Total first full pass ≈ **$25–70** at ~$2/GPU-hr. Resource gates refuse any job
whose pre-flight estimate exceeds configured budgets.

## 10. Exact commands — GPU box

```bash
python -m pip install -U 'huggingface_hub[cli]' torch transformers trl peft \
    accelerate datasets bitsandbytes pillow pyyaml jsonschema
make factory-check          # --online identifier verification (edit registry if it objects)
make factory-download       # resumable, checksummed; HF_TOKEN for gated models
make factory-dataset        # real teachers: swap MockTeacher -> TransformersTeacher in cli
make factory-distill
make factory-train          # (drop --dry-run in cli cmd, or run cradelfactory train)
make factory-evaluate
make factory-improve
make factory-export --weights out/train/adapter
```

## 11. Deploy CRADEL-INTELLIGENCE

1. `python -m cradelfactory export --version 1.0.0 --weights <trained adapter|merged ckpt>`
2. `export CRADEL_INTELLIGENCE_TOKEN=<strong token>`
3. `python -m cradelfactory deploy --port 8090 --version 1.0.0` (internal/private endpoint)
4. Point CRADEL's model configuration at the endpoint — users supply **no** API
   keys and install **no** local models; Intelligence is a first-party capability.
5. Permissions/approvals/STOP stay in CRADEL's deterministic policy engine.
