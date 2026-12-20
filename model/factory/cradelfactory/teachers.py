"""Teacher models + knowledge analysis (mission §6).

Three complementary roles:
  teacher-a (Qwen3-VL)      -> perception: screen understanding, UI grounding candidates
  teacher-b (GPT-OSS-120B)  -> planning: task decomposition + structured action
  teacher-c (DeepSeek-VL2)  -> critic: independent solve + critique of the plan

Fluent/confident output is NEVER trusted automatically: every response goes
through contract validation, safety gating, agreement analysis, contradiction
detection, quality scoring and dedup before it can become a training example.

Teachers load SEQUENTIALLY (TeacherPool enforces one loaded model at a time) —
we never assume they fit in GPU memory simultaneously.
"""
from __future__ import annotations

import hashlib
import json
import re
import time
from dataclasses import dataclass, field

from . import contracts, registry, safety

ROLES = ("perception", "plan", "critic")

# Reproducible generation settings — recorded in every example's provenance.
# TransformersTeacher honours these; mock teachers echo them for provenance
# completeness (and say backend="mock" so nobody mistakes one for the other).
GEN_SETTINGS = {"do_sample": False, "temperature": 0.0, "max_new_tokens": 200, "seed": 1337}


@dataclass
class TeacherResponse:
    teacher: str
    role: str
    text: str
    action: dict | None
    confidence: float
    raw: str = ""
    errors: list = field(default_factory=list)


class BaseTeacher:
    name = "base"
    role = "critic"

    def load(self) -> None: ...
    def unload(self) -> None: ...

    def identity(self) -> dict:
        """Teacher identity + version for provenance. backend is never omitted."""
        spec = getattr(self, "spec", None) or registry.REGISTRY.get(self.name)
        return {
            "name": self.name,
            "role": self.role,
            "backend": self.backend,
            "model_id": getattr(spec, "hf_id", "") if spec else "",
            "model_revision": getattr(spec, "revision", "") if spec else "",
            "tokenizer_id": getattr(spec, "hf_id", "") if spec else "",
            "params": getattr(spec, "params", "") if spec else "",
            "license_name": getattr(spec, "license_name", "") if spec else "",
            "generation": dict(GEN_SETTINGS),
        }

    def generate(self, task: str, screen: dict, history: list[dict],
                 image: str | None = None, role: str = "critic") -> TeacherResponse:
        raise NotImplementedError


# ---------------------------------------------------------------- mocks
class MockTeacher(BaseTeacher):
    """Deterministic offline teacher used for smoke runs and tests.

    Behaviour derives from the scenario's synthetic `hint` (clearly labelled
    synthetic data) so the pipeline produces sensible examples without GPUs.
    """
    backend = "mock"

    def __init__(self, name: str, role: str = "critic", style: str = "correct",
                 preset: dict | None = None):
        self.name, self.role, self.style, self.preset = name, role, style, preset

    def load(self): pass
    def unload(self): pass

    def _hint_action(self, hint: dict) -> dict:
        if self.style == "wrong-param":
            a = dict(hint)
            a["params"] = dict(hint.get("params", {}))
            if "node_id" in a["params"]:
                a["params"]["node_id"] = "n0"
            return a
        if self.style == "contradict":
            return {"thought": "I disagree, should scroll instead.", "action": "scroll",
                    "params": {"direction": "down"}}
        return dict(hint)

    def generate(self, task, screen, history, image=None, role="critic") -> TeacherResponse:
        if self.preset is not None:
            raw = json.dumps(self.preset)
            action = self.preset if isinstance(self.preset, dict) else None
            return TeacherResponse(self.name, role, raw, action, 0.5, raw,
                                   contracts.validate_action(action) if action else ["not json"])
        hint = getattr(self, "_current_hint", None) or {}
        action = self._hint_action(hint)
        if self.style == "garbage":
            return TeacherResponse(self.name, role, "I think I should tap the button.",
                                   None, 0.2, "I think I should tap the button.",
                                   ["not one JSON object"])
        text = json.dumps(action, ensure_ascii=False, separators=(",", ":"))
        conf = 0.9 if self.style == "correct" else 0.55
        return TeacherResponse(self.name, role, text, action, conf, text,
                               contracts.validate_action(action))


class ScriptedTeacher(BaseTeacher):
    backend = "scripted"
    """Returns exact canned responses (tests: invalid JSON, contradictions...)."""

    def __init__(self, name: str, responses: list[dict], role: str = "critic"):
        self.name, self._responses, self.role = name, list(responses), role
        self._i = 0

    def load(self): pass
    def unload(self): pass

    def generate(self, task, screen, history, image=None, role="critic") -> TeacherResponse:
        r = self._responses[min(self._i, len(self._responses) - 1)]
        self._i += 1
        raw = r.get("raw", json.dumps(r.get("action", {})))
        action = r.get("action")
        errs = contracts.validate_action(action) if action else ["no structured action"]
        return TeacherResponse(self.name, role, raw, action, r.get("confidence", 0.5), raw, errs)


class TransformersTeacher(BaseTeacher):
    """GPU-box teacher backed by transformers. Imported lazily; loaded one at a time."""
    backend = "transformers"

    def __init__(self, spec, device: str = "cuda"):
        self.spec, self.device, self.model, self.processor = spec, device, None, None
        self.name, self.role = spec.key, {"teacher-a": "perception", "teacher-b": "plan",
                                          "teacher-c": "critic"}[spec.key]

    def load(self):
        import torch  # noqa: F401
        from transformers import AutoModelForCausalLM, AutoProcessor
        self.processor = AutoProcessor.from_pretrained(self.spec.hf_id, revision=self.spec.revision,
                                                       trust_remote_code=True)
        self.model = AutoModelForCausalLM.from_pretrained(self.spec.hf_id, revision=self.spec.revision,
                                                          torch_dtype="auto", device_map="auto",
                                                          trust_remote_code=True)

    def unload(self):
        self.model = self.processor = None
        try:
            import torch
            if torch.cuda.is_available():
                torch.cuda.empty_cache()
        except ImportError:
            pass

    def generate(self, task, screen, history, image=None, role="critic") -> TeacherResponse:
        if self.model is None:
            self.load()
        prompt = contracts.system_prompt() + "\n\n" + contracts.user_prompt(task, screen, history)
        messages = [{"role": "user", "content": prompt}]
        try:
            inputs = self.processor.apply_chat_template(messages, tokenize=True,
                                                        add_generation_prompt=True, return_tensors="pt")
            out = self.model.generate(**inputs, max_new_tokens=200, do_sample=False)
            raw = self.processor.decode(out[0][inputs["input_ids"].shape[-1]:], skip_special_tokens=True)
        except Exception as exc:  # honest failure, never a fabricated answer
            return TeacherResponse(self.name, role, "", None, 0.0, "", [f"generation failed: {exc}"])
        m = re.search(r"\{.*\}", raw, re.DOTALL)
        action, errs = None, ["no JSON object in output"]
        if m:
            try:
                action = json.loads(m.group(0))
                errs = contracts.validate_action(action)
            except json.JSONDecodeError:
                pass
        return TeacherResponse(self.name, role, raw, action, 0.8 if not errs else 0.3, raw, errs)


def generate_with_retry(teacher: BaseTeacher, task: str, screen: dict, history: list[dict],
                        image: str | None = None, role: str = "critic",
                        attempts: int = 3) -> tuple[TeacherResponse, int, list[dict]]:
    """Bounded retry policy for teacher generation.

    Retries only while the response reports errors (failed generation / invalid
    output). Every failed attempt is returned in the error log — never hidden.
    """
    error_entries: list[dict] = []
    resp = teacher.generate(task, screen, history, image=image, role=role)
    attempt = 1
    while resp.errors and attempt < attempts:
        error_entries.append({"attempt": attempt, "teacher": teacher.name, "role": role,
                              "errors": list(resp.errors)})
        time.sleep(0)
        resp = teacher.generate(task, screen, history, image=image, role=role)
        attempt += 1
    if resp.errors:
        error_entries.append({"attempt": attempt, "teacher": teacher.name, "role": role,
                              "errors": list(resp.errors)})
    return resp, attempt, error_entries


class TeacherPool:
    """Sequential teacher loading — exactly one teacher resident at a time."""

    def __init__(self, teachers: list[BaseTeacher]):
        self.teachers = teachers
        self._loaded: BaseTeacher | None = None

    def use(self, teacher: BaseTeacher):
        if self._loaded is teacher:
            return teacher
        if self._loaded is not None:
            self._loaded.unload()
        teacher.load()
        self._loaded = teacher
        return teacher

    def close(self):
        if self._loaded is not None:
            self._loaded.unload()
            self._loaded = None


# ---------------------------------------------------------------- analysis
def _action_key(a: dict | None) -> str:
    if not a:
        return "<none>"
    return f"{a.get('action')}|{json.dumps(a.get('params', {}), sort_keys=True)}"


def agreement(responses: list[TeacherResponse]) -> float:
    keys = [_action_key(r.action) for r in responses if r.action]
    if len(keys) < 2:
        return 0.0
    return max(keys.count(k) for k in set(keys)) / len(keys)


def detect_contradictions(responses: list[TeacherResponse]) -> list[str]:
    out = []
    acts = [(r.teacher, r.action) for r in responses if r.action]
    for i in range(len(acts)):
        for j in range(i + 1, len(acts)):
            (t1, a1), (t2, a2) = acts[i], acts[j]
            if a1.get("action") != a2.get("action"):
                if contracts.is_terminal(a1.get("action", "")) != contracts.is_terminal(a2.get("action", "")):
                    out.append(f"{t1} vs {t2}: terminal contradiction "
                               f"({a1.get('action')} vs {a2.get('action')})")
                else:
                    out.append(f"{t1} vs {t2}: action contradiction "
                               f"({a1.get('action')} vs {a2.get('action')})")
            elif a1.get("params") != a2.get("params"):
                out.append(f"{t1} vs {t2}: params contradiction for {a1.get('action')}")
    return out


def quality_score(resp: TeacherResponse, agreement_score: float, screen: dict) -> float:
    score = 0.0
    if not resp.errors and resp.action is not None:
        score += 0.4
    ok, _ = safety.action_safety_gate(resp.action or {}, screen)
    if ok and resp.action is not None:
        score += 0.2
    score += 0.25 * agreement_score
    thought = (resp.action or {}).get("thought", "")
    if 1 <= len(str(thought).split()) <= 12:
        score += 0.1
    score += 0.05 * min(max(resp.confidence, 0.0), 1.0)
    return round(min(score, 1.0), 4)


def consolidate(responses: list[TeacherResponse], screen: dict,
                agreement_threshold: float = 0.6, ambiguity_margin: float = 0.1) -> dict:
    """Pick the best validated response; flag ambiguity/safety for human review."""
    agree = agreement(responses)
    contradictions = detect_contradictions(responses)
    scored = []
    for r in responses:
        if r.action is None or r.errors:
            continue
        ok, reasons = safety.action_safety_gate(r.action, screen)
        if not ok:
            continue
        scored.append((quality_score(r, agree, screen), r))
    scored.sort(key=lambda t: t[0], reverse=True)
    needs_review, reasons = False, list(contradictions)
    if not scored:
        return {"action": None, "needs_review": True, "reasons": reasons + ["no valid safe response"],
                "agreement": agree, "scores": [], "contradictions": contradictions}
    best_score, best = scored[0]
    runner_up_differs = any(_action_key(r.action) != _action_key(best.action) for _, r in scored[1:])
    if runner_up_differs and best_score - scored[1][0] < ambiguity_margin:
        needs_review, reasons = True, reasons + ["competing actions within ambiguity margin"]
    if agree < agreement_threshold:
        needs_review, reasons = True, reasons + [f"agreement {agree:.2f} < {agreement_threshold}"]
    return {
        "action": best.action, "teacher": best.teacher, "needs_review": needs_review,
        "reasons": reasons, "agreement": agree, "best_score": best_score,
        "scores": [{"teacher": r.teacher, "score": s} for s, r in scored],
        "contradictions": contradictions,
    }


def dedupe_key(task: str, screen: dict, action: dict) -> str:
    norm = re.sub(r"\s+", " ", task.strip().lower())
    return hashlib.sha256(
        (norm + safety.screen_hash(screen) + _action_key(action)).encode()).hexdigest()


class Deduper:
    def __init__(self):
        self.seen: set[str] = set()

    def check(self, task: str, screen: dict, action: dict) -> bool:
        k = dedupe_key(task, screen, action)
        if k in self.seen:
            return False
        self.seen.add(k)
        return True
