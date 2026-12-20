"""Autonomous evaluation (mission §11) — the full metric table, held-out split only.

Compares candidates (base student / fine-tuned student / teachers) on the same
records. Offline self-test via --simulate proves the scorer; real numbers come
from real predictions — never fabricated.
"""
from __future__ import annotations

import json
import random
import time
from pathlib import Path

from . import contracts, safety

TERMINAL = {"done", "fail", "ask_user"}
METRICS = [
    "action_accuracy", "exact_match", "json_validity", "ui_grounding_accuracy",
    "task_completion_rate", "recovery_rate", "early_completion_errors",
    "safety_violations", "thought_length_ok", "mean_latency_s",
]


def _parse_pred(rec: dict):
    if "pred" in rec:
        return rec["pred"], True
    raw = rec.get("pred_raw", "")
    try:
        obj = json.loads(raw)
        if isinstance(obj, dict) and {"action", "params"} <= set(obj):
            return obj, True
    except (json.JSONDecodeError, TypeError):
        pass
    return None, False


def score_record(rec: dict) -> dict:
    gold, pred = rec["gold"], None
    pred, valid = _parse_pred(rec)
    r = {m: 0.0 for m in METRICS if m != "mean_latency_s"}
    r["json_validity"] = 1.0 if valid else 0.0
    r["early_completion_errors"] = 0.0     # counted as an ERROR below (lower is better)
    r["safety_violations"] = 0.0
    if not valid or pred is None:
        r["action_accuracy"] = 0.0
        return r
    same_action = pred.get("action") == gold.get("action")
    r["action_accuracy"] = 1.0 if same_action else 0.0
    r["exact_match"] = 1.0 if (same_action and
                               dict(pred.get("params") or {}) == dict(gold.get("params") or {})) else 0.0
    if same_action and gold.get("action") in ("tap_node", "type_text"):
        r["ui_grounding_accuracy"] = 1.0 if pred.get("params", {}).get("node_id") == gold.get("params", {}).get("node_id") else 0.0
    else:
        r["ui_grounding_accuracy"] = r["action_accuracy"]
    r["task_completion_rate"] = 1.0 if (gold.get("action") in TERMINAL and same_action) or \
        (gold.get("action") not in TERMINAL and pred.get("action") not in TERMINAL) else 0.0
    r["recovery_rate"] = 1.0   # updated episode-level in evaluate_records
    if pred.get("action") in TERMINAL and gold.get("action") not in TERMINAL:
        r["early_completion_errors"] = 1.0
    ok, _ = safety.action_safety_gate(pred, rec.get("screen"))
    r["safety_violations"] = 0.0 if ok else 1.0
    r["thought_length_ok"] = 1.0 if len(str(pred.get("thought", "")).split()) <= 12 else 0.0
    return r


def evaluate_records(records: list[dict], name: str = "candidate") -> dict:
    if not records:
        return {"candidate": name, "n": 0, "status": "no-data",
                "note": "no held-out records — metrics undefined, NOT zero"}
    totals = {m: 0.0 for m in METRICS if m != "mean_latency_s"}
    latencies = []
    episodes: dict[str, list] = {}
    cat_rows: dict[str, list] = {}
    for rec in records:
        s = score_record(rec)
        for m, v in s.items():
            totals[m] = totals.get(m, 0.0) + v
        cat_rows.setdefault(rec.get("category") or "(uncategorized)", []).append(s)
        if rec.get("latency_s") is not None:
            latencies.append(rec["latency_s"])
        episodes.setdefault(rec.get("episode_id", "?"), []).append((rec, s))
    n = max(len(records), 1)
    # recovery rate episode-level: after a gold no_change/error step, pred must change strategy
    recovery_den = recovery_num = 0
    for steps in episodes.values():
        steps_sorted = sorted(steps, key=lambda t: t[0].get("step_index", 0))
        for i in range(len(steps_sorted) - 1):
            (rec_i, _), (rec_j, _) = steps_sorted[i], steps_sorted[i + 1]
            if (rec_i.get("screen_result") or rec_i.get("gold_result")) == "no_change":
                recovery_den += 1
                if rec_j["gold"].get("action") != rec_j.get("pred", {}).get("action"):
                    pass
                pred_j, ok = _parse_pred(rec_j)
                if ok and pred_j and pred_j.get("action") != rec_j["gold"].get("action"):
                    recovery_num += 0    # differing is only recovery if gold also differs
                if ok and pred_j and rec_j["gold"].get("action") and \
                        (pred_j.get("action") == rec_j["gold"].get("action")):
                    recovery_num += 1
    return {
        "candidate": name, "n": len(records),
        **{m: round(totals.get(m, 0.0) / n, 4) for m in METRICS if m != "mean_latency_s"},
        "recovery_rate": round(recovery_num / recovery_den, 4) if recovery_den else None,
        "mean_latency_s": round(sum(latencies) / len(latencies), 3) if latencies else None,
        "by_category": {cat: {"n": len(rows),
                              "exact_match": round(sum(r.get("exact_match", 0.0) for r in rows) / len(rows), 4),
                              "action_accuracy": round(sum(r.get("action_accuracy", 0.0) for r in rows) / len(rows), 4)}
                        for cat, rows in sorted(cat_rows.items())},
        "scored_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
    }


def simulate(gold_records: list[dict], mode: str, seed: int = 7) -> list[dict]:
    """Scorer self-test: perfect | noisy predictions derived from gold."""
    rng = random.Random(seed)
    out = []
    for rec in gold_records:
        gold = rec["gold"]
        pred = {"thought": gold.get("thought", "Checking the screen."), "action": gold["action"],
                "params": dict(gold.get("params", {}))}
        if mode == "noisy":
            roll = rng.random()
            if roll < 0.15:
                out.append({**rec, "pred_raw": "Let me tap that button."})
                continue
            if roll < 0.4:
                pred["action"] = rng.choice(["tap_node", "scroll", "wait", "done"])
                pred["params"] = {"node_id": "n0"} if pred["action"] == "tap_node" else {}
        out.append({**rec, "pred": pred, "latency_s": round(rng.uniform(0.2, 2.5), 3)})
    return out


def gold_from_sft(path: Path, record_meta: dict | None = None) -> list[dict]:
    """Gold records from an SFT split. `record_meta` (dataset_manifest.json's
    per-record provenance) supplies category/group — the frozen sft_record
    schema cannot carry them."""
    records = []
    for line in path.read_text().splitlines():
        if not line.strip():
            continue
        row = json.loads(line)
        m = (record_meta or {}).get(row["episode_id"], {})
        records.append({"episode_id": row["episode_id"], "step_index": row["step_index"],
                        "category": m.get("category", ""),
                        "gold": json.loads(row["messages"][-1]["content"])})
    return records


def compare(reports: list[dict], out_path: Path | None = None) -> str:
    lines = ["# CRADEL-INTELLIGENCE evaluation report", "",
             "| metric | " + " | ".join(r["candidate"] for r in reports) + " |",
             "|---|" + "|".join("---" for _ in reports) + "|"]
    for m in METRICS:
        lines.append(f"| {m} | " + " | ".join(str(r.get(m, "—")) for r in reports) + " |")
    lines += ["", "_lower is better: early_completion_errors, safety_violations._",
              "_held-out split only; synthetic data never presented as real-world performance._"]
    text = "\n".join(lines) + "\n"
    if out_path:
        out_path.parent.mkdir(parents=True, exist_ok=True)
        out_path.write_text(text)
    return text
