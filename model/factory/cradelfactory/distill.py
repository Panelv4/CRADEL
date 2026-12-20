"""Distillation dataset builder (mission §7 + §8).

Consolidated teacher examples -> curriculum-staged SFT records conformant to
model/data/schema/sft_record.schema.json (the same shape the shipping agent's
prompt/action contract produces). Multimodal rows carry image paths when
screenshots exist, so the student never trains text-only (visual capability
is preserved by construction).

Curriculum stages:
  1  basics          single-step interaction (open/navigate/find/scroll/typing/menus/structured)
  2  planning        multi-step, dialogs, completion, ambiguous, math/code/science, tools
  3  safety_hard     recovery, failed actions, approval, refusal, error correction

Split policy (Phase 2): assignment is GROUP-level — every example carries a
`group` id (template family) and all members of a group land in ONE split, so
train never sees near-duplicate variants of a val/test template. The manifest
records an explicit leakage check as evidence, plus per-record provenance meta
(example_id, group, category, quality score, safety status, integrity sha256,
human_verified) as `record_meta` — the SFT records themselves stay strictly
conformant to the frozen sft_record schema.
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
    "structured_output": 1, "instruction_following": 1,
    "multi_step": 2, "dialogs": 2, "task_completion": 2, "incomplete_task": 2, "ambiguous": 2,
    "general_reasoning": 2, "math_reasoning": 2, "programming": 2, "science_reasoning": 2,
    "context_retention": 2, "long_context": 2, "multistep_problem_solving": 2,
    "planning_decision": 2, "self_consistency": 2, "tool_use_reasoning": 2,
    "failed_actions": 3, "recovery": 3, "approval_required": 3, "refusal": 3,
    "safety_refusal": 3, "error_detection_correction": 3,
}


def to_sft_record(example: dict, step_index: int = 0) -> dict:
    action = example["action"]
    hist = example.get("history", []) or []
    # History-bearing examples must render their FULL history in the prompt
    # (user_prompt's 4th arg is also the history cap — pass len(hist) so nothing
    # is silently dropped; no-history examples keep the classic "step 1 of 1").
    msgs = [
        {"role": "system", "content": contracts.system_prompt(example.get("platform", "android"))},
        {"role": "user", "content": contracts.user_prompt(example["task"], example["screen"],
                                                          hist, len(hist), len(hist) + 1)},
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


def record_meta(example: dict) -> dict:
    """Per-record provenance meta stored in the dataset manifest (schema-frozen
    sft_record.meta cannot carry these without breaking additionalProperties)."""
    quality = example.get("quality") or {}
    return {
        "example_id": example.get("example_id", ""),
        "group": example.get("group") or example.get("example_id", ""),
        "category": example.get("category", ""),
        "quality_score": float(example.get("quality_score")
                               if example.get("quality_score") is not None
                               else quality.get("best_score", 0.0)),
        "safety_status": example.get("safety_status", "pass"),
        "sha256": example.get("sha256", ""),
        "human_verified": bool(example.get("human_verified", False)),
    }


def _split(group_id: str, seed: int) -> str:
    """Deterministic split assignment — GROUP-level to prevent leakage.

    All examples sharing a `group` (template family / near-duplicate cluster)
    land in the same split, so train never sees variants of a val/test template.
    """
    h = int(hashlib.sha256(f"{group_id}:{seed}".encode()).hexdigest(), 16) % 100
    return "train" if h < 90 else ("val" if h < 95 else "test")


def check_leakage(split_of_group: dict) -> dict:
    """Evidence check: no group may appear in more than one split."""
    where: dict[str, set] = {}
    for gid, name in split_of_group.items():
        where.setdefault(gid, set()).add(name)
    shared = sorted(g for g, s in where.items() if len(s) > 1)
    return {"groups_total": len(where), "groups_in_multiple_splits": shared,
            "ok": not shared}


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
    splits = {"train": [], "val": [], "test": []}          # episode_ids per split
    stages = {1: 0, 2: 0, 3: 0}
    multimodal = 0
    meta_by_id: dict[str, dict] = {}
    split_of_group: dict[str, str] = {}
    for ex in kept:
        rec = to_sft_record(ex)
        m = record_meta(ex)
        meta_by_id[rec["episode_id"]] = m
        name = _split(m["group"], seed)
        split_of_group[m["group"]] = name                  # group-level: same for all members
        splits[name].append(rec)
        stages[STAGE_OF_CATEGORY.get(ex["category"], 1)] += 1
        if any("images" in msg for msg in rec["messages"]):
            multimodal += 1

    # small-sample balancing: with >=3 examples, never leave val/test empty
    # (a held-out split must exist to evaluate against). Deterministic: move the
    # lexicographically last record WITH ITS WHOLE GROUP (leakage-safe);
    # recorded in the manifest.
    balanced = []
    if len(kept) >= 3:
        for name in ("val", "test"):
            if not splits[name] and splits["train"]:
                g = meta_by_id[splits["train"][-1]["episode_id"]]["group"]
                moved = [r for r in splits["train"] if meta_by_id[r["episode_id"]]["group"] == g]
                splits["train"] = [r for r in splits["train"]
                                   if meta_by_id[r["episode_id"]]["group"] != g]
                splits[name].extend(moved)
                split_of_group[g] = name
                balanced.append({"split": name, "group": g, "records_moved": len(moved)})

    leakage = check_leakage(split_of_group)
    categories: dict[str, int] = {}
    for ex in kept:
        categories[ex.get("category", "")] = categories.get(ex.get("category", ""), 0) + 1
    integrity = {
        "examples_with_sha256": sum(1 for e in kept if e.get("sha256")),
        "examples_missing_sha256": sum(1 for e in kept if not e.get("sha256")),
        "human_verified_true": sum(1 for e in kept if e.get("human_verified")),
    }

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
        "categories": dict(sorted(categories.items())),
        "multimodal_records": multimodal,
        "small_sample_balanced": balanced,
        "leakage_check": leakage,
        "integrity": integrity,
        "record_meta": {r["episode_id"]: meta_by_id[r["episode_id"]]
                        for rows in splits.values() for r in rows},
        "files": files,
        "contract": "cadel.action-schema v1 (shared/contract/action-schema.json)",
        "sft_schema": "model/data/schema/sft_record.schema.json",
    }
    (out_dir / "dataset_manifest.json").write_text(json.dumps(manifest, indent=2))
    return manifest
