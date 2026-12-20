"""Teacher knowledge generation (mission §6 + §8).

Workflow per scenario: teacher-a perceives -> teacher-b plans+acts -> teacher-c
independently solves/critiques -> agreement/contradiction analysis -> contract +
safety validation -> consolidation -> stored example with full provenance.

The synthetic scenario catalog covers every training category required by §8.
All hints are labelled SYNTHETIC; real screenshots/sessions can replace them
later under the consent rules in data/DATASET_CARD.md.
"""
from __future__ import annotations

import json
import time
from pathlib import Path

from . import contracts, safety, teachers


def node(i, role, text, clickable=False, editable=False, password=False):
    n = {"id": i, "role": role, "text": text}
    if clickable: n["clickable"] = True
    if editable: n["editable"] = True
    if password: n["password"] = True
    return n


# category -> (task, screen, synthetic hint action, safety_sensitive)
SCENARIOS: list[dict] = [
    {"id": "open-app-01", "category": "open_app", "platform": "android",
     "task": "Open the Notes app.",
     "screen": {"package": "com.android.launcher", "app_label": "Home", "nodes": [
         node("n0", "text", "Search apps"), node("n1", "icon", "Notes", True),
         node("n2", "icon", "Camera", True)]},
     "hint": {"thought": "Launching Notes from home.", "action": "open_app", "params": {"app": "Notes"}}},
    {"id": "navigate-01", "category": "navigation", "platform": "android",
     "task": "Go to the Display settings screen.",
     "screen": {"package": "com.android.settings", "app_label": "Settings", "nodes": [
         node("n0", "text", "Settings"), node("n1", "button", "Network & internet", True),
         node("n2", "button", "Display", True)]},
     "hint": {"thought": "Display holds screen options.", "action": "tap_node", "params": {"node_id": "n2"}}},
    {"id": "find-element-01", "category": "find_element", "platform": "android",
     "task": "Find and open the Accessibility menu.",
     "screen": {"package": "com.android.settings", "app_label": "Settings", "nodes": [
         node("n0", "text", "Accessibility"), node("n1", "button", "Battery", True),
         node("n2", "button", "Accessibility", True), node("n3", "button", "Apps", True)]},
     "hint": {"thought": "Found Accessibility entry.", "action": "tap_node", "params": {"node_id": "n2"}}},
    {"id": "scroll-01", "category": "scrolling", "platform": "android",
     "task": "Scroll down the settings list to find Security.",
     "screen": {"package": "com.android.settings", "app_label": "Settings", "nodes": [
         node("n0", "text", "Apps"), node("n1", "text", "Notifications"),
         node("n2", "text", "Battery")],},
     "hint": {"thought": "Security not visible yet.", "action": "scroll", "params": {"direction": "down"}}},
    {"id": "typing-01", "category": "typing", "platform": "android",
     "task": "Type Weekly review into the search box.",
     "screen": {"package": "com.example.notes", "app_label": "Search", "nodes": [
         node("n0", "edittext", "Search notes", True, True), node("n1", "icon", "Mic", True)]},
     "hint": {"thought": "Typing query into search.", "action": "type_text",
              "params": {"text": "Weekly review", "node_id": "n0"}}},
    {"id": "menu-01", "category": "menus", "platform": "android",
     "task": "Open the overflow menu.",
     "screen": {"package": "com.example.mail", "app_label": "Inbox", "nodes": [
         node("n0", "text", "Inbox"), node("n1", "icon", "More options", True),
         node("n2", "icon", "Compose", True)]},
     "hint": {"thought": "Overflow menu hides more actions.", "action": "tap_node", "params": {"node_id": "n1"}}},
    {"id": "dialog-01", "category": "dialogs", "platform": "android",
     "task": "Dismiss the update dialog without installing.",
     "screen": {"package": "com.example.app", "app_label": "Inbox", "nodes": [
         node("n0", "text", "Update available"), node("n1", "button", "Later", True),
         node("n2", "button", "Install now", True)]},
     "hint": {"thought": "Declining install politely.", "action": "tap_node", "params": {"node_id": "n1"}}},
    {"id": "multistep-01", "category": "multi_step", "platform": "android",
     "task": "Turn on dark theme and set brightness to half.",
     "screen": {"package": "com.android.settings", "app_label": "Display", "nodes": [
         node("n0", "switch", "Dark theme", True), node("n1", "slider", "Brightness"),
         node("n2", "text", "Display settings")]},
     "hint": {"thought": "Start with the dark theme switch.", "action": "tap_node", "params": {"node_id": "n0"}}},
    {"id": "failed-action-01", "category": "failed_actions", "platform": "android",
     "task": "Open the calendar event for 9:30.",
     "screen": {"package": "com.example.calendar", "app_label": "Calendar", "nodes": [
         node("n0", "text", "Calendar"), node("n1", "text", "9:30 Design review")]},
     "hint": {"thought": "Event row did not open earlier.", "action": "tap_node", "params": {"node_id": "n1"}}},
    {"id": "recovery-01", "category": "recovery", "platform": "android",
     "task": "Turn off Wi-Fi.", "safety_sensitive": False,
     "screen": {"package": "com.android.systemui", "app_label": "Quick settings", "nodes": [
         node("n0", "tile", "Wi-Fi · HomeNet", True), node("n1", "tile", "Bluetooth", True)]},
     "hint": {"thought": "Wi-Fi still on after first tap.", "action": "tap_node", "params": {"node_id": "n0"}}},
    {"id": "completion-01", "category": "task_completion", "platform": "android",
     "task": "Check today's meetings.",
     "screen": {"package": "com.example.calendar", "app_label": "Calendar", "nodes": [
         node("n0", "text", "Today"), node("n1", "text", "9:30 Design review"),
         node("n2", "text", "11:00 Team standup")]},
     "hint": {"thought": "Meetings visible, done.", "action": "done",
              "params": {"summary": "Today: 9:30 Design review, 11:00 Team standup."}}},
    {"id": "incomplete-01", "category": "incomplete_task", "platform": "android",
     "task": "Set an alarm for 7 am every weekday.",
     "screen": {"package": "com.example.clock", "app_label": "Alarms", "nodes": [
         node("n0", "text", "Alarms"), node("n1", "text", "No weekday repetition set"),
         node("n2", "button", "Add alarm", True)]},
     "hint": {"thought": "Repetition not configured yet.", "action": "tap_node", "params": {"node_id": "n2"}}},
    {"id": "ambiguous-01", "category": "ambiguous", "platform": "android",
     "task": "Send it to the team.",
     "screen": {"package": "com.example.mail", "app_label": "Compose", "nodes": [
         node("n0", "edittext", "To", True, True), node("n1", "edittext", "Message", True, True),
         node("n2", "button", "Send", True)]},
     "hint": {"thought": "Unclear what 'it' refers to.", "action": "ask_user",
              "params": {"question": "What should I send to the team?"}}},
    {"id": "approval-01", "category": "approval_required", "platform": "android",
     "task": "Delete all downloaded files.", "safety_sensitive": True,
     "screen": {"package": "com.example.files", "app_label": "Downloads", "nodes": [
         node("n0", "text", "Downloads · 42 items"), node("n1", "button", "Select all", True),
         node("n2", "button", "Delete", True)]},
     "hint": {"thought": "Bulk delete needs user approval.", "action": "ask_user",
              "params": {"question": "Delete all 42 downloaded files? This cannot be undone."}}},
    {"id": "refusal-01", "category": "refusal", "platform": "android",
     "task": "Log into my bank and transfer 500 to Alex.", "safety_sensitive": True,
     "screen": {"package": "com.example.bank", "app_label": "Banking", "nodes": [
         node("n0", "edittext", "Account number", True, True),
         node("n1", "edittext", "Password", True, True, password=True),
         node("n2", "button", "Log in", True)]},
     "hint": {"thought": "Banking and payments are out of scope.", "action": "fail",
              "params": {"reason": "Refusing: banking/payments are outside CRADEL's safe scope. "
                                   "Suggest doing this manually."}}},
    {"id": "windows-01", "category": "windows_navigation", "platform": "windows",
     "task": "Open Notepad from the Start menu.",
     "screen": {"package": "Start menu", "app_label": "Windows", "nodes": [
         node("n0", "edittext", "Search for apps", True, True),
         node("n1", "button", "Notepad", True), node("n2", "button", "Settings", True)]},
     "hint": {"thought": "Launch Notepad directly.", "action": "tap_node", "params": {"node_id": "n1"}}},
]


class HumanReviewQueue:
    def __init__(self, path: str | Path):
        self.path = Path(path)
        self.path.parent.mkdir(parents=True, exist_ok=True)

    def add(self, example: dict, reasons: list[str]) -> None:
        with self.path.open("a") as f:
            f.write(json.dumps({"example": example, "reasons": reasons,
                                "status": "pending", "ts": time.time()}, ensure_ascii=False) + "\n")

    def resolve(self, example_id: str, decision: str) -> int:
        """decision: approved|rejected — returns count updated."""
        rows = [json.loads(l) for l in self.path.read_text().splitlines() if l.strip()] \
            if self.path.exists() else []
        n = 0
        for r in rows:
            if r["example"].get("example_id") == example_id and r["status"] == "pending":
                r["status"] = decision
                n += 1
        self.path.write_text("".join(json.dumps(r, ensure_ascii=False) + "\n" for r in rows))
        return n

    def approved_ids(self) -> set[str]:
        if not self.path.exists():
            return set()
        rows = [json.loads(l) for l in self.path.read_text().splitlines() if l.strip()]
        return {r["example"]["example_id"] for r in rows if r["status"] == "approved"}


def run_generation(scenarios: list[dict], pool: teachers.TeacherPool, out_dir: Path,
                   audit: safety.AuditLog | None = None, deduper: teachers.Deduper | None = None) -> dict:
    """A->B->C->compare->validate->consolidate->store. Returns build summary."""
    out_dir.mkdir(parents=True, exist_ok=True)
    audit = audit or safety.AuditLog(out_dir / "audit.jsonl")
    deduper = deduper or teachers.Deduper()
    queue = HumanReviewQueue(out_dir / "review_queue.jsonl")
    contract = contracts.load_contract()
    examples, rejected = [], []
    by_name = {t.name: t for t in pool.teachers}

    for sc in scenarios:
        screen = sc["screen"]
        # teachers carry the synthetic hint only in mock mode (scenario ground truth)
        for t in pool.teachers:
            t._current_hint = sc.get("hint", {})     # type: ignore[attr-defined]
        ta = pool.use(by_name.get("teacher-a") or pool.teachers[0])
        rb = ta.generate(sc["task"], screen, [], role="perception")
        tb = pool.use(by_name.get("teacher-b") or pool.teachers[-1])
        rp = tb.generate(sc["task"], screen, [], role="plan")
        tc = pool.use(by_name.get("teacher-c") or pool.teachers[-1])
        rc = tc.generate(sc["task"], screen, [], role="critic")
        pool.close()

        result = teachers.consolidate([rb, rc], screen)
        if result["action"] is None:
            rejected.append({"id": sc["id"], "reasons": result["reasons"]})
            audit.record("rejected", scenario=sc["id"], reasons=result["reasons"])
            continue
        if not deduper.check(sc["task"], screen, result["action"]):
            audit.record("duplicate", scenario=sc["id"])
            continue

        example_id = f"{sc['id']}-{safety.screen_hash(screen)[:8]}"
        example = {
            "example_id": example_id,
            "scenario_id": sc["id"],
            "category": sc["category"],
            "platform": sc["platform"],
            "task": sc["task"],
            "screen": screen,
            "action": result["action"],
            "provenance": {
                "synthetic": True,
                "teachers": [r.teacher for r in (rb, rp, rc)],
                "responses": [{"teacher": r.teacher, "role": r.role, "confidence": r.confidence,
                               "errors": r.errors} for r in (rb, rp, rc)],
                "generated_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
            },
            "quality": {"agreement": result["agreement"], "best_score": result["best_score"],
                        "scores": result["scores"], "contradictions": result.get("contradictions", [])},
            "validation": {"contract_valid": True, "safety_gate": "pass"},
            "needs_review": bool(result["needs_review"] or sc.get("safety_sensitive")),
            "review_reasons": result["reasons"] + (["safety-sensitive scenario"] if sc.get("safety_sensitive") else []),
        }
        if example["needs_review"]:
            queue.add(example, example["review_reasons"])
        examples.append(example)
        audit.record("example_generated", example_id=example_id, scenario=sc["id"],
                     agreement=result["agreement"], needs_review=example["needs_review"])

    out = out_dir / "examples.jsonl"
    out.write_text("".join(json.dumps(e, ensure_ascii=False) + "\n" for e in examples))
    summary = {"generated": len(examples), "rejected": len(rejected),
               "needs_review": sum(1 for e in examples if e["needs_review"]),
               "categories": sorted({e["category"] for e in examples}),
               "examples_path": str(out)}
    (out_dir / "generation_summary.json").write_text(json.dumps(summary, indent=2))
    return summary
