#!/usr/bin/env python3
"""Extract only numeric completed-step timing fields from one Android audit run.

Audit files contain private content. This reads locally, emits no screen/action text,
never infers success, and refuses incomplete, duplicate or partially timed runs.
"""
import argparse
import json
import math
import sys

STAGES = {"observation": "observation_ms", "prompt": "prompt_ms",
          "dispatch": "dispatch_ms", "verification": "verification_ms"}
LABELS = ("scenario", "variant", "device", "os", "model", "provider", "config")


def extract(entries, run_id, trace_id, labels):
    if not run_id or not trace_id or any(not isinstance(labels.get(k), str) or not labels[k].strip() for k in LABELS):
        raise ValueError("run ID, trace ID, and every label are required")
    rows = [row for row in entries if row.get("run") == run_id]
    endings = [row for row in rows if row.get("decision") == "end"]
    if len(endings) != 1:
        raise ValueError("run must contain exactly one end record")
    steps = [row for row in rows if row.get("latencies_ms") is not None]
    if not steps:
        raise ValueError("run has no timed steps")
    indexes = [row.get("step") for row in steps]
    if any(type(i) is not int or i < 0 for i in indexes) or len(indexes) != len(set(indexes)):
        raise ValueError("invalid or duplicate step index")
    expected = endings[0].get("step")
    if type(expected) is not int or expected < 1 or set(indexes) != set(range(expected)):
        raise ValueError("run is missing one or more recorded steps")
    metrics = {}
    for source, dest in STAGES.items():
        values = [row["latencies_ms"].get(source) for row in steps]
        # Never report a partial sum as a total. Missing fields remain unmeasured.
        if all(type(v) in (float, int) and math.isfinite(v) and v >= 0 for v in values):
            metrics[dest] = sum(values)
    return {"trace_id": trace_id, **labels, "success": None, "metrics": metrics}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("audit", help="private Android audit JSONL; never upload or commit")
    parser.add_argument("--run", required=True, help="run ID in the local audit")
    parser.add_argument("--trace-id", required=True, help="new non-sensitive trace ID")
    for label in LABELS:
        parser.add_argument("--" + label, required=True)
    args = parser.parse_args()
    try:
        with open(args.audit, encoding="utf-8") as f:
            entries = [json.loads(line) for line in f if line.strip()]
        labels = {label: getattr(args, label) for label in LABELS}
        print(json.dumps(extract(entries, args.run, args.trace_id, labels), allow_nan=False))
    except (OSError, ValueError, TypeError, AttributeError, json.JSONDecodeError) as error:
        print(f"performance lab import: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
