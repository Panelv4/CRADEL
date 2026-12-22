"""Export the ONE unified model bundle: CRADEL-INTELLIGENCE (mission §13).

Everything a deployment needs — config, versioning, manifests, model card,
deployment config — with honest status fields. Weights are only listed when a
real training run produced them; otherwise status is PENDING-GPU (never faked).
Teachers are explicitly NOT part of the bundle.
"""
from __future__ import annotations

import hashlib
import json
import time
from pathlib import Path

from . import FACTORY_VERSION, STUDENT_NAME
from .registry import student_spec

MODEL_CARD = """# {name} {version}

**ONE unified model** for CRADEL. {origin}

- **Base:** {base} (verified: {base_status})
- **Architecture:** {arch}
- **Contract:** emits exactly one action JSON per step, `cadel.action-schema` v1
- **Training data:** teacher-distilled, privacy-scrubbed, safety-gated; provenance in
  `dataset_manifest.json`. Synthetic data is labelled and is NOT real-world evidence.
- **Safety:** the model is a decision aid. CRADEL's deterministic policy engine keeps
  permission enforcement, approvals, action restrictions and STOP.

## Honesty labels
- **ready** — config, tokenizer/processor config, manifests, eval report, serving.
- **weights** — see `VERSION.json`: `{weights_status}`
- Benchmark numbers in `evaluation_report.md` describe the held-out split they were
  measured on and nothing more.
"""

REPRODUCE = """# Reproducing {name} {version}

Every artifact in this bundle has a SHA-256 entry in `SHA256SUMS`
(`sha256sum -c SHA256SUMS` from the bundle root). Weights status for this
build: **{weights_status}**

## Offline preparation (no GPU, no downloads — what built this bundle's manifests)

```bash
# 1. scenario catalog + teacher generation (mock teachers = labelled SYNTHETIC)
python3 -m cradelfactory.cli dataset --teachers mock --target 1200 --seed 1337 \\
    --min-quality 0.6 --out model/factory/out/dataset

# 2. distill to SFT splits (group-aware, leakage-checked)
python3 -m cradelfactory.cli distill --approved-ids model/factory/out/approved_ids.json \\
    --version 1 --seed 1337

# 3. preprocessing verification (offline heuristic; exact with tokenizers)
python3 -m cradelfactory.cli prep --max-seq-len 8192
```

## GPU box (real teachers + real training — required for real weights)

```bash
# 0. verify identifiers + download weights (see model/factory/GPU_EXECUTION_PLAN.md)
python3 -m cradelfactory.cli check --online && python3 -m cradelfactory.cli download --online

# 1. real teacher generation (REAL teacher inference — GPU)
python3 -m cradelfactory.cli dataset --teachers real --target 1000 --seed 1337 \\
    --min-quality 0.6 --out model/factory/out/dataset

# 2. review flagged examples, then distill with explicit approval
python3 -m cradelfactory.cli distill --approved-ids <reviewed_ids.json> --version 1 --seed 1337

# 3. 50-step pilot first (budget gate), then full training
python3 -m cradelfactory.cli train --steps 50 --seed 1337 --dry-run   # config check
python3 -m cradelfactory.cli train --steps 50 --seed 1337             # PILOT
python3 -m cradelfactory.cli train --resume <adapter_dir> --seed 1337 # full run after approval

# 4. evaluate on the untouched test split, then export
python3 -m cradelfactory.cli evaluate --predictions <model_outputs.jsonl>
python3 -m cradelfactory.cli export --weights <adapter_dir>
```

Fixed seed for this build: **{seed}**. Dataset manifest + train manifest in this
bundle record the exact inputs; `evaluation_report.json` holds measured results
only. Synthetic/mock results are labelled and are NOT real-world performance.
"""


def export_bundle(out_root: Path, version: str = "0.1.0",
                  train_manifest: dict | None = None, dataset_manifest: dict | None = None,
                  eval_report: dict | None = None, weights_dir: Path | None = None,
                  teacher_provenance: dict | None = None) -> dict:
    spec = student_spec()
    bundle = out_root / STUDENT_NAME / version
    bundle.mkdir(parents=True, exist_ok=True)

    # Identity of the ACTUAL exported weights (mission: never misrepresent model
    # identity). When a training manifest carries honest labels, every identity
    # field describes that artifact; registry fields are demoted to
    # "registry_target". Without a manifest the registry description is kept
    # but explicitly marked UNVERIFIED.
    honest = (train_manifest or {}).get("honest_labels") or {}
    actual_arch = honest.get("model")
    if actual_arch:
        identity_status = "verified-from-training-manifest"
        origin = ("This bundle contains the artifact described in "
                  "`training_manifest.json` — identity taken from its honest labels. "
                  "It is NOT the registry student and NOT a teacher-distilled model. "
                  "Teachers are development-time only and are NOT required at inference.")
    else:
        identity_status = "REGISTRY-TARGET-DESCRIPTION-UNVERIFIED"
        origin = ("**Identity caution:** no training manifest accompanied these weights; "
                  "the base/architecture fields below are the REGISTRY TARGET description "
                  "and were NOT verified to match the exported weight files.")

    weights_status = "PENDING-GPU — no trained weights in this environment" if weights_dir is None \
        else f"present: {weights_dir}"
    version_info = {
        "name": STUDENT_NAME, "version": version, "factory_version": FACTORY_VERSION,
        "created_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "identity_status": identity_status,
        "base_model": actual_arch and "none — trained from scratch" or spec.hf_id,
        "base_revision": None if actual_arch else spec.revision,
        "base_identifier_status": ("not-applicable-from-scratch" if actual_arch
                                   else spec.identifier_status),
        "architecture": actual_arch or spec.architecture,
        "registry_target": {"base_model": spec.hf_id, "revision": spec.revision,
                            "identifier_status": spec.identifier_status,
                            "architecture": spec.architecture},
        "weights_status": weights_status,
        "weights_path": str(weights_dir) if weights_dir else None,
        "teachers_required_at_inference": False,
    }
    (bundle / "VERSION.json").write_text(json.dumps(version_info, indent=2))

    if actual_arch:
        model_config = {
            "name": STUDENT_NAME, "version": version,
            "model_type": "gpt2-architecture causal LM, trained from scratch (see training_manifest.config)",
            "base": "none — from scratch (registry target for future distillation: "
                    f"{spec.hf_id} @ {spec.revision}, status {spec.identifier_status})",
            "multimodal": {"text": True, "image": False,
                           "note": "text + serialized screen-tree only; NO vision encoder in this artifact"},
            "generation": { "max_new_tokens": 200, "do_sample": False,
                           "output_format": "one JSON action per cadel.action-schema v1"},
            "safety": {"policy_engine": "external (CRADEL runtime) — model never grants permissions"},
        }
    else:
        model_config = {
            "name": STUDENT_NAME, "version": version,
            "model_type": "qwen3_vl_for_causal_lm",
            "model_type_status": "REGISTRY TARGET — unverified against exported weights",
            "base": spec.hf_id, "revision": spec.revision,
            "multimodal": {"text": True, "image": True,
                           "note": "single unified model interface; no separate vision model"},
            "generation": {"max_new_tokens": 200, "do_sample": False,
                           "output_format": "one JSON action per cadel.action-schema v1"},
            "safety": {"policy_engine": "external (CRADEL runtime) — model never grants permissions"},
        }
    (bundle / "model_config.json").write_text(json.dumps(model_config, indent=2))

    for name, payload in (("training_manifest.json", train_manifest),
                          ("dataset_manifest.json", dataset_manifest),
                          ("evaluation_report.json", eval_report),
                          ("teacher_provenance_manifest.json", teacher_provenance)):
        (bundle / name).write_text(json.dumps(payload or {"status": "pending"}, indent=2))

    deployment = {
        "serve": "python -m cradelfactory.cli deploy --bundle <this dir>",
        "model_path": str(bundle / "weights" if weights_dir is None else weights_dir),
        "model_version": version,
        "auth": {"type": "bearer", "token_env": "CRADEL_INTELLIGENCE_TOKEN"},
        "concurrency": {"max_inflight": 4, "overload_response": 503},
        "endpoints": ["/v1/health", "/v1/models", "/v1/action", "/v1/action/stream"],
        "logging": {"redact": True, "note": "screens/tasks are hashed, never raw-logged"},
        "teachers_required": False,
    }
    (bundle / "deployment.json").write_text(json.dumps(deployment, indent=2))
    (bundle / "MODEL_CARD.md").write_text(MODEL_CARD.format(
        name=STUDENT_NAME, version=version,
        origin=origin,
        base=(spec.hf_id if not actual_arch
              else "none — trained from scratch"),
        base_status=(spec.identifier_status if not actual_arch
                     else "not-applicable-from-scratch"),
        arch=actual_arch or spec.architecture,
        weights_status=weights_status))

    if weights_dir is not None:
        import shutil
        w = bundle / "weights"
        w.mkdir(exist_ok=True)
        src = Path(weights_dir)
        copied = []
        if src.exists():
            for f in sorted(src.iterdir()):
                if f.is_file():
                    shutil.copy2(f, w / f.name)
                    copied.append(f.name)
        (w / "README.txt").write_text(
            f"weights copied from: {weights_dir}\nfiles: {', '.join(copied) or '(none found)'}\n")

    (bundle / "REPRODUCE.md").write_text(REPRODUCE.format(
        name=STUDENT_NAME, version=version, weights_status=weights_status, seed=1337))

    # SHA-256 manifest over every bundle file (self excluded)
    sums = []
    for p in sorted(bundle.rglob("*")):
        if p.is_file() and p.name != "SHA256SUMS":
            sums.append(f"{hashlib.sha256(p.read_bytes()).hexdigest()}  {p.relative_to(bundle)}")
    (bundle / "SHA256SUMS").write_text("\n".join(sums) + "\n")

    return {"bundle": str(bundle), "version_info": version_info, "deployment": deployment,
            "sha256sums_path": str(bundle / "SHA256SUMS"),
            "reproduce_path": str(bundle / "REPRODUCE.md")}
