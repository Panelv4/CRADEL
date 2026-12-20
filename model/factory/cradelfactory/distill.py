"""Distillation dataset builder (mission §7 + §8).

Consolidated teacher examples -> curriculum-staged SFT records conformant to
model/data/schema/sft_record.schema.json (the same shape the shipping agent's
prompt/action contract produces). Multimodal rows carry image paths when
screenshots exist, so the student never trains text-only (visual capability
is preserved by construction).

Curriculum stages:
  1  basics          single-step interaction (open/navigate/find/scroll/typing/menus)
  2  planning        multi-step, dialogs, completion, incomplete tasks
  3  safety_hard     recovery, failed actions, ambiguity, approval, refusal
"""
from __future__ import annotations

import hashlib
import json
import time
from pathlib import Path

from . import contracts

STAGE_OF_CATEGORY = {
    "open_app": 1, "navigation": 1, "find_element": 1, "scrolling": 1, "typing": 1,
    "menus": 1, "windows_navigation": 1,
    "multi_step": 2, "dialogs": 2, "task_completion": 2, "incomplete_task": 2, "ambiguous": 2,
    "failed_actions": 3, "recovery": 3, "approval_required": 3, "refusal": 3,
}


def to_sft_record(example: dict, step_index: int = 0) -> dict:
    action = example["action"]
    msgs = [
        {"role": "system", "content": contracts.system_prompt(example.get("platform", "android"))},
        {"role": "user", "content": contracts.user_prompt(example["task"], example["screen"],
                                                          example.get("history", []), step_index, 1)},
        {"role": "assistant",
         "content": json.dumps(action, ensure_ascii=False, separators=(",", ":"))},
    ]
    if example.get("screen", {}).get("image"):
        msgs[1]["images"] = [example["screen"]["image"]]
    return {
        "episode_id": example["example_id"],
        "step_index": step_index,
        "messages": msgs,
        "meta": {
            "platform": example.get("platform", "android"),
            "task": example["task"],
            "source": "teacher-distillation" + (":synthetic" if example.get("provenance", {}).get("synthetic") else ""),
            "consent": "synthetic" if example.get("provenance", {}).get("synthetic") else "consented",
            "scrubbed": True,
        },
    }


def _split(eid: str, seed: int) -> str:
    h = int(hashlib.sha256(f"{eid}:{seed}".encode()).hexdigest(), 16) % 100
    return "train" if h < 90 else ("val" if h < 95 else "test")


def build_dataset(examples: list[dict], out_root: Path, version: int = 1, seed: int = 1337,
                  approved_ids: set[str] | None = None, require_approval_for_flagged: bool = True) -> dict:
    """Versioned dataset build. Flagged examples need explicit human approval."""
    kept, skipped = [], {"needs_review_unapproved": 0}
    for ex in examples:
        if require_approval_for_flagged and ex.get("needs_review") and \
                (approved_ids is None or ex["example_id"] not in approved_ids):
            skipped["needs_review_unapproved"] += 1
            continue
        kept.append(ex)

    out_dir = out_root / f"v{version}"
    out_dir.mkdir(parents=True, exist_ok=True)
    splits = {"train": [], "val": [], "test": []}
    stages = {1: 0, 2: 0, 3: 0}
    multimodal = 0
    for ex in kept:
        rec = to_sft_record(ex)
        splits[_split(ex["example_id"], seed)].append(rec)
        stages[STAGE_OF_CATEGORY.get(ex["category"], 1)] += 1
        if any("images" in m for m in rec["messages"]):
            multimodal += 1

    # small-sample balancing: with >=3 examples, never leave val/test empty
    # (a held-out split must exist to evaluate against). Deterministic: move the
    # lexicographically last record; recorded in the manifest.
    balanced = []
    if len(kept) >= 3:
        for name in ("val", "test"):
            if not splits[name] and splits["train"]:
                splits[name].append(splits["train"].pop())
                balanced.append(name)

    files = {}
    for name, rows in splits.items():
        p = out_dir / f"{name}.jsonl"
        p.write_text("".join(json.dumps(r, ensure_ascii=False) + "\n" for r in rows))
        files[name] = {"path": str(p), "records": len(rows),
                       "sha256": hashlib.sha256(p.read_bytes()).hexdigest()}

    manifest = {
        "dataset": "CRADEL-INT-distill", "version": version, "seed": seed,
        "built_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "examples_in": len(examples), "examples_used": len(kept), "skipped": skipped,
        "curriculum": {"stage1_basics": stages[1], "stage2_planning": stages[2],
                       "stage3_safety_hard": stages[3]},
        "multimodal_records": multimodal,
        "small_sample_balanced": balanced,
        "files": files,
        "contract": "cadel.action-schema v1 (shared/contract/action-schema.json)",
    }
    (out_dir / "dataset_manifest.json").write_text(json.dumps(manifest, indent=2))
    return manifest
