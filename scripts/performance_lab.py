#!/usr/bin/env python3
"""Summarize explicit, sanitized per-run measurements; never infer success from UI change.

Input is JSON Lines: one completed run per line. See benchmarks/performance_lab/README.md.
No screen content, model output, credentials, or action payloads belong in the input.
"""
import argparse
from collections import defaultdict
import json
import math
import statistics
import sys

METRICS = {
    "command_to_first_action_ms": "ms", "observation_ms": "ms",
    "ui_processing_ms": "ms", "prompt_ms": "ms", "ttft_ms": "ms",
    "model_ms": "ms", "dispatch_ms": "ms", "settling_ms": "ms",
    "verification_ms": "ms", "task_ms": "ms", "retries": "count",
    "model_calls": "count", "prompt_tokens": "tokens", "completion_tokens": "tokens",
    "cpu_percent": "%", "memory_mb": "MB", "battery_mah": "mAh",
    "temperature_c": "C",
}
GROUP_FIELDS = ("scenario", "variant", "device", "os", "model", "provider", "config")


def stats(values):
    values = sorted(values)
    if not values:
        return None
    def percentile(p):
        return values[math.ceil(p * len(values)) - 1]
    return {"n": len(values), "mean": statistics.fmean(values),
            "p50": percentile(.50), "p95": percentile(.95), "p99": percentile(.99)}


def summarize(records):
    groups = defaultdict(list)
    ids = set()
    for row in records:
        if not isinstance(row, dict):
            raise ValueError("each line must be a JSON object")
        trace = row.get("trace_id")
        if not isinstance(trace, str) or not trace.strip() or trace in ids:
            raise ValueError("trace_id must be unique and nonempty")
        ids.add(trace)
        if any(not isinstance(row.get(k), str) or not row[k].strip() for k in GROUP_FIELDS):
            raise ValueError("all grouping labels must be nonempty strings")
        if row.get("success") is not None and type(row["success"]) is not bool:
            raise ValueError("success must be true, false, or null")
        metrics = row.get("metrics", {})
        if not isinstance(metrics, dict):
            raise ValueError("metrics must be an object")
        for name, value in metrics.items():
            if name not in METRICS:
                raise ValueError(f"unknown metric: {name}")
            if type(value) not in (float, int) or not math.isfinite(value) or value < 0:
                raise ValueError(f"invalid value for {name}")
        groups[tuple(row[k] for k in GROUP_FIELDS)].append(row)
    result = []
    for key, rows in sorted(groups.items()):
        evaluated = [r["success"] for r in rows if r.get("success") is not None]
        result.append({"labels": dict(zip(GROUP_FIELDS, key)), "runs": len(rows),
                       "success": {"evaluated": len(evaluated), "passed": sum(evaluated),
                                   "rate": sum(evaluated) / len(evaluated) if evaluated else None},
                       "metrics": {name: {"unit": unit, "stats": stats([
                           r["metrics"][name] for r in rows if name in r.get("metrics", {})
                       ])} for name, unit in METRICS.items()}})
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", help="sanitized JSONL run records")
    args = parser.parse_args()
    try:
        with open(args.input, encoding="utf-8") as file:
            records = [json.loads(line) for line in file if line.strip()]
        print(json.dumps({"method": "nearest-rank; missing metrics unmeasured", "groups": summarize(records)}, indent=2, allow_nan=False))
    except (OSError, ValueError, KeyError, json.JSONDecodeError) as error:
        print(f"performance lab: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
