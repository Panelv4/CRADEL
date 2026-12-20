#!/usr/bin/env python3
"""Score CRADEL model predictions against gold actions.

Input: a predictions JSONL — one record per step:
  {"episode_id": "...", "step_index": 0,
   "gold": {"thought": ..., "action": ..., "params": {...}},
   "pred_raw": "model output text"}        # or "pred": {...} if already parsed

Metrics (see configs/eval.yaml):
  json_valid        pred parses as exactly one JSON object with thought/action/params
  action_exact      action name == gold
  params_exact      params == gold (among records with matching action)
  action_param_exact whole object == gold (thought excluded)
  terminal_decision pred terminal-ness == gold terminal-ness (catches early "done")
  thought_length_ok thought <= 12 words (contract rule 6)

--simulate {perfect,typo,noisy} builds predictions from the gold split itself to
sanity-check the scorer before trusting real model numbers.

Usage:
  python model/eval/evaluate.py --preds eval/predictions/cradel-vl.jsonl --out out/metrics-cradel-vl.json
  python model/eval/evaluate.py --gold-from model/data/out/test.jsonl --simulate noisy --out /tmp/m.json
"""
from __future__ import annotations

import argparse
import json
import random
import sys
from pathlib import Path

TERMINAL = {"done", "fail", "ask_user"}
METRICS = ["json_valid", "action_exact", "params_exact", "action_param_exact", "terminal_decision", "thought_length_ok"]


def parse_pred(rec: dict):
    if "pred" in rec:
        return rec["pred"], True
    raw = rec.get("pred_raw", "")
    try:
        obj = json.loads(raw)
        if isinstance(obj, dict) and {"action", "params"} <= set(obj):
            return obj, True
        return None, False
    except (json.JSONDecodeError, TypeError):
        return None, False


def score_record(rec: dict) -> dict:
    gold = rec["gold"]
    pred, valid = parse_pred(rec)
    r = {m: False for m in METRICS}
    r["json_valid"] = valid
    if not valid or pred is None:
        return r
    r["action_exact"] = pred.get("action") == gold.get("action")
    r["params_exact"] = r["action_exact"] and pred.get("params") == gold.get("params")
    r["action_param_exact"] = (
        pred.get("action") == gold.get("action") and pred.get("params") == gold.get("params")
    )
    r["terminal_decision"] = (pred.get("action") in TERMINAL) == (gold.get("action") in TERMINAL)
    r["thought_length_ok"] = len(str(pred.get("thought", "")).split()) <= 12
    return r


def simulate(records: list[dict], mode: str, seed: int = 7) -> list[dict]:
    rng = random.Random(seed)
    out = []
    for rec in records:
        gold = rec["gold"]
        pred = {"thought": gold.get("thought", ""), "action": gold["action"], "params": dict(gold.get("params", {}))}
        if mode == "typo" and rng.random() < 0.3:
            pred["action"] = "tap"          # plausible wrong action
            pred["params"] = {"x": 1, "y": 1}
        elif mode == "noisy":
            if rng.random() < 0.15:
                out.append({**rec, "pred_raw": "I think I should tap the button."})
                continue
            if rng.random() < 0.35:
                pred["action"] = rng.choice(["tap_node", "scroll", "wait"])
                if pred["action"] == "tap_node":
                    pred["params"] = {"node_id": "n0"}
                elif pred["action"] == "scroll":
                    pred["params"] = {"direction": "down"}
                else:
                    pred["params"] = {"ms": 500}
        out.append({**rec, "pred": pred})
    return out


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--preds", type=Path, help="predictions JSONL to score")
    ap.add_argument("--gold-from", type=Path, help="gold SFT split (jsonl) used with --simulate")
    ap.add_argument("--simulate", choices=["perfect", "typo", "noisy"])
    ap.add_argument("--out", type=Path, required=True)
    args = ap.parse_args()

    if args.simulate and args.gold_from:
        records = []
        for line in args.gold_from.read_text().splitlines():
            if not line.strip():
                continue
            row = json.loads(line)
            records.append({"episode_id": row["episode_id"], "step_index": row["step_index"],
                            "gold": row["messages"][-1] and json.loads(row["messages"][-1]["content"])})
        records = simulate(records, args.simulate)
    elif args.preds:
        records = [json.loads(l) for l in args.preds.read_text().splitlines() if l.strip()]
    else:
        print("need --preds, or --gold-from with --simulate", file=sys.stderr)
        return 2

    totals = {m: 0 for m in METRICS}
    for rec in records:
        for m, v in score_record(rec).items():
            totals[m] += 1 if v else 0
    n = max(len(records), 1)
    metrics = {"n": len(records), **{m: round(totals[m] / n, 4) for m in METRICS}}
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(metrics, indent=2))
    print(json.dumps(metrics, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
