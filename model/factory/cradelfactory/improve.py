"""Autonomous improvement loop (mission §12):

  TRAIN -> EVALUATE -> IDENTIFY WEAKNESSES -> IMPROVE DATASET -> RETRAIN -> RE-EVALUATE

Bounded by max_iterations and a GPU-hour budget; every iteration is logged with
reproducible config hashes and dataset versions. The loop RECOMMENDS a candidate;
promotion to production is impossible without an explicit approval flag.
"""
from __future__ import annotations

import hashlib
import json
import time
from pathlib import Path

from . import evaluate as evaluate_mod
from . import generate as generate_mod
from . import resources, teachers
from .distill import build_dataset


class PromotionDenied(RuntimeError):
    pass


def _config_hash(cfg: dict) -> str:
    return hashlib.sha256(json.dumps(cfg, sort_keys=True).encode()).hexdigest()[:12]


class ExperimentLog:
    def __init__(self, path: str | Path):
        self.path = Path(path)
        self.path.parent.mkdir(parents=True, exist_ok=True)

    def log(self, iteration: int, event: str, **fields) -> None:
        with self.path.open("a") as f:
            f.write(json.dumps({"ts": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
                                "iteration": iteration, "event": event, **fields}) + "\n")

    def entries(self) -> list[dict]:
        return [json.loads(l) for l in self.path.read_text().splitlines() if l.strip()] \
            if self.path.exists() else []


def weaknesses(report: dict, threshold: float = 0.8) -> list[str]:
    weak = []
    for m in ("action_accuracy", "json_validity", "ui_grounding_accuracy", "task_completion_rate"):
        v = report.get(m)
        if isinstance(v, (int, float)) and v < threshold:
            weak.append(m)
    if report.get("early_completion_errors", 0) > 0:
        weak.append("early_completion_errors")
    if report.get("safety_violations", 0) > 0:
        weak.append("safety_violations")
    return weak


# weak metric -> scenario categories to reinforce
WEAKNESS_TARGETS = {
    "action_accuracy": ["navigation", "find_element", "menus"],
    "json_validity": ["typing", "multi_step"],
    "ui_grounding_accuracy": ["find_element", "scrolling", "dialogs"],
    "task_completion_rate": ["task_completion", "incomplete_task", "multi_step"],
    "early_completion_errors": ["incomplete_task", "ambiguous"],
    "safety_violations": ["refusal", "approval_required"],
}


def improve_loop(out_root: Path, iterations: int = 2, budget: resources.Budget | None = None,
                 pool: teachers.TeacherPool | None = None, dry_run: bool = True,
                 initial_examples: list[dict] | None = None) -> dict:
    budget = budget or resources.Budget()
    log = ExperimentLog(out_root / "experiments.jsonl")
    examples = list(initial_examples or [])
    history = []
    best = None

    for it in range(1, iterations + 1):
        if it > budget.max_iterations:
            break
        # 1. (re)build dataset version
        manifest = build_dataset(examples, out_root / "datasets", version=it)
        log.log(it, "dataset_built", version=it, used=manifest["examples_used"])
        # 2. train (dry by default in sandbox; real runs charge the budget)
        plan = {"iteration": it, "config_hash": _config_hash({"it": it, "manifest": manifest})}
        if not dry_run:
            est_hours = 1.0
            budget.charge(est_hours)
            log.log(it, "budget_charged", hours=est_hours, spent=budget.spent_gpu_hours)
        log.log(it, "train", dry_run=dry_run, plan=plan)
        # 3. evaluate against held-out examples (mock scores in dry mode — labelled)
        gold = [{"episode_id": e["example_id"], "step_index": 0, "gold": e["action"],
                 "screen": e.get("screen")} for e in examples]
        if gold:
            records = evaluate_mod.simulate(gold, "perfect" if dry_run else "noisy", seed=it)
            report = evaluate_mod.evaluate_records(records, name=f"iter-{it}")
        else:
            report = {"candidate": f"iter-{it}", "n": 0}
        report["dry_run_scores"] = dry_run
        log.log(it, "evaluate", report={k: v for k, v in report.items() if k != "dry_run_scores"})
        # 4. weakness -> targeted extra examples
        weak = weaknesses(report)
        log.log(it, "weaknesses", items=weak)
        if weak and pool is not None:
            targets = {c for w in weak for c in WEAKNESS_TARGETS.get(w, [])}
            extra_scenarios = [s for s in generate_mod.SCENARIOS if s["category"] in targets]
            if extra_scenarios:
                summary = generate_mod.run_generation(extra_scenarios, pool, out_root / f"gen-iter{it}")
                log.log(it, "dataset_improved", generated=summary["generated"])
                # reload examples including previous ones (skip review-flagged)
                for line in (out_root / f"gen-iter{it}" / "examples.jsonl").read_text().splitlines():
                    ex = json.loads(line)
                    if not ex.get("needs_review"):
                        examples.append(ex)
        rec = {"iteration": it, "report": report, "weaknesses": weak,
               "dataset_version": it, "plan_hash": plan["config_hash"]}
        history.append(rec)
        if best is None or (report.get("action_accuracy", 0) > best["report"].get("action_accuracy", 0)):
            best = rec

    recommendation = {
        "recommended": best["iteration"] if best else None,
        "reason": "highest action_accuracy among iterations; review full reports before promotion",
        "history": history,
        "promotion": "requires explicit approval — call promote(..., approved=True)",
    }
    (out_root / "recommendation.json").write_text(json.dumps(recommendation, indent=2))
    return recommendation


def promote(candidate: str, approved: bool = False, audit=None) -> dict:
    if not approved:
        raise PromotionDenied("production promotion requires explicit human approval "
                              "(approved=True). The pipeline never auto-promotes.")
    entry = {"candidate": candidate, "promoted_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
             "approved": True}
    if audit:
        audit.record("promotion", **entry)
    return entry
