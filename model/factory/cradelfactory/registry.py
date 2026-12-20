"""Model registry: teachers + the ONE unified student.

Every identifier is recorded with its verification status. The sandbox cannot
reach huggingface.co, so identifiers ship marked "unverified-sandbox"; run
`make factory-check` (or registry.verify_identifiers(online=True)) on a machine
with hub access to flip them to "verified" and record the resolved commit sha.
We never silently substitute a model when verification fails.
"""
from __future__ import annotations

import json
import urllib.error
import urllib.request
from dataclasses import asdict, dataclass, field
from pathlib import Path

KNOWN_ISSUES = [
    {
        "id": "qwen3-vl-7b-identity",
        "where": "model/configs/base_models.yaml (PR #44 registry)",
        "issue": "Qwen/Qwen3-VL-7B-Instruct does not match the Qwen3-VL generation "
                 "(2B/4B/8B/30B-A3B/235B). The 7B size belongs to Qwen2.5-VL.",
        "resolution": "Factory registry uses Qwen/Qwen3-VL-8B-Instruct as the student "
                      "(and 30B-A3B as the same-family perception teacher). Both MUST be "
                      "confirmed with registry.verify_identifiers(online=True) before download; "
                      "if the hub says otherwise, update the registry — never substitute silently.",
    },
]


@dataclass
class ModelSpec:
    key: str
    role: str                      # teacher-perception | teacher-reasoning | teacher-critic | student
    hf_id: str
    revision: str = "main"         # PIN to a commit sha once verified
    license_name: str = "see model card (verify before redistribution)"
    license_url: str = ""
    architecture: str = ""
    params: str = ""
    storage_gb: float = 0.0        # estimated download size
    vram_gb: dict = field(default_factory=dict)   # precision -> estimated total VRAM
    precisions: list = field(default_factory=list)
    quantization: list = field(default_factory=list)
    modality: str = "vl"           # vl | text
    screen_format: str = "tree_plus_image"
    capabilities: list = field(default_factory=list)
    identifier_status: str = "unverified-sandbox"
    resolved_sha: str = ""
    training_compatibility: str = ""
    notes: str = ""

    def to_dict(self) -> dict:
        return asdict(self)


REGISTRY: dict[str, ModelSpec] = {
    "teacher-a": ModelSpec(
        key="teacher-a",
        role="teacher-perception",
        hf_id="Qwen/Qwen3-VL-30B-A3B-Instruct",
        license_url="https://huggingface.co/Qwen/Qwen3-VL-30B-A3B-Instruct",
        architecture="Qwen3-VL (MoE, 30B total / 3B active)",
        params="30B-A3B",
        storage_gb=60.0,
        vram_gb={"bf16": 68.0, "4bit_qloRA": 22.0},
        precisions=["bf16", "fp8"],
        quantization=["nf4", "fp8"],
        modality="vl",
        capabilities=["visual_perception", "screenshot_understanding", "ui_recognition",
                      "spatial_grounding", "visual_grounding"],
        training_compatibility="SAME family as the student -> enables optional logits-based "
                               "distillation (shared tokenizer/vocab projection).",
        notes="Chosen over a 7B teacher so the teacher is strictly stronger than the 8B student "
              "and same-family for logits KD. Alternative: Qwen/Qwen3-VL-8B-Instruct (weaker).",
    ),
    "teacher-b": ModelSpec(
        key="teacher-b",
        role="teacher-reasoning",
        hf_id="openai/gpt-oss-120b",
        license_url="https://huggingface.co/openai/gpt-oss-120b",
        architecture="GPT-OSS (MoE, 120B total / 5.1B active, native MXFP4)",
        params="120B (5.1B active)",
        storage_gb=63.0,
        vram_gb={"mxfp4": 72.0, "4bit_qloRA": 80.0},
        precisions=["mxfp4", "bf16"],
        quantization=["mxfp4", "nf4"],
        modality="text",
        screen_format="tree",
        capabilities=["complex_reasoning", "task_planning", "instruction_following",
                      "structured_output"],
        training_compatibility="Text-only -> distillation is OUTPUT-LEVEL (targets in the "
                               "student's own vocabulary). No weight transfer is possible or attempted.",
    ),
    "teacher-c": ModelSpec(
        key="teacher-c",
        role="teacher-critic",
        hf_id="deepseek-ai/DeepSeek-VL2-Small",
        license_url="https://huggingface.co/deepseek-ai/DeepSeek-VL2-Small",
        architecture="DeepSeek-VL2 (MoE, 16B total / 2.8B active, MLA + DeepSeekMoE)",
        params="16B (2.8B active)",
        storage_gb=32.0,
        vram_gb={"bf16": 38.0, "4bit_qloRA": 12.0},
        precisions=["bf16", "fp8"],
        quantization=["nf4", "fp8"],
        modality="vl",
        capabilities=["complementary_reasoning", "planning", "problem_solving",
                      "visual_language", "critique"],
        training_compatibility="Different architecture from the student -> output-level "
                               "distillation ONLY. Never merge/average weights across architectures.",
    ),
    "student": ModelSpec(
        key="student",
        role="student",
        hf_id="Qwen/Qwen3-VL-8B-Instruct",
        license_url="https://huggingface.co/Qwen/Qwen3-VL-8B-Instruct",
        architecture="Qwen3-VL 8B dense, unified multimodal (vision encoder + LLM in one model)",
        params="8B",
        storage_gb=17.0,
        vram_gb={"bf16": 21.0, "4bit_qloRA": 9.0},
        precisions=["bf16", "fp8"],
        quantization=["nf4", "fp8"],
        modality="vl",
        capabilities=["multimodal", "text_and_image_input", "ui_grounding", "structured_output"],
        training_compatibility="ONE unified multimodal student. Text + screenshots through the "
                               "same interface; no separate vision/reasoning models at inference.",
        notes="Initial candidate per mission spec, subject to hub verification. "
              "If unavailable, Qwen3-VL-8B (non-Instruct) or Qwen3-VL-4B-Instruct are the "
              "documented fallbacks — proposed and recorded here, never silently substituted.",
    ),
}

# Approximate cloud GPU price used for cost estimates only; override via config.
DEFAULT_GPU_HOURLY_USD = 2.0


def teacher_specs() -> list[ModelSpec]:
    return [s for s in REGISTRY.values() if s.role.startswith("teacher")]


def student_spec() -> ModelSpec:
    return REGISTRY["student"]


def verify_identifiers(online: bool = False, timeout: float = 10.0) -> dict:
    """Verify each registry id against the official HF model repo.

    Offline (or on network failure) every id keeps its honest
    "unverified-sandbox" status — never a silent substitution.
    """
    report = {}
    for key, spec in REGISTRY.items():
        entry = {"hf_id": spec.hf_id, "status": spec.identifier_status, "resolved_sha": spec.resolved_sha}
        if not online:
            entry["detail"] = "verification requires huggingface.co access (GPU box: make factory-check)"
        else:
            url = f"https://huggingface.co/api/models/{spec.hf_id}"
            try:
                with urllib.request.urlopen(url, timeout=timeout) as resp:
                    data = json.loads(resp.read())
                sha = (data.get("sha") or "")
                entry["status"] = "verified"
                entry["resolved_sha"] = sha
                spec.identifier_status = "verified"
                spec.resolved_sha = sha
                entry["license"] = (data.get("cardData") or {}).get("license", "see model card")
                entry["siblings"] = len(data.get("siblings", []))
            except (urllib.error.URLError, OSError, ValueError) as exc:
                entry["status"] = "verification-failed"
                entry["detail"] = f"{type(exc).__name__}: {exc} — DO NOT substitute another model."
        report[key] = entry
    return report


def registry_manifest() -> dict:
    return {
        "models": {k: s.to_dict() for k, s in REGISTRY.items()},
        "known_issues": KNOWN_ISSUES,
    }


def write_registry_manifest(path: Path) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(registry_manifest(), indent=2))
    return path
