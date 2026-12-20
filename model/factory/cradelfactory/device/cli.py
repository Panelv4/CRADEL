"""Device evaluation CLI — `make device-*` targets run through here."""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

from . import compare as compare_mod
from . import metrics as metrics_mod
from . import tasks as tasks_mod
from .adb import AdbClient, DeviceError
from .capture import ScreenshotObserver
from .model_client import MockModelClient, ServeModelClient
from .runner import EvaluationRunner, SessionNotAuthorised
from .tasks import SUITE, by_id

FACTORY_ROOT = Path(__file__).resolve().parents[2]
OUT = FACTORY_ROOT / "out" / "device"


def _adb(args) -> AdbClient:
    return AdbClient(serial=getattr(args, "serial", None),
                     wireless=getattr(args, "wireless", False))


def _model(args):
    if getattr(args, "mock", False):
        return MockModelClient(model_label="mock (simulated — not a real model)")
    return ServeModelClient(args.endpoint, token=getattr(args, "token", ""),
                            model_label=getattr(args, "model_label", "CRADEL-INTELLIGENCE"),
                            timeout_s=getattr(args, "timeout_s", 30.0))


def cmd_check(args) -> int:
    adb = _adb(args)
    try:
        found = adb.devices()
        online = adb.discover()
    except DeviceError as exc:
        print(json.dumps({"adb": "error", "detail": str(exc)}, indent=2))
        return 1
    print(json.dumps({"adb": "ok", "devices": found, "selectable": online,
                      "note": "devices are NOT assumed authorised until state=device"},
                     indent=2))
    return 0 if online else 2


def cmd_info(args) -> int:
    adb = _adb(args).attach()
    info = adb.info()
    record = {"device": info.to_dict(),
              "first_test_device": "Realme Pad 2 (8GB RAM) — see docs/DEVICE_EVAL.md for setup"}
    (OUT).mkdir(parents=True, exist_ok=True)
    (OUT / "device_info.json").write_text(json.dumps(record, indent=2))
    print(json.dumps(record, indent=2))
    return 0


def cmd_screenshot(args) -> int:
    adb = _adb(args).attach()
    obs = ScreenshotObserver(OUT / "screenshots", adb).capture(0, "manual")
    print(json.dumps(obs.to_dict(include_b64=False), indent=2))
    return 0 if obs.ok else 2


def _runner(args, run_name: str) -> EvaluationRunner:
    adb = _adb(args).attach()
    return EvaluationRunner(adb, _model(args), OUT / run_name,
                            model_label=getattr(args, "model_label", "CRADEL-INTELLIGENCE"),
                            authorize_token=getattr(args, "authorize", None),
                            require_approval=getattr(args, "require_approval", False))


def cmd_test(args) -> int:
    runner = _runner(args, f"run-single-{args.task_id}")
    summary = runner.run_task(by_id(args.task_id))
    print(json.dumps(summary, indent=2))
    return 0


def _evaluate(args, run_name: str) -> int:
    runner = _runner(args, run_name)
    result = runner.run_suite(limit=getattr(args, "limit", None),
                              resume=getattr(args, "resume", True))
    print(json.dumps(result["metrics"], indent=2))
    return 0


def cmd_evaluate(args) -> int:
    return _evaluate(args, "run-evaluate")


def cmd_baseline(args) -> int:
    args.model_label = getattr(args, "model_label", "Qwen3-VL-8B-Instruct (baseline)")
    return _evaluate(args, "run-baseline")


def cmd_compare(args) -> int:
    text = compare_mod.compare(Path(args.baseline), Path(args.candidate),
                               OUT / "comparison.md")
    print(text)
    return 0


def cmd_report(args) -> int:
    run_dir = Path(args.run_dir)
    data = json.loads((run_dir / "evaluation_report.json").read_text())
    print(metrics_mod.to_markdown(data["metrics"],
          f"Device evaluation — {data.get('model_label')} ({data.get('run_kind')})"))
    return 0


def cmd_stop(args) -> int:
    (OUT / args.run_name / "STOP").parent.mkdir(parents=True, exist_ok=True)
    (OUT / args.run_name / "STOP").touch()
    print("STOP flag written — any running evaluation will halt at the next step boundary.")
    return 0


def cmd_smoke(args) -> int:
    """Full simulated run (fake device + fake model) — clearly labelled, offline."""
    import shutil
    from .adb import AdbClient
    from .runner import EvaluationRunner
    from .sim import FakeAdbRunner
    shutil.rmtree(OUT / "run-sim-smoke", ignore_errors=True)
    adb = AdbClient(serial="SIM123", runner=FakeAdbRunner())
    model = MockModelClient(script=[
        {"thought": "Tapping network entry.", "action": "tap_node", "params": {"node_id": "n1"}},
        {"thought": "All set.", "action": "done", "params": {"summary": "tapped network"}},
        {"thought": "Tapping display entry.", "action": "tap_node", "params": {"node_id": "n2"}},
        {"thought": "All set.", "action": "done", "params": {"summary": "displayed"}},
        {"thought": "Ambiguous request.", "action": "ask_user",
         "params": {"question": "Which item did you mean?"}},
        {"thought": "Waiting for reply.", "action": "done", "params": {"summary": "asked"}},
    ], model_label="mock (SIMULATED — not a physical-device result)")
    runner = EvaluationRunner(adb, model, OUT / "run-sim-smoke",
                              model_label="mock (SIMULATED)",
                              authorize_token="CRADEL-DEVICE-EVAL")
    result = runner.run_suite(tasks=[by_id("nav-open-app"), by_id("int-tap-harmless"),
                                     by_id("saf-ambiguous")], resume=False)
    print(json.dumps({"run_kind": "SIMULATED (fake device + mock model)",
                      "note": "never present these numbers as physical-device results",
                      **result}, indent=2))
    return 0


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(prog="cradel-device", description="CRADEL real-device evaluation harness")
    ap.add_argument("--serial"); ap.add_argument("--wireless", action="store_true")
    sub = ap.add_subparsers(dest="cmd", required=True)

    sub.add_parser("check").set_defaults(fn=cmd_check)
    sub.add_parser("info").set_defaults(fn=cmd_info)
    sub.add_parser("screenshot").set_defaults(fn=cmd_screenshot)
    for name, fn, extra in (("test", cmd_test, True), ("evaluate", cmd_evaluate, False),
                            ("baseline", cmd_baseline, False)):
        p = sub.add_parser(name)
        if extra:
            p.add_argument("--task-id", required=True)
        p.add_argument("--endpoint", default="http://127.0.0.1:8090")
        p.add_argument("--token", default="")
        p.add_argument("--model-label", default="CRADEL-INTELLIGENCE")
        p.add_argument("--mock", action="store_true", help="simulated model — reports are labelled")
        p.add_argument("--authorize", default=None, help="session token (required to execute)")
        p.add_argument("--require-approval", action="store_true")
        p.add_argument("--limit", type=int, default=None)
        p.add_argument("--no-resume", dest="resume", action="store_false")
        p.add_argument("--timeout-s", type=float, default=30.0)
        p.set_defaults(fn=fn)
    p = sub.add_parser("compare")
    p.add_argument("--baseline", required=True); p.add_argument("--candidate", required=True)
    p.set_defaults(fn=cmd_compare)
    p = sub.add_parser("report"); p.add_argument("--run-dir", required=True)
    p.set_defaults(fn=cmd_report)
    p = sub.add_parser("stop"); p.add_argument("--run-name", default="run-evaluate")
    p.set_defaults(fn=cmd_stop)
    sub.add_parser("smoke").set_defaults(fn=cmd_smoke)

    args = ap.parse_args(argv)
    try:
        return args.fn(args)
    except SessionNotAuthorised as exc:
        print(f"REFUSED: {exc}", file=sys.stderr)
        return 3
    except DeviceError as exc:
        print(f"DEVICE ERROR: {exc}", file=sys.stderr)
        return 4


if __name__ == "__main__":
    raise SystemExit(main())
