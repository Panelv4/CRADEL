"""Export the ONE unified model bundle: CRADEL-INTELLIGENCE (mission §13).

Everything a deployment needs — config, versioning, manifests, model card,
deployment config — with honest status fields. Weights are only listed when a
real training run produced them; otherwise status is PENDING-GPU (never faked).
Teachers are explicitly NOT part of the bundle.
"""
from __future__ import annotations

import json
import time
from pathlib import Path

from . import FACTORY_VERSION, STUDENT_NAME
from .registry import student_spec

MODEL_CARD = """# {name} {version}

**ONE unified multimodal student model** — distilled and fine-tuned for CRADEL from
three teacher models used at development time only (Qwen3-VL perception, GPT-OSS-120B
reasoning, DeepSeek-VL2 critique). Teachers are NOT required at inference.

- **Base:** {base} (verified: {base_status})
- **Architecture:** {arch} — text + screenshots through one interface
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


def export_bundle(out_root: Path, version: str = "0.1.0",
                  train_manifest: dict | None = None, dataset_manifest: dict | None = None,
                  eval_report: dict | None = None, weights_dir: Path | None = None) -> dict:
    spec = student_spec()
    bundle = out_root / STUDENT_NAME / version
    bundle.mkdir(parents=True, exist_ok=True)

    weights_status = "PENDING-GPU — no trained weights in this environment" if weights_dir is None \
        else f"present: {weights_dir}"
    version_info = {
        "name": STUDENT_NAME, "version": version, "factory_version": FACTORY_VERSION,
        "created_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "base_model": spec.hf_id, "base_revision": spec.revision,
        "base_identifier_status": spec.identifier_status,
        "architecture": spec.architecture,
        "weights_status": weights_status,
        "weights_path": str(weights_dir) if weights_dir else None,
        "teachers_required_at_inference": False,
    }
    (bundle / "VERSION.json").write_text(json.dumps(version_info, indent=2))

    model_config = {
        "name": STUDENT_NAME, "version": version,
        "model_type": "qwen3_vl_for_causal_lm",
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
                          ("evaluation_report.json", eval_report)):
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
        name=STUDENT_NAME, version=version, base=spec.hf_id,
        base_status=spec.identifier_status, arch=spec.architecture,
        weights_status=weights_status))

    if weights_dir is not None:
        w = bundle / "weights"
        w.mkdir(exist_ok=True)
        (w / "README.txt").write_text(f"weights copied from: {weights_dir}\n")
    return {"bundle": str(bundle), "version_info": version_info, "deployment": deployment}
