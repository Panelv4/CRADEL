#!/usr/bin/env python3
"""Fold per-variant metrics JSONs into the CRADEL leaderboard (markdown).

Usage:
  python model/eval/compare.py \
      --variant cradel-vl=out/metrics-cradel-vl.json \
      --variant cradel-oss=out/metrics-cradel-oss.json \
      --variant cradel-ds=out/metrics-cradel-ds.json \
      --out model/out/leaderboard.md

Report these numbers together, never cherry-picked per model — the comparison
protocol lives in configs/base_models.yaml.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path

ORDER = ["json_valid", "action_exact", "params_exact", "action_param_exact", "terminal_decision", "thought_length_ok"]


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--variant", action="append", required=True, metavar="NAME=METRICS_JSON")
    ap.add_argument("--out", type=Path, required=True)
    args = ap.parse_args()

    cols = []
    for spec in args.variant:
        name, _, path = spec.partition("=")
        cols.append((name, json.loads(Path(path).read_text())))

    lines = [
        "# CRADEL model family — comparison leaderboard",
        "",
        "| metric | " + " | ".join(n for n, _ in cols) + " |",
        "|---|" + "|".join("---" for _ in cols) + "|",
    ]
    for m in ORDER:
        lines.append(f"| {m} | " + " | ".join(f"{d.get(m, '—')}" for _, d in cols) + " |")
    lines += ["", f"_n = {cols[0][1].get('n', '?')} test steps · scored by model/eval/evaluate.py_"]

    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text("\n".join(lines) + "\n")
    print("\n".join(lines))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
