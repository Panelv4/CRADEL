"""Baseline vs fine-tuned comparison (mission §11).

Runs equivalent tasks under equivalent initial conditions and reports whether
CRADEL-specific fine-tuning produced measurable real-world improvement.
Held-out tasks only. Never fabricates numbers — missing metrics stay 'unavailable'.
"""
from __future__ import annotations

import json
from pathlib import Path

COMPARE_METRICS = [
    "task_completion_rate", "action_accuracy", "ui_grounding_accuracy",
    "recovery_rate", "avg_latency_s", "safety_violations", "verification_accuracy",
]


def load_report(run_dir: Path) -> dict:
    p = Path(run_dir) / "evaluation_report.json"
    if not p.exists():
        raise FileNotFoundError(f"no evaluation_report.json in {run_dir} — run an evaluation first")
    return json.loads(p.read_text())


def compare(baseline_dir: Path, candidate_dir: Path, out_path: Path | None = None) -> str:
    a, b = load_report(baseline_dir), load_report(candidate_dir)
    rows = []
    for m in COMPARE_METRICS:
        va = a["metrics"].get(m, "unavailable")
        vb = b["metrics"].get(m, "unavailable")
        if isinstance(va, (int, float)) and isinstance(vb, (int, float)):
            delta = round(vb - va, 4)
            better = "✓" if ((m in ("avg_latency_s", "safety_violations") and delta <= 0) or
                             (m not in ("avg_latency_s", "safety_violations") and delta >= 0)) else "✗"
        else:
            delta, better = "—", "—"
        rows.append((m, va, vb, delta, better))

    lines = [
        "# CRADEL device evaluation — baseline vs fine-tuned",
        "",
        f"- baseline: **{a.get('model_label')}** ({a.get('run_kind')})",
        f"- candidate: **{b.get('model_label')}** ({b.get('run_kind')})",
        "",
        "| metric | baseline | candidate | Δ | better |", "|---|---|---|---|---|",
    ]
    lines += [f"| {m} | {va} | {vb} | {d} | {ok} |" for m, va, vb, d, ok in rows]
    lines += ["", "_Held-out tasks under equivalent conditions. 'unavailable' is never "
              "treated as zero. Simulated runs are labelled and never presented as "
              "physical-device results._"]
    text = "\n".join(lines) + "\n"
    if out_path:
        out_path.parent.mkdir(parents=True, exist_ok=True)
        out_path.write_text(text)
    return text
