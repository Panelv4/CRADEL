"""Complete execution traces (mission §10) with privacy protection.

One JSONL record per step + a per-task summary; screenshots referenced by hash
and retained per policy. PII/secrets are scrubbed from captured text before
storage; configurable retention keeps only what the study needs.
"""
from __future__ import annotations

import hashlib
import json
import time
from pathlib import Path

from .. import safety


class TraceRecorder:
    def __init__(self, run_dir: Path, model_label: str, device_serial: str,
                 redact: bool = True):
        self.run_dir = Path(run_dir)
        self.model_label = model_label
        self.device_serial = device_serial
        self.redact = redact
        self.run_dir.mkdir(parents=True, exist_ok=True)
        self.steps_path = self.run_dir / "steps.jsonl"
        self.tasks_path = self.run_dir / "tasks.jsonl"
        self.audit = safety.AuditLog(self.run_dir / "audit.jsonl")
        self.audit.record("run_started", model=model_label, device=device_serial)

    def _scrub(self, obj):
        obj, _ = safety.scrub_obj(obj) if self.redact else (obj, 0)
        return obj

    def step(self, task_id: str, step: int, request_meta: dict, model_reply: dict,
             parsed_action: dict | None, validation: dict, approval: dict | None,
             execution: dict, pre_sha: str | None, post_sha: str | None,
             latency_s: float | None) -> dict:
        record = {
            "ts": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
            "task_id": task_id, "step": step,
            "device": self.device_serial, "model": self.model_label,
            "model_request": self._scrub(request_meta),
            "model_response": self._scrub({"raw": model_reply.get("raw", "")[:2000],
                                           "model_version": model_reply.get("model_version"),
                                           "error": model_reply.get("error")}),
            "parsed_action": self._scrub(parsed_action),
            "validation": validation,
            "approval": approval,
            "execution": execution,
            "screenshots": {"pre_sha256": pre_sha, "post_sha256": post_sha},
            "latency_s": latency_s,
        }
        with self.steps_path.open("a") as f:
            f.write(json.dumps(record, ensure_ascii=False) + "\n")
        return record

    def task_done(self, task_id: str, outcome: str, verification: dict,
                  actions_used: int, duration_s: float, model_version: str) -> dict:
        summary = {
            "ts": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
            "task_id": task_id, "device": self.device_serial,
            "model_name": self.model_label, "model_version": model_version,
            "outcome": outcome, "verification": verification,
            "actions_used": actions_used, "duration_s": duration_s,
        }
        with self.tasks_path.open("a") as f:
            f.write(json.dumps(summary, ensure_ascii=False) + "\n")
        self.audit.record("task_finished", task_id=task_id, outcome=outcome)
        return summary

    def load_tasks(self) -> list[dict]:
        if not self.tasks_path.exists():
            return []
        return [json.loads(l) for l in self.tasks_path.read_text().splitlines() if l.strip()]

    def load_steps(self) -> list[dict]:
        if not self.steps_path.exists():
            return []
        return [json.loads(l) for l in self.steps_path.read_text().splitlines() if l.strip()]


def checkpoint_path(run_dir: Path) -> Path:
    return Path(run_dir) / "checkpoint.json"


def save_checkpoint(run_dir: Path, state: dict) -> None:
    p = checkpoint_path(run_dir)
    merged = {**load_checkpoint(run_dir), **state, "updated_at": time.time()}
    p.write_text(json.dumps(merged, indent=2))


def load_checkpoint(run_dir: Path) -> dict:
    p = checkpoint_path(run_dir)
    return json.loads(p.read_text()) if p.exists() else {"completed_tasks": [], "run_dir": str(run_dir)}
