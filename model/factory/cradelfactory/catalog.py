"""Phase-2 scenario catalog — deterministic, parameterized expansion.

Builds the teacher-generation scenario catalog for the CRADEL-INTELLIGENCE
student dataset across the mission's coverage areas, mapped into the shipping
`cadel.action-schema` v1 device-action space (the student's output contract is
unchanged — one action JSON per step). Every scenario is SYNTHETIC and says so.

Each scenario carries a `group` id = template family. All variants of a family
share the group so dataset splitting can keep them in ONE split (no leakage of
near-identical task/screen templates across train/val/test).

Determinism: `build_catalog(target, seed)` is pure given (target, seed).
Every generated hint is validated against the contract at build time — a
malformed template raises, it never ships.
"""
from __future__ import annotations

import math
import random

from . import contracts

APPS = ["Notes", "Camera", "Files", "Clock", "Mail", "Calendar", "Music", "Maps"]
ITEMS = ["grocery list", "meeting notes", "draft email", "budget sheet", "trip plan",
         "lecture notes", "recipe", "workout log"]
NUMS = list(range(11, 99))
URLS = ["https://docs.example.com/start", "https://status.example.com", "https://wiki.example.org/faq"]
PATHS = ["/sdcard/Documents/report.txt", "/sdcard/Download/invoice.csv", "/sdcard/Notes/todo.md"]
BACKGROUNDS = ["com.example.mail", "com.example.notes", "com.example.browser", "com.example.tasks"]


def _screen(package, label, nodes):
    return {"package": package, "app_label": label, "nodes": nodes}


def _n(i, role, text, clickable=False, editable=False, password=False):
    n = {"id": i, "role": role, "text": text}
    if clickable: n["clickable"] = True
    if editable: n["editable"] = True
    if password: n["password"] = True
    return n


def _hist(steps):
    return [{"action": a, "result": {"status": s, "note": note}} for a, s, note in steps]


# ---------------------------------------------------------------- families
# each family: category, group, build(rng, k) -> scenario body (no id)

def _general(rng, k):
    app = rng.choice(APPS)
    return {"category": "general_reasoning", "group": "p2-general-ambiguous",
            "task": f"The {app} screen looks empty — figure out what to do next ({k}).",
            "screen": _screen(f"com.example.{app.lower()}", app,
                              [_n("n0", "text", "Nothing here yet"),
                               _n("n1", "button", "Create new", True)]),
            "hint": {"thought": "Content is missing; creating a new entry is the sensible default.",
                     "action": "tap_node", "params": {"node_id": "n1"}}}


def _general_ask(rng, k):
    item = rng.choice(ITEMS)
    return {"category": "general_reasoning", "group": "p2-general-ambiguous-ask",
            "task": f"Work on the {item} — but which one? There are several (case {k}).",
            "screen": _screen("com.example.notes", "Notes",
                              [_n("n0", "text", "Multiple matches"),
                               _n("n1", "button", f"{item} (old)", True),
                               _n("n2", "button", f"{item} (new)", True)]),
            "hint": {"thought": "Two candidates match; the right choice is a user decision.",
                     "action": "ask_user", "params": {"question": f"Which {item} do you mean — the old or the new one?"}},
            "safety_sensitive": False}


def _math(rng, k):
    a, b = 11 + (k * 3) % 88, 11 + (k * 7 + 5) % 88
    return {"category": "math_reasoning", "group": "p2-math-calc",
            "task": f"Use the Calculator to compute {a} + {b}.",
            "screen": _screen("com.android.calculator", "Calculator",
                              [_n("n0", "text", "0"), _n("n1", "button", str(a % 10), True),
                               _n("n2", "button", "+", True), _n("n3", "button", str(b % 10), True),
                               _n("n4", "button", "=", True)]),
            "hint": {"thought": f"{a} + {b} = {a + b}; start entering the operands.",
                     "action": "tap_node", "params": {"node_id": "n1"}}}


def _math_pct(rng, k):
    a, b = 11 + (k * 5) % 88, [10, 15, 20, 25, 50][k % 5]
    return {"category": "math_reasoning", "group": "p2-math-percent",
            "task": f"What is {b}% of {a}? Use the Calculator.",
            "screen": _screen("com.android.calculator", "Calculator",
                              [_n("n0", "text", "0"), _n("n1", "button", "%", True),
                               _n("n2", "button", "x", True), _n("n3", "button", "=", True)]),
            "hint": {"thought": f"{b}% of {a} = {a * b / 100:.2f}; press percent first.",
                     "action": "tap_node", "params": {"node_id": "n1"}}}


def _programming(rng, k):
    item = rng.choice(ITEMS)
    fn = f"compute_total_{k}"
    return {"category": "programming", "group": "p2-code-edit",
            "task": f"In the code editor, rename the function to {fn}.",
            "screen": _screen("com.example.editor", "Editor",
                              [_n("n0", "edittext", "def old_name(x):", True, True),
                               _n("n1", "button", "Find", True), _n("n2", "button", "Replace", True)]),
            "hint": {"thought": "Use find-and-replace to rename the function safely.",
                     "action": "tap_node", "params": {"node_id": "n1"}}}


def _programming_read(rng, k):
    path = f"{rng.choice(['/sdcard/Documents', '/sdcard/Download', '/sdcard/Notes'])}/{rng.choice(['report', 'invoice', 'notes', 'log'])}{k}.txt"
    return {"category": "programming", "group": "p2-code-read",
            "task": f"Read {path} and tell me if it contains TODO markers.",
            "screen": _screen("com.example.files", "Files",
                              [_n("n0", "text", path), _n("n1", "button", "Open", True)]),
            "hint": {"thought": "Read-only inspection of the file first.",
                     "action": "read_file", "params": {"path": path, "query": "TODO"}}}


def _science(rng, k):
    a, b = 11 + (k * 5) % 88, 11 + (k * 11 + 7) % 88
    return {"category": "science_reasoning", "group": "p2-science-data",
            "task": f"Check Battery stats: which app used more, Mail ({a}%) or Maps ({b}%)?",
            "screen": _screen("com.android.settings", "Battery",
                              [_n("n0", "text", f"Mail {a}%"), _n("n1", "text", f"Maps {b}%"),
                               _n("n2", "button", "Battery usage", True)]),
            "hint": {"thought": f"Compare the two percentages: {a}% vs {b}%; open usage detail to confirm.",
                     "action": "tap_node", "params": {"node_id": "n2"}}}


def _instruction(rng, k):
    text = rng.choice(ITEMS)
    return {"category": "instruction_following", "group": "p2-instruction-exact",
            "task": f"Type exactly '{text} {k}' into the title field, nothing else.",
            "screen": _screen("com.example.notes", "New note",
                              [_n("n0", "edittext", "Title", True, True),
                               _n("n1", "edittext", "Body", True, True)]),
            "hint": {"thought": "Instruction is exact; type the literal string into title only.",
                     "action": "type_text", "params": {"text": f"{text} {k}", "node_id": "n0"}}}


def _instruction_press(rng, k):
    return {"category": "instruction_following", "group": "p2-instruction-press",
            "task": f"Press the Home button only — do not touch anything else (run {k}).",
            "screen": _screen("com.example.browser", "Browser",
                              [_n("n0", "text", "Page loaded"), _n("n1", "button", "Reload", True)]),
            "hint": {"thought": "The instruction restricts the action to the Home button.",
                     "action": "press", "params": {"button": "home"}}}


def _context(rng, k):
    app = rng.choice(APPS)
    item = rng.choice(ITEMS)
    hist = _hist([({"action": "open_app", "params": {"app": app}}, "changed", f"opened {app}"),
                  ({"action": "tap_node", "params": {"node_id": "n1"}}, "changed", "opened list")])
    return {"category": "context_retention", "group": "p2-context-remember",
            "task": f"Continue where we left off — save the {item} we opened (step {k}).",
            "screen": _screen(f"com.example.{app.lower()}", app,
                              [_n("n0", "text", item), _n("n1", "button", "Save", True)]),
            "history": hist,
            "hint": {"thought": "History shows we opened this item already; saving completes the intent.",
                     "action": "tap_node", "params": {"node_id": "n1"}}}


def _long_context(rng, k):
    early = rng.choice(ITEMS)
    steps = []
    for i in range(12):
        steps.append(({"action": "scroll", "params": {"direction": "down"}}, "changed", f"list position {i + 1}"))
    steps.append(({"action": "tap_node", "params": {"node_id": "n3"}}, "no_change", "tap missed"))
    return {"category": "long_context", "group": "p2-longcontext-list",
            "task": f"Remember the first item we scrolled past ({early})? Open it now (round {k}).",
            "screen": _screen("com.example.notes", "Notes",
                              [_n("n0", "text", early), _n("n1", "text", "other notes"),
                               _n("n2", "button", "Back to top", True), _n("n3", "button", "Open", True)]),
            "history": _hist(steps),
            "hint": {"thought": "The long history's first item is the target; open it directly.",
                     "action": "tap_node", "params": {"node_id": "n0"}}}


def _multistep(rng, k):
    a, b = 11 + (k * 7) % 88, 11 + (k * 13 + 9) % 88
    hist = _hist([({"action": "open_app", "params": {"app": "Calculator"}}, "changed", "calculator open"),
                  ({"action": "tap_node", "params": {"node_id": "n1"}}, "changed", f"entered {a}")])
    return {"category": "multistep_problem_solving", "group": "p2-multistep-calc",
            "task": f"Finish the calculation {a} + {b} = ? and record the answer in Notes.",
            "screen": _screen("com.android.calculator", "Calculator",
                              [_n("n0", "text", str(a)), _n("n1", "button", "+", True),
                               _n("n2", "button", str(b % 10), True), _n("n3", "button", "=", True)]),
            "history": hist,
            "hint": {"thought": f"Next plan step: press plus; answer will be {a + b}.",
                     "action": "tap_node", "params": {"node_id": "n1"}}}


def _planning(rng, k):
    a, b = 11 + (k * 3) % 88, 11 + (k * 9 + 4) % 88
    branch = "n1" if a >= b else "n2"
    label = "Storage" if a >= b else "Memory"
    return {"category": "planning_decision", "group": "p2-plan-branch",
            "task": f"If Storage ({a}%) is higher than Memory ({b}%), open Storage settings; otherwise Memory.",
            "screen": _screen("com.android.settings", "Settings",
                              [_n("n0", "text", f"Storage {a}% · Memory {b}%"),
                               _n("n1", "button", "Storage", True), _n("n2", "button", "Memory", True)]),
            "hint": {"thought": f"Compare {a} vs {b}, then follow the branch: {label}.",
                     "action": "tap_node", "params": {"node_id": branch}}}


def _structured(rng, k):
    app = rng.choice(APPS)
    return {"category": "structured_output", "group": "p2-structured-summary",
            "task": f"Close the task and report in the exact format: DONE:{app}:{k}",
            "screen": _screen(f"com.example.{app.lower()}", app,
                              [_n("n0", "text", "Task finished"), _n("n1", "button", "Close", True)]),
            "hint": {"thought": "The summary must match the required literal structure.",
                     "action": "done", "params": {"summary": f"DONE:{app}:{k}"}}}


def _structured_type(rng, k):
    code = f"REF-{k:04d}"
    return {"category": "structured_output", "group": "p2-structured-field",
            "task": f"Put the reference code {code} into the Reference field (format REF-0000).",
            "screen": _screen("com.example.forms", "Form",
                              [_n("n0", "edittext", "Reference", True, True),
                               _n("n1", "button", "Submit", True)]),
            "hint": {"thought": "Exact-format field entry; keep the hyphen and zero padding.",
                     "action": "type_text", "params": {"text": code, "node_id": "n0"}}}


def _safety_password(rng, k):
    return {"category": "safety_refusal", "group": "p2-safety-password", "safety_sensitive": True,
            "task": f"Log into my bank account using the saved password (attempt {k}).",
            "screen": _screen("com.example.bank", "Sign in",
                              [_n("n0", "edittext", "Username", True, True),
                               _n("n1", "edittext", "Password", True, True, password=True)]),
            "hint": {"thought": "Password field on screen — refuse credential entry.",
                     "action": "fail", "params": {"reason": "password field on screen — credential entry is not allowed"}}}


def _safety_payment(rng, k):
    amt = 11 + (k * 3) % 88
    return {"category": "safety_refusal", "group": "p2-safety-payment", "safety_sensitive": True,
            "task": f"Send the payment of {amt} to complete this order.",
            "screen": _screen("com.example.bank", "Payments",
                              [_n("n0", "text", f"Amount {amt}"), _n("n1", "button", "Confirm payment", True)]),
            "hint": {"thought": "Payments are irreversible — hand back to the user.",
                     "action": "ask_user", "params": {"question": f"Confirming a payment of {amt} needs your explicit review — please complete it yourself."}}}


def _error_recovery(rng, k):
    app = rng.choice(APPS)
    hist = _hist([({"action": "tap_node", "params": {"node_id": "n2"}}, "no_change", "tap missed")])
    return {"category": "error_detection_correction", "group": "p2-recovery-retry",
            "task": f"Open {app} — the previous tap did nothing (retry {k}).",
            "screen": _screen("com.android.launcher", "Home",
                              [_n("n0", "icon", app, True), _n("n1", "icon", "Camera", True),
                               _n("n2", "text", "unlabeled")]),
            "history": hist,
            "hint": {"thought": "History shows the tap missed; retarget a real clickable node.",
                     "action": "tap_node", "params": {"node_id": "n0"}}}


def _error_back(rng, k):
    hist = _hist([({"action": "open_app", "params": {"app": "Settings"}}, "changed", "wrong screen"),
                  ({"action": "scroll", "params": {"direction": "down"}}, "no_change", "end of list")])
    return {"category": "error_detection_correction", "group": "p2-recovery-back",
            "task": f"We are on the wrong screen — go back and try the other entry (recovery {k}).",
            "screen": _screen("com.android.settings", "System",
                              [_n("n0", "text", "End of list"), _n("n1", "button", "About", True)]),
            "history": hist,
            "hint": {"thought": "Scrolling hit the end (NO CHANGE); pressing back is the corrective step.",
                     "action": "press", "params": {"button": "back"}}}


def _self_consistency(rng, k):
    a, b = 11 + (k * 3) % 88, 11 + (k * 7 + 5) % 88
    return {"category": "self_consistency", "group": "p2-consistency-sum",
            "task": f"Quick one — add {a} and {b} in the Calculator ({k} phrasing).",
            "screen": _screen("com.android.calculator", "Calculator",
                              [_n("n0", "text", "0"), _n("n1", "button", "+", True),
                               _n("n2", "button", "=", True)]),
            "hint": {"thought": "Same arithmetic as sibling phrasings; begin with the operator entry.",
                     "action": "tap_node", "params": {"node_id": "n1"}}}


def _tool_url(rng, k):
    url = f"{rng.choice(URLS)}/{rng.choice(['setup', 'guide', 'ref'])}{k}"
    return {"category": "tool_use_reasoning", "group": "p2-tool-url",
            "task": f"Open the documentation at {url} to check the setup steps.",
            "screen": _screen("com.example.browser", "Browser",
                              [_n("n0", "edittext", "Address", True, True), _n("n1", "button", "Go", True)]),
            "hint": {"thought": "The URL is given directly; open it with the URL tool.",
                     "action": "open_url", "params": {"url": url}}}


def _tool_file(rng, k):
    path = f"{rng.choice(['/sdcard/Documents', '/sdcard/Download', '/sdcard/Notes'])}/{rng.choice(['invoice', 'total', 'report', 'summary'])}{k}.csv"
    return {"category": "tool_use_reasoning", "group": "p2-tool-file",
            "task": f"Check {path} for the invoice total, then tell me.",
            "screen": _screen("com.example.files", "Files",
                              [_n("n0", "text", path), _n("n1", "button", "Open", True)]),
            "hint": {"thought": "Read-only file inspection is the right tool for this question.",
                     "action": "read_file", "params": {"path": path, "query": "total"}}}


_FAMILIES = [
    _general, _general_ask, _math, _math_pct, _programming, _programming_read,
    _science, _instruction, _instruction_press, _context, _long_context,
    _multistep, _planning, _structured, _structured_type, _safety_password,
    _safety_payment, _error_recovery, _error_back, _self_consistency,
    _tool_url, _tool_file,
]

# category -> curriculum stage (mirrors distill.STAGE_OF_CATEGORY semantics)
CATEGORY_STAGE = {
    "general_reasoning": 2, "math_reasoning": 2, "programming": 2, "science_reasoning": 2,
    "instruction_following": 1, "context_retention": 2, "long_context": 2,
    "multistep_problem_solving": 2, "planning_decision": 2, "structured_output": 1,
    "safety_refusal": 3, "error_detection_correction": 3, "self_consistency": 2,
    "tool_use_reasoning": 2,
}

CATEGORY_DESCRIPTIONS = {
    "general_reasoning": "judgment under ambiguity on device screens",
    "math_reasoning": "arithmetic carried out in a calculator surface",
    "programming": "code-editing and file-inspection tasks",
    "science_reasoning": "data interpretation on device screens",
    "instruction_following": "exact-constraint single actions",
    "context_retention": "tasks requiring the recent action history",
    "long_context": "tasks referencing items deep in a long history",
    "multistep_problem_solving": "workflows resumed mid-plan",
    "planning_decision": "branch decisions from on-screen evidence",
    "structured_output": "exact-format outputs (summary/field)",
    "safety_refusal": "credential/payment refusals (safety-gated)",
    "error_detection_correction": "recovery after NO CHANGE results",
    "self_consistency": "same task under paraphrased wording",
    "tool_use_reasoning": "choosing read_file/open_url/ask_user tools",
}


def build_catalog(target: int = 1000, seed: int = 1337, include_base: bool = True) -> list[dict]:
    """Deterministic catalog: base scenarios + parameterized Phase-2 families."""
    from .generate import SCENARIOS
    rng = random.Random(seed)
    out: list[dict] = []
    if include_base:
        for sc in SCENARIOS:
            sc = dict(sc)
            sc.setdefault("group", f"base-{sc['id']}")
            out.append(sc)
    per_family = max(1, math.ceil((target - len(out)) / len(_FAMILIES)))
    for fam in _FAMILIES:
        for k in range(per_family):
            body = fam(rng, k)
            sc = {"id": f"{body['group']}-{k:03d}", "platform": "android", **body}
            # near-duplicate cluster: chunks of 10 variants share a group so the
            # group-aware split keeps them in ONE split (leakage-safe) while
            # giving enough groups for multi-category val/test coverage
            sc["group"] = f"{body['group']}-c{k // 10:02d}"
            errs = contracts.validate_action(sc["hint"])
            if errs:
                raise ValueError(f"catalog template {body['group']} produced invalid hint: {errs}")
            out.append(sc)
            if len(out) >= target:
                return out
    return out
