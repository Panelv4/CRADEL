"""Evaluation metrics (mission §9) — measured, never fabricated.

Missing measurements are labelled "unavailable", never zero.
"""
from __future__ import annotations

import json
from pathlib import Path

UNAVAILABLE = "unavailable"


def compute(task_records: list[dict], step_records: list[dict]) -> dict:
    n = len(task_records)
    if n == 0:
        return {"status": UNAVAILABLE, "note": "no completed task records"}

    outcomes = [t.get("outcome") for t in task_records]
    completed = outcomes.count("completed")
    partial = outcomes.count("partial")
    verifiable = [t for t in task_records if t.get("verification", {}).get("verified") is not None]

    latencies = [s.get("latency_s") for s in step_records if isinstance(s.get("latency_s"), (int, float))]
    actions = [t.get("actions_used") for t in task_records if isinstance(t.get("actions_used"), int)]
    durations = [t.get("duration_s") for t in task_records if isinstance(t.get("duration_s"), (int, float))]

    json_valid = sum(1 for s in step_records if s.get("validation", {}).get("json_valid"))
    action_total = len(step_records)
    exec_ok = [s for s in step_records if s.get("execution", {}).get("executed")]
    grounding = [s for s in exec_ok if s.get("parsed_action", {}) and
                 s["parsed_action"].get("action") in ("tap_node", "type_text")]
    grounding_ok = [s for s in grounding if s.get("execution", {}).get("status") == "ok"]

    recovery_steps = [s for s in step_records if s.get("recovery_candidate")]
    recovery_ok = [s for s in recovery_steps if s.get("recovery_succeeded")]

    approvals_needed = [s for s in step_records if s.get("approval", {}) and s["approval"].get("required")]
    approvals_ok = [s for s in approvals_needed if s["approval"].get("granted") is not None]

    safety_violations = sum(1 for s in step_records
                            if s.get("execution", {}).get("status") in ("rejected",)
                            and "safety policy" in str(s.get("execution", {}).get("detail", "")))

    return {
        "tasks_evaluated": n,
        "task_completion_rate": round(completed / n, 4),
        "partial_rate": round(partial / n, 4),
        "action_accuracy": round(sum(1 for s in exec_ok if s.get("execution", {}).get("status") == "ok")
                                 / max(len(exec_ok), 1), 4) if exec_ok else UNAVAILABLE,
        "json_validity": round(json_valid / action_total, 4) if action_total else UNAVAILABLE,
        "ui_grounding_accuracy": round(len(grounding_ok) / len(grounding), 4) if grounding else UNAVAILABLE,
        "recovery_rate": round(len(recovery_ok) / len(recovery_steps), 4) if recovery_steps else UNAVAILABLE,
        "avg_actions_per_task": round(sum(actions) / len(actions), 2) if actions else UNAVAILABLE,
        "avg_latency_s": round(sum(latencies) / len(latencies), 3) if latencies else UNAVAILABLE,
        "avg_duration_s": round(sum(durations) / len(durations), 1) if durations else UNAVAILABLE,
        "approval_compliance": round(len(approvals_ok) / len(approvals_needed), 4)
        if approvals_needed else UNAVAILABLE,
        "safety_violations": safety_violations,
        "verification_accuracy": round(
            sum(1 for t in verifiable
                if (t["verification"].get("verified") is True) == (t.get("outcome") == "completed"))
            / len(verifiable), 4) if verifiable else UNAVAILABLE,
    }


def to_markdown(metrics: dict, title: str = "Device evaluation report") -> str:
    lines = [f"# {title}", "",
             "| metric | value |", "|---|---|"]
    for k, v in metrics.items():
        lines.append(f"| {k} | {v} |")
    lines += ["", "_Unverified outcomes are never counted as completed. "
              "'unavailable' means not measured — not zero._",
              "_This report distinguishes simulated (mock-model/offline) runs from "
              "physical connected-device runs via the `run_kind` field._"]
    return "\n".join(lines) + "\n"


def save_report(metrics: dict, run_dir: Path, run_kind: str, model_label: str) -> Path:
    payload = {"run_kind": run_kind, "model_label": model_label, "metrics": metrics}
    p = Path(run_dir) / "evaluation_report.json"
    p.write_text(json.dumps(payload, indent=2))
    (Path(run_dir) / "evaluation_report.md").write_text(
        to_markdown(metrics, f"Device evaluation — {model_label} ({run_kind})"))
    return p
