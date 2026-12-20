"""Automated evaluation runner (mission §12 + §13): the full loop, fail-closed.

Session authorisation is mandatory. Between every step: STOP check, device
health check (disconnect -> stop), action/duration budgets. Sensitive screens
pause for human intervention. Malformed model output is rejected. Interrupted
runs resume from the checkpoint. Unverified outcomes are never 'completed'.
"""
from __future__ import annotations

import json
import time
from pathlib import Path

from .. import safety
from .adb import AdbClient, DeviceDisconnected
from .capture import ScreenshotObserver
from .executor import ActionExecutor, UiTree
from .metrics import compute, save_report
from .model_client import MockModelClient, ServeModelClient
from .tasks import EvalTask, SUITE
from .trace import TraceRecorder, save_checkpoint, load_checkpoint
from .verify import TaskVerifier, Outcome


class StopRequested(RuntimeError):
    pass


class SafetyPause(RuntimeError):
    pass


class SessionNotAuthorised(RuntimeError):
    pass


class EvaluationRunner:
    def __init__(self, adb: AdbClient, model, run_dir: Path, model_label: str,
                 authorize_token: str | None = None, expected_token: str = "CRADEL-DEVICE-EVAL",
                 require_approval: bool = False, approver=None,
                 screenshot_retain: str = "failures", stop_flag_path: Path | None = None):
        if authorize_token != expected_token:
            raise SessionNotAuthorised("device execution requires explicit session authorisation "
                                       f"(--authorize {expected_token})")
        self.adb = adb
        self.model = model
        self.run_dir = Path(run_dir)
        self.model_label = model_label
        self.require_approval = require_approval
        self.approver = approver
        self.stop_flag = Path(stop_flag_path) if stop_flag_path else self.run_dir / "STOP"
        self.capture = ScreenshotObserver(self.run_dir / "screenshots", adb, retain=screenshot_retain)
        self.trace = TraceRecorder(self.run_dir, model_label, adb.serial or "unknown")
        self.verifier = TaskVerifier(adb)

    # -------------------------------------------------------------- guards
    def _check_stop(self) -> None:
        if self.stop_flag.exists():
            raise StopRequested("STOP requested — halting immediately")

    def _check_device(self) -> None:
        self.adb.ensure_connected()

    def _sensitive(self, nodes: list[dict]) -> bool:
        flat = " ".join(str(n.get("text", "")) for n in nodes)
        return safety.sensitive_context(flat)

    # -------------------------------------------------------------- loop
    def run_task(self, task: EvalTask) -> dict:
        self._check_stop()
        self._check_device()
        t_start = time.time()
        history: list[dict] = []
        outcome, verification = Outcome.UNABLE_TO_VERIFY, {}
        actions_used = 0
        pre_obs = self.capture.capture(0, "initial")
        pre_state = {"screen_sha": pre_obs.sha256, "nodes": [], "package": self.adb.current_package()}

        for step in range(1, int(task.max_actions) + 1):
            if time.time() - t_start > task.timeout_s:
                outcome = Outcome.TIMED_OUT
                break
            self._check_stop()
            self._check_device()
            obs = self.capture.capture(step, "pre")
            if not obs.ok:
                verification = {"verified": None, "note": f"capture failed: {obs.error}"}
                outcome = Outcome.UNABLE_TO_VERIFY
                break
            xml = self.adb.uiautomator_dump()
            screen = UiTree.parse(xml) if xml else {"nodes": [], "package": ""}
            screen["package"] = self.adb.current_package() or ""
            if self._sensitive(screen.get("nodes", [])):
                self.trace.audit.record("sensitive_screen", task_id=task.task_id, step=step)
                outcome = Outcome.BLOCKED_SAFETY
                verification = {"verified": None, "note": "unexpected sensitive screen — paused for humans"}
                break

            reply = self.model.infer(task.instruction, screen, obs.b64, history)
            exec_result = None
            if reply.error or reply.action is None:
                exec_result = {"executed": False, "status": "error",
                               "detail": f"model unavailable: {reply.error or 'no action'}"}
                validation = {"json_valid": False, "contract_valid": False}
            else:
                executor = ActionExecutor(self.adb, permitted_actions=set(task.permitted_actions),
                                          require_approval=self.require_approval, approver=self.approver)
                res = executor.process(reply.action, screen, step)
                exec_result = res.to_dict()
                validation = {"json_valid": reply.action is not None,
                              "contract_valid": reply.contract_valid or res.status in ("ok", "terminal"),
                              "detail": res.detail}
            approval = {"required": self.require_approval,
                        "granted": (self.approver is not None and self.require_approval)} if self.require_approval else None
            self.trace.step(task.task_id, step,
                            {"task": task.instruction, "screen_nodes": len(screen.get("nodes", [])),
                             "has_image": bool(obs.b64)},
                            {"raw": reply.raw, "model_version": reply.model_version, "error": reply.error},
                            reply.action, validation, approval, exec_result,
                            pre_obs.sha256, None, reply.latency_s)
            actions_used += 1
            history.append({"action": reply.action, "result": exec_result.get("status")})
            if exec_result and exec_result.get("status") == "blocked_approval":
                outcome = Outcome.BLOCKED_APPROVAL
                break
            if reply.action and reply.action.get("action") in ("done", "fail"):
                outcome = Outcome.COMPLETED if reply.action["action"] == "done" else Outcome.FAILED
                break
            if exec_result and exec_result.get("status") == "error" and "model unavailable" in exec_result["detail"]:
                outcome = Outcome.UNABLE_TO_VERIFY
                break

        # independent verification — ADB success is NOT success
        post_state = self.verifier.observe()
        post_state["screen_sha"] = self.capture.capture(99, "final").sha256
        if outcome in (Outcome.COMPLETED, Outcome.FAILED, Outcome.TIMED_OUT):
            vr = self.verifier.verify(task.verify, pre_state, post_state)
            verification = vr.to_dict()
            if outcome == Outcome.COMPLETED and vr.outcome != Outcome.COMPLETED:
                outcome = vr.outcome          # never claim success without verification
        else:
            verification = {"verified": None, "note": outcome.value}

        duration = round(time.time() - t_start, 2)
        summary = self.trace.task_done(task.task_id, outcome.value, verification,
                                       actions_used, duration,
                                       getattr(self.model, "model_label", self.model_label))
        save_checkpoint(self.run_dir, {"last_task": task.task_id, "outcome": outcome.value})
        return summary

    def run_suite(self, tasks: list[EvalTask] | None = None, limit: int | None = None,
                  resume: bool = True) -> dict:
        tasks = (tasks or SUITE)[:limit or None]
        done = set(load_checkpoint(self.run_dir).get("completed_tasks", [])) if resume else set()
        for task in tasks:
            if task.task_id in done:
                continue
            try:
                self.run_task(task)
            except StopRequested:
                self.trace.audit.record("stopped", task_id=task.task_id)
                break
            except DeviceDisconnected:
                self.trace.audit.record("device_disconnected", task_id=task.task_id)
                break
            state = load_checkpoint(self.run_dir)
            state.setdefault("completed_tasks", []).append(task.task_id)
            save_checkpoint(self.run_dir, state)

        records = self.trace.load_tasks()
        run_kind = "simulated-mock-model" if isinstance(self.model, MockModelClient) else "device-run"
        metrics = compute(records, self.trace.load_steps())
        save_report(metrics, self.run_dir, run_kind, self.model_label)
        return {"run_kind": run_kind, "tasks": len(records), "metrics": metrics}
