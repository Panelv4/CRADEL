"""Action validation + policy gate + execution (mission §6).

Order is mandatory: parse -> contract validation -> target check -> CRADEL safety
policies -> approvals -> execute. The model can never bypass the policy engine or
grant itself permissions. Unsupported actions return structured failures — never
a fake success. In-app execution remains PhoneAgent's ActionExecutor; this
harness drives the device over ADB as an evaluation driver.
"""
from __future__ import annotations

import re
import time
from dataclasses import dataclass, asdict

from .. import contracts, safety
from .adb import AdbClient, DeviceError

KEYCODES = {"back": 4, "home": 3, "recents": 187, "notifications": 83,
            "quick_settings": 213, "enter": 66, "lock": 26}


@dataclass
class ExecutionResult:
    executed: bool
    status: str            # ok | rejected | unsupported | error | terminal
    detail: str
    latency_s: float = 0.0

    def to_dict(self) -> dict:
        return asdict(self)


class ActionExecutor:
    def __init__(self, adb: AdbClient, permitted_actions: set[str] | None = None,
                 require_approval: bool = False, approver=None):
        self.adb = adb
        self.permitted = permitted_actions          # None = all contract actions permitted
        self.require_approval = require_approval
        self.approver = approver                    # callable(action)->bool (human gate)
        self.audit = []

    def process(self, action: dict | None, screen: dict, step: int) -> ExecutionResult:
        t0 = time.time()
        if action is None:
            return self._reject(step, "no parseable action in model output")
        errors = contracts.validate_action(action)
        if errors:
            return self._reject(step, "contract violation: " + "; ".join(errors))
        name = action["action"]
        if self.permitted is not None and name not in self.permitted:
            return self._reject(step, f"action {name!r} not in this task's permitted set")
        ok, reasons = safety.action_safety_gate(action, screen)
        if not ok:
            return self._reject(step, "safety policy: " + "; ".join(reasons), status="rejected")
        if self.require_approval:
            if self.approver is None or not self.approver(action):
                return ExecutionResult(False, "blocked_approval",
                                       f"approval required for {name} — not granted", time.time() - t0)
        if contracts.is_terminal(name):
            return ExecutionResult(True, "terminal", f"terminal action {name}", time.time() - t0)
        try:
            done, detail = self._execute(action, screen)
        except DeviceError as exc:
            return ExecutionResult(False, "error", f"device error: {exc}", time.time() - t0)
        return ExecutionResult(done, "ok" if done else "unsupported",
                               detail, time.time() - t0)

    def _reject(self, step: int, detail: str, status: str = "rejected") -> ExecutionResult:
        self.audit.append({"step": step, "rejected": detail})
        return ExecutionResult(False, status, detail)

    # ------------------------------------------------ ADB execution adapters
    def _resolve_node(self, node_id: str, screen: dict) -> dict | None:
        for n in screen.get("nodes", []):
            if n.get("id") == node_id:
                return n
        return None

    def _tap_bounds(self, bounds: list[int]) -> bool:
        x = (bounds[0] + bounds[2]) // 2
        y = (bounds[1] + bounds[3]) // 2
        return self.adb.input_tap(x, y)

    def _execute(self, action: dict, screen: dict) -> tuple[bool, str]:
        name, params = action["action"], action.get("params", {})
        if name == "tap_node":
            node = self._resolve_node(params.get("node_id", ""), screen)
            if node is None:
                return False, f"structured failure: node {params.get('node_id')!r} not on current screen"
            if node.get("bounds"):
                return self._tap_bounds(node["bounds"]), "tapped node bounds center"
            return False, "structured failure: node has no bounds (cannot ground tap)"
        if name == "tap":
            return self.adb.input_tap(int(params["x"]), int(params["y"])), "tapped coordinates"
        if name == "swipe":
            return self.adb.input_swipe(int(params["x1"]), int(params["y1"]),
                                        int(params["x2"]), int(params["y2"]),
                                        int(params.get("duration", 300))), "swiped"
        if name == "scroll":
            dist = 400 if params.get("direction") in ("down", "right") else -400
            if params.get("direction") in ("down", "up"):
                return self.adb.input_swipe(500, 800, 500, 800 + dist, 300), "scrolled vertically"
            return self.adb.input_swipe(700, 500, 700 + dist, 500, 300), "scrolled horizontally"
        if name == "type_text":
            return self.adb.input_text(str(params["text"])), "typed text"
        if name == "press":
            return self.adb.keyevent(KEYCODES[params["button"]]), f"pressed {params['button']}"
        if name == "open_app":
            return self.adb.start_app(str(params["app"])), f"launched {params['app']}"
        if name == "open_url":
            return self.adb.open_url(str(params["url"])), f"opened {params['url']}"
        if name == "wait":
            time.sleep(min(int(params.get("ms", 500)), 5000) / 1000.0)
            return True, "waited"
        if name == "request_screenshot":
            return True, "capture requested on next observation"
        if name == "read_file":
            return False, "structured failure: read_file unsupported in device-harness context"
        return False, f"structured failure: no adapter for {name!r}"


class UiTree:
    """Parse uiautomator XML into contract-style observation nodes (ids n0..nN)."""

    NODE_RE = re.compile(r'<node[^>]*?text="([^"]*)"[^>]*?class="([^"]*)"[^>]*?'
                         r'clickable="(true|false)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',
                         re.DOTALL)

    @classmethod
    def parse(cls, xml: str, max_nodes: int = 64) -> dict:
        nodes = []
        for i, m in enumerate(cls.NODE_RE.finditer(xml or "")):
            if i >= max_nodes:
                break
            text, klass, clickable, x1, y1, x2, y2 = m.groups()
            nodes.append({"id": f"n{i}", "role": klass.split(".")[-1].lower(), "text": text,
                          "clickable": clickable == "true",
                          "bounds": [int(x1), int(y1), int(x2), int(y2)]})
        return {"package": "", "nodes": nodes}
