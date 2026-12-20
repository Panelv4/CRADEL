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
    target = int(getattr(args, "target", 1000) or 1000)
    seed = int(getattr(args, "seed", 1337) or 1337)
    min_quality = float(getattr(args, "min_quality", 0.0) or 0.0)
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


def cmd_improve(args) -> int:
    rec = improve.improve_loop(OUT / "improve", iterations=args.iterations,
                               pool=_pool_mock(), dry_run=True,
                               initial_examples=_load_examples())
    print(json.dumps({"recommended": rec["recommended"], "iterations": len(rec["history"]),
                      "promotion": rec["promotion"]}, indent=2))
    return 0


def cmd_export(args) -> int:
    tm = OUT / "train" / "train_manifest.json"
    dm = OUT / "datasets" / "v1" / "dataset_manifest.json"
    er = OUT / "evaluation_report.json"
    result = export.export_bundle(
        OUT, version=args.version,
        train_manifest=json.loads(tm.read_text()) if tm.exists() else None,
        dataset_manifest=json.loads(dm.read_text()) if dm.exists() else None,
        eval_report=json.loads(er.read_text()) if er.exists() else None,
        weights_dir=Path(args.weights) if args.weights else None)
    print(json.dumps(result["version_info"], indent=2))
    return 0


def cmd_deploy(args) -> int:
    token = args.token
    config = serve.ServerConfig(model_version=args.version, token=token,
                                concurrency=args.concurrency, log_path=str(OUT / "serve_requests.jsonl"))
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
    ns = argparse.Namespace()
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
    p.add_argument("--target", type=int, default=1000, help="catalog size (default 1000)")
    p.add_argument("--seed", type=int, default=1337, help="catalog/generation seed")
    p.add_argument("--min-quality", type=float, default=0.0,
                   help="reject examples below this quality score")
    p.add_argument("--teacher-attempts", type=int, default=3, help="bounded retry per teacher")
    p.add_argument("--out", help="output dir (default model/factory/out/dataset)")
    p.set_defaults(fn=cmd_dataset)
    for name, fn in (("teachers", cmd_teachers), ("evaluate", cmd_evaluate)):
        sub.add_parser(name).set_defaults(fn=fn)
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
    p = sub.add_parser("merge")
    p.add_argument("--adapter", required=True, help="trained adapter dir (GPU box)")
    p.add_argument("--out", required=True, help="output dir for merged weights")
    p.set_defaults(fn=cmd_merge)
    p = sub.add_parser("rehearse"); p.add_argument("--version", default="0.1.0")
    p.set_defaults(fn=cmd_rehearse)

    p = sub.add_parser("train"); p.add_argument("--dry-run", action="store_true")
    p.add_argument("--resume", action="store_true")
    p.add_argument("--steps", type=int, default=2000,
                   help="training steps (use ~50 for a cost-measuring pilot run)")
    p.set_defaults(fn=cmd_train)
    p = sub.add_parser("improve"); p.add_argument("--iterations", type=int, default=2)
    p.set_defaults(fn=cmd_improve)
    p = sub.add_parser("export"); p.add_argument("--version", default="0.1.0")
    p.add_argument("--weights"); p.set_defaults(fn=cmd_export)
    p = sub.add_parser("deploy"); p.add_argument("--port", type=int, default=8090)
    p.add_argument("--token"); p.add_argument("--concurrency", type=int, default=4)
    p.add_argument("--version", default="0.1.0"); p.add_argument("--smoke", action="store_true")
    p.set_defaults(fn=cmd_deploy)
    sub.add_parser("all").set_defaults(fn=cmd_all)
    sub.add_parser("smoke").set_defaults(fn=cmd_smoke)

    args = ap.parse_args(argv)
    return args.fn(args)


if __name__ == "__main__":
    raise SystemExit(main())
