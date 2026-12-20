"""Evidence-grade rehearsal of the CRADEL-INTELLIGENCE training pipeline.

Runs every pipeline stage end-to-end in this environment with MOCK teachers and
a dry-run trainer, then writes a machine-readable manifest and a human report
that label each stage honestly:

  execution: "real-code"   — the shipping stage code actually ran
  backend:   "mock-teachers" / "dry-run" / "simulated" / "real-code"
             — what stood in for the GPU-day dependency

Nothing here ever claims trained weights, real teacher inference, or model
performance. The rehearsal exists so that GPU day is a known path, not an
experiment (mission: "training starts the moment spend is approved").
"""
from __future__ import annotations

import hashlib
import json
import time
from pathlib import Path

from . import contracts, distill, evaluate, export, generate, improve, registry, resources, safety, teachers

HONESTY = (
    "This rehearsal ran REAL pipeline code with MOCK teachers and a DRY-RUN trainer. "
    "No GPU training was performed, no real teacher model was loaded, and no trained "
    "weights exist. The dataset is SYNTHETIC (labelled per record). Evaluation numbers "
    "are SIMULATED self-tests of the scoring code, NOT model performance."
)


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _artifact(path: Path, root: Path, records: int | None = None) -> dict:
    info = {"path": str(path.relative_to(root)) if path.is_relative_to(root) else str(path),
            "sha256": _sha256(path), "bytes": path.stat().st_size}
    if records is not None:
        info["records"] = records
    return info


def _count_jsonl(path: Path) -> int:
    return sum(1 for line in path.read_text().splitlines() if line.strip()) if path.exists() else 0


def _mock_pool() -> teachers.TeacherPool:
    return teachers.TeacherPool([
        teachers.MockTeacher("teacher-a", "perception"),
        teachers.MockTeacher("teacher-b", "plan"),
        teachers.MockTeacher("teacher-c", "critic"),
    ])


def _serve_roundtrip(log_path: Path) -> dict:
    """Boot the real serve stack against its mock backend for one action roundtrip."""
    import threading
    import urllib.request

    from . import serve
    config = serve.ServerConfig(model_version="rehearsal", token="", concurrency=2,
                               log_path=str(log_path))
    httpd = serve.create_server(config)
    port = httpd.server_address[1]
    t = threading.Thread(target=httpd.serve_forever, daemon=True)
    t.start()
    try:
        base = f"http://127.0.0.1:{port}"
        health = json.loads(urllib.request.urlopen(f"{base}/v1/health").read())
        req = {"task": "Open Settings", "screen": generate.SCENARIOS[1]["screen"], "image_b64": "aW1hZ2U="}
        r = urllib.request.Request(f"{base}/v1/action", data=json.dumps(req).encode(),
                                   headers={"Content-Type": "application/json"})
        action = json.loads(urllib.request.urlopen(r).read())
    finally:
        httpd.shutdown()
        httpd.server_close()
    return {"health": health, "action_roundtrip": action}


def run_rehearsal(out_root: Path, version: str = "0.1.0", scenarios: list[dict] | None = None) -> dict:
    out_root = Path(out_root)
    out_root.mkdir(parents=True, exist_ok=True)
    scenarios = generate.SCENARIOS if scenarios is None else scenarios
    started = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
    stages: list[dict] = []

    def stage(name: str, backend: str, honesty: str, fn):
        t0 = time.time()
        try:
            result = fn()
            status = "ok"
        except Exception as exc:  # rehearsal records honest failures too
            result, status = {"error": f"{type(exc).__name__}: {exc}"}, "failed"
        stages.append({"stage": name, "execution": "real-code", "backend": backend,
                       "status": status, "seconds": round(time.time() - t0, 3),
                       "honesty": honesty, "result": result})

    # 1. registry + identifiers (offline: honest 'unverified-sandbox' statuses)
    stage("registry_check", "real-code",
          "identifiers verified offline only; status stays 'unverified-sandbox' until factory-check --online",
          lambda: {"identifiers": registry.verify_identifiers(online=False),
                   "known_issues": registry.KNOWN_ISSUES})

    # 2. shipping contract + deterministic safety gate
    def _contract_safety():
        contract = contracts.load_contract()
        ok, reasons = safety.action_safety_gate({"action": "type_text", "params": {"text": "x"}},
                                               {"nodes": [{"id": "n0", "password": True}]})
        return {"actions_in_contract": len(contract["actions"]),
                "password_typing_rejected": (not ok) and bool(reasons)}
    stage("contract_and_safety", "real-code",
          "shared/contract cadel.action-schema v1 loaded; safety gate is the deterministic policy path",
          _contract_safety)

    # 3. dataset generation — mock teachers, SYNTHETIC scenarios, full provenance
    ds_dir = out_root / "dataset"

    def _dataset():
        audit = safety.AuditLog(ds_dir / "audit.jsonl")
        summary = generate.run_generation(scenarios, _mock_pool(), ds_dir, audit=audit)
        ex = ds_dir / "examples.jsonl"
        summary["artifacts"] = [_artifact(ex, out_root, records=_count_jsonl(ex)),
                                _artifact(ds_dir / "generation_summary.json", out_root),
                                _artifact(ds_dir / "audit.jsonl", out_root)]
        return summary
    stage("dataset_generation", "mock-teachers",
          "SYNTHETIC data from scenario catalog with mock teachers; every record "
          "carries provenance.synthetic=true; NOT real-world evidence", _dataset)

    # 4. distillation -> curriculum SFT dataset (train/test splits)
    def _distill():
        examples = [json.loads(l) for l in (ds_dir / "examples.jsonl").read_text().splitlines() if l.strip()]
        manifest = distill.build_dataset(examples, out_root / "datasets", version=1)
        arts = [_artifact(out_root / "datasets" / "v1" / f, out_root,
                          records=_count_jsonl(out_root / "datasets" / "v1" / f))
                for f in ("train.jsonl", "test.jsonl", "dataset_manifest.json")]
        manifest["artifacts"] = arts
        return manifest
    stage("distillation", "real-code",
          "real distillation code over the synthetic examples; splits are content-hashed",
          _distill)

    # 5. training plan + dry run + proof the GPU gate rejects this box
    def _train():
        from .train import check_or_reject, resolve_plan, run_training
        dm_path = out_root / "datasets" / "v1" / "dataset_manifest.json"
        dm = json.loads(dm_path.read_text()) if dm_path.exists() else None
        plan = resolve_plan(dataset_manifest=dm)
        (out_root / "train").mkdir(parents=True, exist_ok=True)
        (out_root / "train" / "run_plan.json").write_text(json.dumps(plan, indent=2))
        result = run_training(plan, out_root / "train", resume=False, dry_run=True)
        gate = {"rejects_this_box": False}
        try:
            check_or_reject()
        except resources.EnvironmentRejected as exc:
            gate = {"rejects_this_box": True,
                    "failed_checks": [c for c in exc.report.get("checks", []) if not c["ok"]]}
        result["gpu_gate"] = gate
        result["estimate"] = plan["estimate"]
        return result
    stage("training", "dry-run",
          "NO training performed — plan resolved and written; GPU gate verified to "
          "REJECT this environment (fail-closed)", _train)

    # 6. evaluation scoring code over simulated candidates
    def _evaluate():
        gold_path = out_root / "datasets" / "v1" / "test.jsonl"
        gold = evaluate.gold_from_sft(gold_path)
        reports = [evaluate.evaluate_records(evaluate.simulate(gold, mode), name)
                   for mode, name in (("perfect", "rehearsal-selftest-perfect"),
                                      ("noisy", "rehearsal-selftest-noisy"))]
        evaluate.compare(reports, out_root / "evaluation_report.md")
        (out_root / "evaluation_report.json").write_text(json.dumps(reports, indent=2))
        return {"reports": reports,
                "note": "SIMULATED candidates exercise the scoring code only — NOT model performance"}
    stage("evaluation", "simulated",
          "scores come from evaluate.simulate() self-tests; never presented as model quality",
          _evaluate)

    # 7. bounded improvement loop, dry
    def _improve():
        examples = [json.loads(l) for l in (ds_dir / "examples.jsonl").read_text().splitlines() if l.strip()]
        rec = improve.improve_loop(out_root / "improve", iterations=2, pool=_mock_pool(),
                                   dry_run=True, initial_examples=examples)
        return {"recommended": rec["recommended"], "iterations": len(rec["history"]),
                "promotion": rec["promotion"]}
    stage("improvement_loop", "dry-run",
          "loop machinery executed dry; promotion stays approval-gated (never auto)", _improve)

    # 8. export bundle — weights status PENDING-GPU by construction
    def _export():
        tm = out_root / "train" / "train_manifest.json"
        dm = out_root / "datasets" / "v1" / "dataset_manifest.json"
        er = out_root / "evaluation_report.json"
        result = export.export_bundle(
            out_root, version=version,
            train_manifest=json.loads(tm.read_text()) if tm.exists() else None,
            dataset_manifest=json.loads(dm.read_text()) if dm.exists() else None,
            eval_report=json.loads(er.read_text()) if er.exists() else None,
            weights_dir=None)
        vpath = out_root / export.STUDENT_NAME / version / "VERSION.json"
        result["artifacts"] = [_artifact(vpath, out_root)]
        return result["version_info"]
    stage("export", "real-code",
          "bundle exported without weights; weights_status must read PENDING-GPU", _export)

    # 9. serving stack roundtrip against its mock backend
    stage("serve_roundtrip", "mock-backend",
          "real HTTP server + contract-shaped request; model responses come from the "
          "mock backend (no weights exist yet)",
          lambda: _serve_roundtrip(out_root / "serve_requests.jsonl"))

    manifest = {
        "rehearsal": "CRADEL-INTELLIGENCE training pipeline — full mock-teacher rehearsal",
        "executed_at": started,
        "finished_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "honesty": HONESTY,
        "environment": resources.check_environment(require_gpu=False, min_disk_gb=5),
        "scenario_catalog": {"scenarios": len(scenarios), "label": "SYNTHETIC"},
        "stages": stages,
        "all_stages_ok": all(s["status"] == "ok" for s in stages),
    }
    (out_root / "rehearsal_manifest.json").write_text(json.dumps(manifest, indent=2))
    (out_root / "rehearsal_report.md").write_text(render_report(manifest))
    return manifest


def render_report(manifest: dict) -> str:
    lines = ["# CRADEL-INTELLIGENCE — pipeline rehearsal report", "",
             f"**Executed:** {manifest['executed_at']} → {manifest['finished_at']}  ",
             f"**Result:** {'ALL STAGES OK' if manifest['all_stages_ok'] else 'FAILURES PRESENT'}  ",
             f"**Scenario catalog:** {manifest['scenario_catalog']['scenarios']} SYNTHETIC scenarios", "",
             "> " + manifest["honesty"], "",
             "| Stage | Backend stand-in | Status | Seconds | Honesty note |",
             "|---|---|---|---|---|"]
    for s in manifest["stages"]:
        lines.append(f"| {s['stage']} | {s['backend']} | {s['status']} | {s['seconds']} | {s['honesty']} |")
    lines += ["", "## Stage evidence", ""]
    for s in manifest["stages"]:
        lines.append(f"### {s['stage']} ({s['backend']})")
        lines.append("```json")
        lines.append(json.dumps(s["result"], indent=2)[:4000])
        lines.append("```")
        lines.append("")
    lines += ["## What GPU day changes", "",
              "On the GPU box the same stages run with real teachers and real training; "
              "see `TRAINING_RUNBOOK.md`. Nothing in this rehearsal is evidence about "
              "model quality — it is evidence that the pipeline executes.", ""]
    return "\n".join(lines)
