#!/usr/bin/env python3
"""CRADEL pipeline — STEPS 3-5: fine-tune the CRADEL model family.

One config-driven SFT entrypoint (TRL SFTTrainer + PEFT QLoRA) for all three
variants; only the base model, chat template and small hyper overrides differ
(configs/sft.yaml), so the comparison stays honest.

Usage (training box):
  python model/train/train.py --config model/configs/sft.yaml \
      --registry model/configs/base_models.yaml \
      --variant cradel-vl \
      --data model/data/out \
      --out model/out/cradel-vl

  python model/train/train.py ... --dry-run    # resolve plan + validate data, no GPU

Heavy imports happen inside run() so --dry-run/--help work anywhere.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import time
from pathlib import Path


def load_yaml(path: Path) -> dict:
    try:
        import yaml
    except ImportError:
        raise SystemExit("pyyaml required: python -m pip install pyyaml")
    return yaml.safe_load(path.read_text())


def merged_config(sft: dict, variant: str) -> dict:
    cfg = {k: dict(v) if isinstance(v, dict) else v for k, v in sft.items() if k != "overrides"}
    for section, over in (sft.get("overrides", {}).get(variant, {}) or {}).items():
        if isinstance(over, dict) and isinstance(cfg.get(section), dict):
            cfg[section].update(over)
        else:
            cfg[section] = over
    return cfg


def base_entry(registry: dict, variant: str) -> dict:
    for entry in registry.get("models", {}).values():
        if entry.get("variant") == variant:
            return entry
    raise SystemExit(f"variant {variant!r} not found in registry")


def load_data(data_dir: Path) -> dict:
    splits = {}
    for name in ("train", "val", "test"):
        p = data_dir / f"{name}.jsonl"
        if p.exists():
            splits[name] = [json.loads(l) for l in p.read_text().splitlines() if l.strip()]
    if "train" not in splits or not splits["train"]:
        raise SystemExit(f"no training data in {data_dir} — run scripts/02_prepare_dataset.py first")
    return splits


def resolve_plan(variant: str, cfg: dict, base: dict, data: dict) -> dict:
    return {
        "variant": variant,
        "base_hf_id": base["hf_id"],
        "base_revision": base.get("revision", "main"),
        "modality": base.get("modality", "text"),
        "method": cfg["training"]["method"],
        "lora": cfg["lora"],
        "quantization": cfg["quantization"],
        "training": {k: v for k, v in cfg["training"].items()},
        "records": {k: len(v) for k, v in data.items()},
        "plan_sha256": hashlib.sha256(json.dumps(cfg, sort_keys=True).encode()).hexdigest()[:16],
    }


def run(variant: str, cfg: dict, base: dict, data: dict, out_dir: Path) -> None:
    # Heavy stack — imported only for real runs.
    import torch
    from datasets import Dataset
    from peft import LoraConfig
    from transformers import AutoModelForCausalLM, AutoProcessor, BitsAndBytesConfig, set_seed
    from trl import SFTConfig, SFTTrainer

    set_seed(int(cfg["training"].get("seed", 1337)))
    out_dir.mkdir(parents=True, exist_ok=True)

    q = cfg["quantization"]
    bnb = BitsAndBytesConfig(
        load_in_4bit=bool(q.get("load_in_4bit", True)),
        bnb_4bit_quant_type=q.get("quant_type", "nf4"),
        bnb_4bit_use_double_quant=bool(q.get("double_quant", True)),
        bnb_4bit_compute_dtype=getattr(torch, q.get("compute_dtype", "bfloat16")),
    )
    processor = AutoProcessor.from_pretrained(base["hf_id"], revision=base.get("revision", "main"), trust_remote_code=True)
    model = AutoModelForCausalLM.from_pretrained(
        base["hf_id"], revision=base.get("revision", "main"),
        quantization_config=bnb, torch_dtype=torch.bfloat16,
        device_map="auto", trust_remote_code=True,
    )
    model.gradient_checkpointing_enable()

    l = cfg["lora"]
    lora = LoraConfig(
        r=int(l["r"]), lora_alpha=int(l["alpha"]), lora_dropout=float(l["dropout"]),
        target_modules="all-linear", bias="none", task_type="CAUSAL_LM",
    )

    def to_rows(records):
        # Conversational -> plain-text via the base chat template; VL image columns
        # pass through untouched for multimodal collators.
        rows = {"text": [], "images": []}
        for rec in records:
            msgs = rec["messages"]
            rows["text"].append(processor.apply_chat_template(msgs, tokenize=False))
            imgs = next((m.get("images") for m in msgs if m.get("images")), None)
            rows["images"].append(imgs or [])
        return rows

    train_ds = Dataset.from_dict(to_rows(data["train"]))
    eval_ds = Dataset.from_dict(to_rows(data["val"])) if data.get("val") else None

    t = cfg["training"]
    sft_cfg = SFTConfig(
        output_dir=str(out_dir),
        num_train_epochs=float(t["epochs"]),
        learning_rate=float(t["learning_rate"]),
        lr_scheduler_type=t.get("lr_scheduler", "cosine"),
        warmup_ratio=float(t.get("warmup_ratio", 0.03)),
        per_device_train_batch_size=int(t["per_device_batch_size"]),
        gradient_accumulation_steps=int(t["gradient_accumulation_steps"]),
        max_seq_length=int(t["max_seq_len"]),
        bf16=bool(t.get("bf16", True)),
        optim=t.get("optim", "paged_adamw_8bit"),
        eval_strategy=t.get("eval_strategy", "steps") if eval_ds is not None else "no",
        eval_steps=int(t.get("eval_steps", 100)) if eval_ds is not None else None,
        save_steps=int(t.get("save_steps", 200)),
        save_total_limit=int(t.get("save_total_limit", 2)),
        logging_steps=10,
        seed=int(t.get("seed", 1337)),
        report_to=[],
    )

    trainer = SFTTrainer(
        model=model, args=sft_cfg, train_dataset=train_ds,
        eval_dataset=eval_ds, peft_config=lora, processing_class=processor,
    )
    trainer.train()
    trainer.save_model(str(out_dir / "adapter"))
    processor.save_pretrained(str(out_dir / "adapter"))

    manifest = {
        "variant": variant, "base": base["hf_id"], "revision": base.get("revision", "main"),
        "finished_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "records": {k: len(v) for k, v in data.items()},
        "plan_sha256": hashlib.sha256(json.dumps(cfg, sort_keys=True).encode()).hexdigest()[:16],
    }
    (out_dir / "train_manifest.json").write_text(json.dumps(manifest, indent=2))
    print(json.dumps(manifest, indent=2))


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--config", type=Path, default=Path(__file__).resolve().parents[1] / "configs" / "sft.yaml")
    ap.add_argument("--registry", type=Path, default=Path(__file__).resolve().parents[1] / "configs" / "base_models.yaml")
    ap.add_argument("--variant", required=True, choices=["cradel-vl", "cradel-oss", "cradel-ds"])
    ap.add_argument("--data", type=Path, default=Path(__file__).resolve().parents[1] / "data" / "out")
    ap.add_argument("--out", type=Path, default=None)
    ap.add_argument("--dry-run", action="store_true", help="resolve plan + validate data only")
    args = ap.parse_args()

    sft = load_yaml(args.config)
    registry = load_yaml(args.registry)
    cfg = merged_config(sft, args.variant)
    base = base_entry(registry, args.variant)
    data = load_data(args.data)
    out_dir = args.out or (Path(__file__).resolve().parents[1] / "out" / args.variant)

    plan = resolve_plan(args.variant, cfg, base, data)
    print(json.dumps(plan, indent=2))
    if args.dry_run:
        print("--dry-run: plan resolved, data valid. No training performed.")
        return 0
    run(args.variant, cfg, base, data, out_dir)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
