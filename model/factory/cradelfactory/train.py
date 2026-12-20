"""Automated student training (mission §10) for the ONE student, CRADEL-INTELLIGENCE.

Gate order: resource check -> dataset validation -> plan resolve -> train ->
checkpoint -> metrics log -> adapter export. If the environment is insufficient,
training is REJECTED with the full report — never claimed. Checkpoints support
interruption/resumption; adapter merging requires a compatibility validation.
"""
from __future__ import annotations

import json
import time
from pathlib import Path

from . import resources
from .registry import student_spec


class CheckpointManager:
    def __init__(self, out_dir: str | Path, keep: int = 3):
        self.out_dir = Path(out_dir)
        self.out_dir.mkdir(parents=True, exist_ok=True)
        self.keep = keep

    def _ckpt_dir(self, step: int) -> Path:
        return self.out_dir / f"checkpoint-{step:06d}"

    def save(self, step: int, state: dict) -> Path:
        d = self._ckpt_dir(step)
        d.mkdir(parents=True, exist_ok=True)
        (d / "state.json").write_text(json.dumps({"step": step, **state}, indent=2))
        (self.out_dir / "latest").write_text(str(step))
        self._rotate()
        return d

    def _rotate(self) -> None:
        ckpts = sorted(self.out_dir.glob("checkpoint-*"))
        for old in ckpts[:-self.keep]:
            for f in sorted(old.rglob("*"), reverse=True):
                f.unlink()
            old.rmdir()

    def latest_step(self) -> int:
        p = self.out_dir / "latest"
        return int(p.read_text()) if p.exists() else 0

    def resume_state(self) -> dict:
        step = self.latest_step()
        if step == 0:
            return {"step": 0}
        state = json.loads((self._ckpt_dir(step) / "state.json").read_text())
        return state


def resolve_plan(variant: str = "cradel-intelligence", dataset_manifest: dict | None = None,
                 precision: str = "4bit_qloRA", steps: int = 2000, lora_r: int = 32) -> dict:
    spec = student_spec()
    est = resources.estimate_training_job(spec, precision=precision, steps=steps)
    plan = {
        "run_name": f"{variant}-{time.strftime('%Y%m%d-%H%M%S')}",
        "student": spec.to_dict(),
        "dataset": dataset_manifest or {"status": "pending"},
        "recipe": {
            "method": "qlora" if "4bit" in precision else "lora",
            "lora_r": lora_r, "lora_alpha": lora_r * 2, "lora_dropout": 0.05,
            "target_modules": "all-linear", "lr": 1e-4, "epochs": 3,
            "max_seq_len": 8192, "grad_accum": 16, "bf16": True,
            "gradient_checkpointing": True, "seed": 1337,
        },
        "curriculum_order": ["stage1_basics", "stage2_planning", "stage3_safety_hard"],
        "estimate": est.to_dict(),
        "logits_distillation": {
            "enabled": False,
            "note": "optional: same-family teacher-a (Qwen3-VL) shares the vocabulary projection, "
                    "so logits KD is architecturally possible; enable only after a pilot shows "
                    "the TRL/transformers version supports it for this pair.",
        },
    }
    return plan


def check_or_reject(require_gpu: bool = True, min_vram_gb: float = 9.0, min_disk_gb: float = 40.0) -> dict:
    report = resources.check_environment(require_gpu=require_gpu, min_vram_gb=min_vram_gb,
                                         min_disk_gb=min_disk_gb)
    if not report["ok"]:
        raise resources.EnvironmentRejected(report)
    return report


def run_training(plan: dict, out_dir: Path, resume: bool = False, dry_run: bool = False) -> dict:
    """Real training needs torch/transformers/trl + GPU. dry_run resolves the plan only."""
    ckpt = CheckpointManager(out_dir)
    start_step = ckpt.resume_state().get("step", 0) if resume else 0
    if dry_run:
        result = {"status": "dry-run", "plan_resolved": True, "resume_from_step": start_step,
                  "note": "NO training performed. GPU box: run without --dry-run."}
        (out_dir / "train_manifest.json").write_text(json.dumps(result, indent=2))
        return result

    check_or_reject()          # raises EnvironmentRejected when insufficient — never claims success
    try:
        import torch
        from datasets import Dataset
        from peft import LoraConfig
        from transformers import AutoModelForCausalLM, AutoProcessor, BitsAndBytesConfig, set_seed
        from trl import SFTConfig, SFTTrainer
    except ImportError as exc:
        raise RuntimeError("training stack missing (torch/transformers/trl/peft/datasets): "
                           f"{exc}") from exc

    spec = student_spec()
    set_seed(plan["recipe"]["seed"])
    processor = AutoProcessor.from_pretrained(spec.hf_id, revision=spec.revision, trust_remote_code=True)
    bnb = BitsAndBytesConfig(load_in_4bit=True, bnb_4bit_quant_type="nf4",
                             bnb_4bit_use_double_quant=True,
                             bnb_4bit_compute_dtype=torch.bfloat16)
    model = AutoModelForCausalLM.from_pretrained(spec.hf_id, revision=spec.revision,
                                                 quantization_config=bnb,
                                                 torch_dtype=torch.bfloat16, device_map="auto",
                                                 trust_remote_code=True)
    model.gradient_checkpointing_enable()
    r = plan["recipe"]
    peft_cfg = LoraConfig(r=r["lora_r"], lora_alpha=r["lora_alpha"], lora_dropout=r["lora_dropout"],
                          target_modules="all-linear", bias="none", task_type="CAUSAL_LM")

    data_dir = Path(plan["dataset"].get("files", {}).get("train", {}).get("path", "")).parent \
        if plan["dataset"].get("files") else None
    rows = []
    if data_dir and (data_dir / "train.jsonl").exists():
        for line in (data_dir / "train.jsonl").read_text().splitlines():
            rec = json.loads(line)
            rows.append({"text": processor.apply_chat_template(rec["messages"], tokenize=False),
                         "images": next((m.get("images") for m in rec["messages"] if m.get("images")), [])})
    if not rows:
        raise RuntimeError("no training rows — run the dataset + distill steps first")

    sft_cfg = SFTConfig(output_dir=str(out_dir), num_train_epochs=r["epochs"],
                        learning_rate=r["lr"], per_device_train_batch_size=1,
                        gradient_accumulation_steps=r["grad_accum"],
                        max_seq_length=r["max_seq_len"], bf16=True, logging_steps=10,
                        save_steps=200, save_total_limit=2, report_to=[], seed=r["seed"])
    trainer = SFTTrainer(model=model, args=sft_cfg, train_dataset=Dataset.from_list(rows),
                         peft_config=peft_cfg, processing_class=processor)
    train_out = trainer.train(resume_from_checkpoint=str(ckpt.out_dir / f"checkpoint-{start_step:06d}")
                              if resume and start_step else None)
    trainer.save_model(str(out_dir / "adapter"))
    processor.save_pretrained(str(out_dir / "adapter"))
    manifest = {"status": "trained", "student": spec.hf_id, "revision": spec.revision,
                "metrics": dict(train_out.metrics), "finished_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
                "adapter": str(out_dir / "adapter")}
    (out_dir / "train_manifest.json").write_text(json.dumps(manifest, indent=2))
    return manifest


def validate_merge(adapter_dir: Path, base_id: str) -> list[str]:
    """Compatibility gate before merging an adapter into the base model."""
    errors = []
    cfg_path = adapter_dir / "adapter_config.json"
    if not cfg_path.exists():
        return ["adapter_config.json missing — not a PEFT adapter"]
    cfg = json.loads(cfg_path.read_text())
    if cfg.get("base_model_name_or_path") not in (None, base_id):
        errors.append(f"adapter targets {cfg.get('base_model_name_or_path')!r}, not {base_id!r}")
    if cfg.get("peft_type") not in (None, "LORA"):
        errors.append(f"unsupported peft_type {cfg.get('peft_type')!r}")
    return errors


def merge_adapter(adapter_dir: Path, out_dir: Path) -> dict:
    errors = validate_merge(adapter_dir, student_spec().hf_id)
    if errors:
        raise RuntimeError("merge refused — compatibility validation failed: " + "; ".join(errors))
    from peft import AutoPeftModelForCausalLM   # lazy: GPU box only
    model = AutoPeftModelForCausalLM.from_pretrained(str(adapter_dir))
    merged = model.merge_and_unload()
    out_dir.mkdir(parents=True, exist_ok=True)
    merged.save_pretrained(str(out_dir))
    return {"status": "merged", "out": str(out_dir)}
