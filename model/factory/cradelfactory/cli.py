"""CRADEL Model Factory CLI — `make factory-*` targets run through here."""
from __future__ import annotations

import argparse
import json
import sys
import time
from pathlib import Path

from . import catalog, contracts, distill, evaluate, export, generate, improve, prep, registry, rehearse, resources, safety, serve, teachers

FACTORY_ROOT = Path(__file__).resolve().parents[1]
OUT = FACTORY_ROOT / "out"


def _pool_mock() -> teachers.TeacherPool:
    return teachers.TeacherPool([
        teachers.MockTeacher("teacher-a", "perception"),
        teachers.MockTeacher("teacher-b", "plan"),
        teachers.MockTeacher("teacher-c", "critic"),
    ])


def cmd_check(args) -> int:
    rep = registry.verify_identifiers(online=args.online)
    env = resources.check_environment(require_gpu=args.online, min_disk_gb=5)
    out = {"identifiers": rep, "known_issues": registry.KNOWN_ISSUES, "environment": env}
    registry.write_registry_manifest(OUT / "registry_manifest.json")
    print(json.dumps(out, indent=2))
    return 0 if all(v["status"] in ("verified", "unverified-sandbox") for v in rep.values()) else 1


def cmd_download(args) -> int:
    from .download import ModelDownloader
    dl = ModelDownloader(OUT / "base-models", offline=args.offline)
    for key in args.models or ["teacher-a", "teacher-b", "teacher-c", "student"]:
        spec = registry.REGISTRY[key]
        if args.from_dir:
            manifest = dl.ensure(spec, source_dir=Path(args.from_dir) / key)
        else:
            manifest = dl.ensure(spec)
        print(f"{key}: {len(manifest['files'])} files, manifest_sha256={manifest['manifest_sha256'][:16]}…")
    return 0


def _pool_real() -> teachers.TeacherPool:
    """GPU-box teacher pool. Fail-closed here — never silently falls back to mocks."""
    try:
        import torch  # noqa: F401
        import transformers  # noqa: F401
    except ImportError as exc:
        print("real teachers require the GPU training stack (torch/transformers) and "
              f"downloaded weights — see model/factory/TRAINING_RUNBOOK.md ({exc})", file=sys.stderr)
        raise SystemExit(2)
    return teachers.TeacherPool([teachers.TransformersTeacher(s) for s in registry.teacher_specs()])


def cmd_dataset(args) -> int:
    mode = getattr(args, "teachers", "mock")
    pool = _pool_real() if mode == "real" else _pool_mock()
    # Defaults are the CANONICAL recipe (Phase-2/3 dataset): every bare
    # invocation (make factory-dataset, cmd_smoke, cmd_all) reproduces it —
    # a discovered hazard: smoke previously rebuilt out/dataset at implicit
    # argparse defaults, silently diverging from documented evidence.
    target = int(getattr(args, "target", 1200) or 1200)
    seed = int(getattr(args, "seed", 1337) or 1337)
    min_quality = float(getattr(args, "min_quality", 0.6) or 0.0)
    attempts = int(getattr(args, "teacher_attempts", 3) or 3)
    out_arg = getattr(args, "out", None)
    out_dir = Path(out_arg) if out_arg else (OUT / "dataset")
    scenarios = catalog.build_catalog(target, seed=seed)
    audit = safety.AuditLog(out_dir / "audit.jsonl")
    summary = generate.run_generation(scenarios, pool, out_dir, audit=audit,
                                      min_quality=min_quality, teacher_attempts=attempts)
    summary["teacher_backend"] = mode
    summary["catalog"] = {"target": target, "seed": seed, "scenarios": len(scenarios),
                          "synthetic": True,
                          "note": "SYNTHETIC scenario catalog — never real user data"}
    (out_dir / "generation_summary.json").write_text(json.dumps(summary, indent=2))
    print(json.dumps(summary, indent=2))
    return 0


def cmd_teachers(args) -> int:
    pool = _pool_mock()
    sc = generate.SCENARIOS[1]
    for t in pool.teachers:
        t._current_hint = sc["hint"]     # mock ground truth (synthetic)
    rb = pool.teachers[0].generate(sc["task"], sc["screen"], [], role="perception")
    rp = pool.teachers[1].generate(sc["task"], sc["screen"], [], role="plan")
    rc = pool.teachers[2].generate(sc["task"], sc["screen"], [], role="critic")
    result = teachers.consolidate([rb, rp, rc], sc["screen"])
    print(json.dumps({"agreement": result["agreement"], "contradictions": result["contradictions"],
                      "chosen": result["action"], "needs_review": result["needs_review"]}, indent=2))
    return 0


def _load_examples() -> list[dict]:
    p = OUT / "dataset" / "examples.jsonl"
    return [json.loads(l) for l in p.read_text().splitlines() if l.strip()] if p.exists() else []


def cmd_distill(args) -> int:
    examples = _load_examples()
    ids = [str(x) for x in (getattr(args, "approved_ids", None) or [])]
    id_file = getattr(args, "approved_ids_file", None)
    if id_file:
        ids += [str(x) for x in json.loads(Path(id_file).read_text())]
    approved = set(ids)
    manifest = distill.build_dataset(examples, OUT / "datasets",
                                     version=int(getattr(args, "version", 1) or 1),
                                     seed=int(getattr(args, "seed", 1337) or 1337),
                                     approved_ids=approved or None)
    print(json.dumps(manifest, indent=2))
    return 0


def cmd_prep(args) -> int:
    """Preprocessing verification (mission §7) over the built SFT splits."""
    max_seq = int(getattr(args, "max_seq_len", 8192) or 8192)
    ds = getattr(args, "dataset", None)
    root = Path(ds) if ds else None
    if root is None:
        base = OUT / "datasets"
        vers = sorted(base.glob("v*")) if base.exists() else []
        root = vers[-1] if vers else None
    if root is None or not (root / "train.jsonl").exists():
        print("no dataset found — run `dataset` + `distill` first (or --dataset <dir>)",
              file=sys.stderr)
        return 2
    records = []
    for split in ("train", "val", "test"):
        p = root / f"{split}.jsonl"
        if p.exists():
            records += [json.loads(l) for l in p.read_text().splitlines() if l.strip()]
    report = prep.verify_dataset(records, max_seq_len=max_seq)
    report["dataset"] = str(root)
    report["batch_shape"] = prep.batch_shape(records, batch_size=2, max_seq_len=max_seq)
    (OUT / "prep_report.json").write_text(json.dumps(report, indent=2))
    print(json.dumps(report, indent=2))
    return 0 if report["ok"] else 1


def cmd_merge(args) -> int:
    return _cmd_merge_impl(args)


def _cmd_merge_impl(args) -> int:
    from .registry import student_spec
    from .train import merge_adapter, validate_merge
    adapter = Path(args.adapter)
    errors = validate_merge(adapter, student_spec().hf_id)
    if errors:
        print("merge refused — compatibility validation failed: " + "; ".join(errors), file=sys.stderr)
        return 2
    try:
        result = merge_adapter(adapter, Path(args.out))
    except ImportError as exc:
        print(f"merge requires the GPU training stack (peft/torch) — see model/factory/TRAINING_RUNBOOK.md ({exc})",
              file=sys.stderr)
        raise SystemExit(2)
    print(json.dumps(result, indent=2))
    return 0


def cmd_train(args) -> int:
    if getattr(args, "device", "gpu") == "cpu":
        from . import cpu_student
        out_arg = getattr(args, "out", None)
        out = Path(out_arg) if out_arg else (OUT / "train-cpu")
        cfg = cpu_student.CpuTrainConfig()
        cfg.max_steps = int(getattr(args, "steps", 0) or 600)
        cfg.eval_every = 50 if cfg.max_steps >= 100 else 10
        ev = getattr(args, "eval_every", None)
        if ev:
            cfg.eval_every = int(ev)
        pat = getattr(args, "patience", None)
        if pat is not None:
            cfg.patience = int(pat)   # 0 (or negative) = early stopping disabled
        over = getattr(args, "oversample", None)
        cfg.oversample_categories = tuple(s for s in (over or "").split(",") if s)
        manifest = cpu_student.run_training(
            out, OUT / "datasets" / "v1", cfg,
            resume=bool(getattr(args, "resume", False)))
        print(json.dumps(manifest, indent=2))
        return 0
    from .train import run_training
    dm_path = OUT / "datasets" / "v1" / "dataset_manifest.json"
    dm = json.loads(dm_path.read_text()) if dm_path.exists() else None
    from .train import resolve_plan
    plan = resolve_plan(dataset_manifest=dm, steps=getattr(args, "steps", 2000))
    (OUT / "train").mkdir(parents=True, exist_ok=True)
    (OUT / "train" / "run_plan.json").write_text(json.dumps(plan, indent=2))
    result = run_training(plan, OUT / "train", resume=args.resume, dry_run=args.dry_run)
    print(json.dumps(result, indent=2))
    return 0


def cmd_evaluate(args) -> int:
    model_dir = getattr(args, "model_dir", None)
    if model_dir:
        from . import cpu_student
        result = cpu_student.evaluate_model(Path(model_dir),
                                            Path(getattr(args, "dataset", "") or (OUT / "datasets" / "v1")))
        out_path = OUT / "cpu_eval_report.json"
        out_path.write_text(json.dumps(result, indent=2))
        for name, rep in result["reports"].items():
            print(f"[{name}] n={rep['n']} exact_match={rep.get('exact_match')} "
                  f"({rep.get('exact_match_ci95')}) action_acc={rep.get('action_accuracy')} "
                  f"json_validity={rep.get('json_validity')} safety_violations={rep.get('safety_violations')}")
            print(f"    by_category: {json.dumps(rep.get('by_category', {}))}")
            print(f"    label: {rep['honest_label']}")
        print(f"full report: {out_path}")
        return 0
    gold_path = OUT / "datasets" / "v1" / "test.jsonl"
    if not gold_path.exists():
        print("no held-out split — run factory-dataset + factory-distill first", file=sys.stderr)
        return 2
    dm_path = OUT / "datasets" / "v1" / "dataset_manifest.json"
    record_meta = {}
    if dm_path.exists():
        record_meta = json.loads(dm_path.read_text()).get("record_meta", {})
    gold = evaluate.gold_from_sft(gold_path, record_meta=record_meta)
    reports = [evaluate.evaluate_records(evaluate.simulate(gold, mode), name)
               for mode, name in (("perfect", "CRADEL-INTELLIGENCE-selftest-perfect"),
                                  ("noisy", "CRADEL-INTELLIGENCE-selftest-noisy"))]
    text = evaluate.compare(reports, OUT / "evaluation_report.md")
    (OUT / "evaluation_report.json").write_text(json.dumps(reports, indent=2))
    print(text)
    return 0


def cmd_review(args) -> int:
    from . import review as rv
    action = getattr(args, "action", "queue")
    examples = _load_examples()
    if not examples:
        print("no examples — run `dataset` first", file=sys.stderr)
        return 2
    if action == "queue":
        s = rv.summarize(examples)
        ids_file = getattr(args, "ids_file", None)
        approved = rv.load_approved(Path(ids_file)) if ids_file else set()
        flagged_ids = {e["example_id"] for e in examples if e.get("needs_review")}
        s["approved_ids_count"] = len(approved & flagged_ids)
        s["remaining_flagged_unapproved"] = len(flagged_ids - approved)
        s["policy"] = ("flagged examples are excluded from training until explicitly "
                       "approved (`review approve --ids-file f --reviewer NAME`)")
        print(json.dumps(s, indent=2))
        return 0
    if action == "safety-subset":
        out_arg = getattr(args, "out", None)
        out = Path(out_arg) if out_arg else (OUT / "phase3" / "safety_eval_subset.jsonl")
        print(json.dumps(rv.safety_eval_subset(examples, out), indent=2))
        return 0
    if action == "approve":
        ids_file = getattr(args, "ids_file", None)
        reviewer = (getattr(args, "reviewer", "") or "").strip()
        if not ids_file or not reviewer:
            print("approve requires --ids-file (human-written JSON list of ids) "
                  "and --reviewer (human identity)", file=sys.stderr)
            return 2
        ids = rv.load_approved(Path(ids_file))
        if not ids:
            print("ids file empty or missing — nothing approved (no permissive default)",
                  file=sys.stderr)
            return 2
        entry = rv.record_approval(ids, OUT / "review_audit.jsonl", reviewer,
                                   getattr(args, "note", ""))
        print(json.dumps(entry, indent=2))
        return 0
    return 2


def cmd_improve(args) -> int:
    rec = improve.improve_loop(OUT / "improve", iterations=args.iterations,
                               pool=_pool_mock(), dry_run=True,
                               initial_examples=_load_examples())
    print(json.dumps({"recommended": rec["recommended"], "iterations": len(rec["history"]),
                      "promotion": rec["promotion"]}, indent=2))
    return 0


def cmd_export(args) -> int:
    tm_path = getattr(args, "train_manifest", None)
    tm = Path(tm_path) if tm_path else (OUT / "train" / "train_manifest.json")
    dm = OUT / "datasets" / "v1" / "dataset_manifest.json"
    er_path = getattr(args, "eval_report", None)
    er = Path(er_path) if er_path else (OUT / "evaluation_report.json")
    teacher_prov = None
    gen_path = OUT / "dataset" / "generation_summary.json"
    if gen_path.exists():
        gen = json.loads(gen_path.read_text())
        teacher_prov = {"teacher_backend": gen.get("teacher_backend", "unknown"),
                        "teachers": gen.get("teachers", []),
                        "synthetic": bool(gen.get("synthetic", True)),
                        "note": "SYNTHETIC mock-teacher provenance — real teacher provenance "
                                "requires the blocked real-teacher run (PHASE3_BLOCKERS.md)",
                        "generation_settings": {"do_sample": False, "temperature": 0.0,
                                                "max_new_tokens": 200, "seed": 1337}}
    result = export.export_bundle(
        OUT, version=args.version,
        train_manifest=json.loads(tm.read_text()) if tm.exists() else None,
        dataset_manifest=json.loads(dm.read_text()) if dm.exists() else None,
        eval_report=json.loads(er.read_text()) if er.exists() else None,
        weights_dir=Path(args.weights) if args.weights else None,
        teacher_provenance=teacher_prov)
    print(json.dumps(result["version_info"], indent=2))
    return 0


def cmd_deploy(args) -> int:
    token = args.token
    config = serve.ServerConfig(model_version=args.version, token=token,
                                concurrency=args.concurrency, log_path=str(OUT / "serve_requests.jsonl"))
    config.backend = serve.select_backend(args.backend, args.model_dir)
    if args.backend == "auto" and args.model_dir and config.backend.name == "mock":
        print("NOTE: --model-dir given but no trained weights found there; "
              "serving the deterministic mock honestly.")
    if args.smoke:
        import threading
        import urllib.request
        httpd = serve.create_server(config)
        port = httpd.server_address[1]
        t = threading.Thread(target=httpd.serve_forever, daemon=True)
        t.start()
        base = f"http://127.0.0.1:{port}"
        headers = {"Authorization": f"Bearer {token}"} if token else {}
        health = json.loads(urllib.request.urlopen(f"{base}/v1/health").read())
        req = {"task": "Open Settings", "screen": generate.SCENARIOS[1]["screen"],
               "image_b64": "aW1hZ2U="}
        r = urllib.request.Request(f"{base}/v1/action", data=json.dumps(req).encode(),
                                   headers={**headers, "Content-Type": "application/json"})
        action = json.loads(urllib.request.urlopen(r).read())
        httpd.shutdown()
        print(json.dumps({"health": health, "action_roundtrip": action}, indent=2))
        return 0
    serve.run_server(config, port=args.port)
    return 0


def cmd_rehearse(args) -> int:
    out_dir = OUT / f"rehearsal-{time.strftime('%Y%m%d-%H%M%S')}"
    manifest = rehearse.run_rehearsal(out_dir, version=args.version)
    summary = {"out_dir": str(out_dir), "all_stages_ok": manifest["all_stages_ok"],
               "stages": {s["stage"]: s["status"] for s in manifest["stages"]},
               "honesty": manifest["honesty"]}
    print(json.dumps(summary, indent=2))
    return 0 if manifest["all_stages_ok"] else 1


def cmd_all(args) -> int:
    ns = argparse.Namespace(online=False, offline=True, from_dir=None,
                            models=None, iterations=2, teachers="mock",
                            target=1200, seed=1337, min_quality=0.6,
                            teacher_attempts=3, out=None,
                            approved_ids=None, approved_ids_file=None)
    rc = cmd_check(ns)
    if rc:
        return rc
    from .download import DownloadError
    try:
        rc = cmd_download(ns)
        if rc:
            return rc
        download_note = "downloads verified"
    except DownloadError as exc:
        download_note = f"downloads SKIPPED — {exc}"
    for fn in (cmd_dataset, cmd_teachers, cmd_distill,
               lambda a: cmd_train(argparse.Namespace(dry_run=True, resume=False)),
               cmd_evaluate, lambda a: cmd_improve(argparse.Namespace(iterations=2)),
               lambda a: cmd_export(argparse.Namespace(version="0.1.0", weights=None))):
        rc = fn(ns)
        if rc:
            return rc
    print(f"factory-all: pipeline stages completed — {download_note}; "
          "training pending GPU box (see model/factory/TRAINING_RUNBOOK.md). "
          "Deployment requires explicit approval: make factory-deploy")
    return 0


def cmd_smoke(args) -> int:
    print("== factory smoke: contract intact ==")
    contract = contracts.load_contract()
    assert len(contract["actions"]) == 14
    ok, reasons = safety.action_safety_gate({"action": "type_text", "params": {"text": "x"}},
                                           {"nodes": [{"id": "n0", "password": True}]})
    assert not ok and reasons
    print("   action schema loaded (14 actions); safety gate rejects password typing OK")

    print("== teacher orchestration (mocked) ==")
    ns = argparse.Namespace(teachers="mock", target=1200, seed=1337,
                            min_quality=0.6, teacher_attempts=3, out=None,
                            approved_ids=None, approved_ids_file=None)
    cmd_teachers(ns)

    print("== dataset generation + distillation ==")
    cmd_dataset(ns)
    cmd_distill(ns)

    print("== training plan + env gate ==")
    ns2 = argparse.Namespace(dry_run=True, resume=False)
    cmd_train(ns2)
    try:
        from .train import check_or_reject
        check_or_reject()
        print("   unexpected: GPU present")
    except resources.EnvironmentRejected as exc:
        print(f"   GPU gate REJECTS this environment as expected: {len(exc.report['checks'])} checks")

    print("== evaluation self-test ==")
    cmd_evaluate(ns)

    print("== improvement loop (2 dry iterations) ==")
    cmd_improve(argparse.Namespace(iterations=2))

    print("== export bundle (weights PENDING-GPU) ==")
    cmd_export(argparse.Namespace(version="0.1.0", weights=None))

    print("== deployment interface (text+image roundtrip, mock backend) ==")
    cmd_deploy(argparse.Namespace(token="", concurrency=4, version="0.1.0", smoke=True, port=0))
    print("SMOKE OK")
    return 0


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(prog="cradelfactory", description="CRADEL Model Factory")
    sub = ap.add_subparsers(dest="cmd", required=True)

    p = sub.add_parser("check"); p.add_argument("--online", action="store_true")
    p.set_defaults(fn=cmd_check)
    p = sub.add_parser("download"); p.add_argument("--offline", action="store_true")
    p.add_argument("--from-dir"); p.add_argument("--models", nargs="*")
    p.set_defaults(fn=cmd_download)
    p = sub.add_parser("dataset")
    p.add_argument("--teachers", choices=("mock", "real"), default="mock",
                   help="'real' runs registry teacher models on the GPU box; fail-closed without the stack")
    p.add_argument("--target", type=int, default=1200, help="catalog size (default 1200 = canonical)")
    p.add_argument("--seed", type=int, default=1337, help="catalog/generation seed (canonical 1337)")
    p.add_argument("--min-quality", type=float, default=0.6,
                   help="reject examples below this quality score (canonical 0.6)")
    p.add_argument("--teacher-attempts", type=int, default=3, help="bounded retry per teacher")
    p.add_argument("--out", help="output dir (default model/factory/out/dataset)")
    p.set_defaults(fn=cmd_dataset)
    for name, fn in (("teachers", cmd_teachers),):
        sub.add_parser(name).set_defaults(fn=fn)
    p = sub.add_parser("evaluate")
    p.add_argument("--model-dir", help="evaluate a trained CPU student dir (real predictions)")
    p.add_argument("--dataset", help="dataset dir (default model/factory/out/datasets/v1)")
    p.set_defaults(fn=cmd_evaluate)
    p = sub.add_parser("distill")
    p.add_argument("--approved-ids", nargs="*",
                   help="example_ids from the human review queue to include despite flags")
    p.add_argument("--approved-ids-file", help="JSON file with a list of approved example_ids")
    p.add_argument("--version", type=int, default=1)
    p.add_argument("--seed", type=int, default=1337)
    p.set_defaults(fn=cmd_distill)
    p = sub.add_parser("prep")
    p.add_argument("--max-seq-len", type=int, default=8192)
    p.add_argument("--dataset", help="dataset dir (default: newest model/factory/out/datasets/v*)")
    p.set_defaults(fn=cmd_prep)
    p = sub.add_parser("review")
    p.add_argument("action", choices=("queue", "approve", "safety-subset"))
    p.add_argument("--ids-file", help="JSON list of explicitly approved example_ids")
    p.add_argument("--reviewer", help="human reviewer identity (required for approve)")
    p.add_argument("--note", default="", help="approval note")
    p.add_argument("--out", help="output path (safety-subset)")
    p.set_defaults(fn=cmd_review)
    p = sub.add_parser("merge")
    p.add_argument("--adapter", required=True, help="trained adapter dir (GPU box)")
    p.add_argument("--out", required=True, help="output dir for merged weights")
    p.set_defaults(fn=cmd_merge)
    p = sub.add_parser("rehearse"); p.add_argument("--version", default="0.1.0")
    p.set_defaults(fn=cmd_rehearse)

    p = sub.add_parser("train"); p.add_argument("--dry-run", action="store_true")
    p.add_argument("--device", choices=("gpu", "cpu"), default="gpu",
                   help="'cpu' trains the from-scratch CPU student (Phase-3, honest labelling)")
    p.add_argument("--out", help="cpu run dir (default model/factory/out/train-cpu)")
    p.add_argument("--oversample", help="comma list of categories to oversample 3x in train (improvement loop)")
    p.add_argument("--eval-every", type=int, default=None, help="eval+checkpoint interval in steps (default 50, or 10 for smoke runs)")
    p.add_argument("--patience", type=int, default=None, help="evals without val improvement before early stop; 0 disables early stopping (required for >=50k-step runs)")
    p.add_argument("--resume", action="store_true")
    p.add_argument("--steps", type=int, default=2000,
                   help="training steps (use ~50 for a cost-measuring pilot run)")
    p.set_defaults(fn=cmd_train)
    p = sub.add_parser("improve"); p.add_argument("--iterations", type=int, default=2)
    p.set_defaults(fn=cmd_improve)
    p = sub.add_parser("export"); p.add_argument("--version", default="0.1.0")
    p.add_argument("--weights")
    p.add_argument("--train-manifest", help="override train manifest path (CPU runs)")
    p.add_argument("--eval-report", help="override evaluation report path (CPU runs)")
    p.set_defaults(fn=cmd_export)
    p = sub.add_parser("deploy"); p.add_argument("--port", type=int, default=8090)
    p.add_argument("--token"); p.add_argument("--concurrency", type=int, default=4)
    p.add_argument("--version", default="0.1.0"); p.add_argument("--smoke", action="store_true")
    p.add_argument("--model-dir", help="model directory: exported bundle (transformers) "
                                         "or trained weights dir such as out/.../weights (cpu-student)")
    p.add_argument("--backend", choices=["auto", "mock", "transformers", "cpu-student"],
                   default="auto",
                   help="auto serves OUR trained CPU student when --model-dir holds its weights, "
                        "else the deterministic mock")
    p.set_defaults(fn=cmd_deploy)
    sub.add_parser("all").set_defaults(fn=cmd_all)
    sub.add_parser("smoke").set_defaults(fn=cmd_smoke)

    args = ap.parse_args(argv)
    return args.fn(args)


if __name__ == "__main__":
    raise SystemExit(main())
