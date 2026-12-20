"""Independent task verification (mission §8).

ADB success is NOT success. Each task declares expected state + success criteria;
verification re-observes the device and decides:
  completed | partial | failed | timed_out | blocked_approval | blocked_safety |
  unable_to_verify
Unverified results are NEVER classified as completed.
"""
from __future__ import annotations

from dataclasses import dataclass
from enum import Enum

from .adb import AdbClient


class Outcome(str, Enum):
    COMPLETED = "completed"
    PARTIAL = "partial"
    FAILED = "failed"
    TIMED_OUT = "timed_out"
    BLOCKED_APPROVAL = "blocked_approval"
    BLOCKED_SAFETY = "blocked_safety"
    UNABLE_TO_VERIFY = "unable_to_verify"


@dataclass
class VerificationCheck:
    kind: str          # expected_text | expected_package | node_present | screen_changed | expected_not_text
    value: str
    passed: bool
    detail: str = ""


@dataclass
class VerificationReport:
    outcome: Outcome
    checks: list[VerificationCheck]
    verified: bool

    def to_dict(self) -> dict:
        return {"outcome": self.outcome.value, "verified": self.verified,
                "checks": [{"kind": c.kind, "value": c.value, "passed": c.passed,
                            "detail": c.detail} for c in self.checks]}


class TaskVerifier:
    def __init__(self, adb: AdbClient):
        self.adb = adb

    def verify(self, criteria: list[dict], pre_state: dict, post_state: dict) -> VerificationReport:
        """criteria: declarative checks [{kind, value}]. pre/post_state carry
        package, nodes, screenshot hashes from independent re-observation."""
        checks: list[VerificationCheck] = []
        for crit in criteria:
            kind, value = crit.get("kind"), str(crit.get("value", ""))
            if kind == "expected_text":
                texts = [n.get("text", "") for n in post_state.get("nodes", [])]
                ok = any(value.lower() in t.lower() for t in texts if t)
                checks.append(VerificationCheck(kind, value, ok,
                                                "text present in post-state" if ok else "text NOT found"))
            elif kind == "expected_not_text":
                texts = [n.get("text", "") for n in post_state.get("nodes", [])]
                ok = not any(value.lower() in t.lower() for t in texts if t)
                checks.append(VerificationCheck(kind, value, ok, "absent as required" if ok else "still present"))
            elif kind == "expected_package":
                ok = post_state.get("package") == value
                checks.append(VerificationCheck(kind, value, ok,
                                                f"package={post_state.get('package')!r}"))
            elif kind == "node_present":
                ids = {n.get("id") for n in post_state.get("nodes", [])}
                texts = {n.get("text", "") for n in post_state.get("nodes", [])}
                ok = value in ids or value in texts
                checks.append(VerificationCheck(kind, value, ok, "node found" if ok else "node missing"))
            elif kind == "screen_changed":
                ok = pre_state.get("screen_sha") != post_state.get("screen_sha")
                checks.append(VerificationCheck(kind, value, ok, "screen changed" if ok else "screen identical"))
            else:
                checks.append(VerificationCheck(str(kind), value, False,
                                                f"unknown check kind {kind!r} — counts as NOT verified"))
        if not checks:
            return VerificationReport(Outcome.UNABLE_TO_VERIFY, checks, False)
        passed = [c for c in checks if c.passed]
        if all(c.passed for c in checks):
            return VerificationReport(Outcome.COMPLETED, checks, True)
        if any(c.kind == "screen_changed" and c.passed for c in checks) and passed:
            return VerificationReport(Outcome.PARTIAL, checks, False)
        return VerificationReport(Outcome.FAILED, checks, False)

    def observe(self, screen_nodes: list[dict] | None = None) -> dict:
        """Independent post-run observation (package + hierarchy + capture hash)."""
        import hashlib
        pkg = self.adb.current_package()
        xml = self.adb.uiautomator_dump()
        from .executor import UiTree
        tree = UiTree.parse(xml) if xml else {"nodes": screen_nodes or []}
        tree["package"] = pkg or tree.get("package", "")
        return tree
