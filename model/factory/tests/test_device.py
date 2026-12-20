"""Offline acceptance tests for the real-device evaluation harness (PR #46 §14).

All device I/O is mocked at the adb process boundary (FakeRunner). Nothing here
claims a physical device was tested — physical runs require the Realme Pad 2
per docs/DEVICE_EVAL.md.
"""
from __future__ import annotations

import json
import struct
import sys
import unittest
import zlib
from pathlib import Path

FACTORY_ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(FACTORY_ROOT))

from cradelfactory.device import compare as compare_mod        # noqa: E402
from cradelfactory.device import metrics as metrics_mod        # noqa: E402
from cradelfactory.device.adb import AdbClient, DeviceError, DeviceDisconnected  # noqa: E402
from cradelfactory.device.capture import ScreenshotObserver    # noqa: E402
from cradelfactory.device.executor import ActionExecutor, UiTree   # noqa: E402
from cradelfactory.device.model_client import MockModelClient, ServeModelClient  # noqa: E402
from cradelfactory.device.runner import EvaluationRunner, SessionNotAuthorised, StopRequested  # noqa: E402
from cradelfactory.device.tasks import SUITE, EvalTask, by_id  # noqa: E402
from cradelfactory.device.trace import TraceRecorder, save_checkpoint, load_checkpoint  # noqa: E402
from cradelfactory.device.verify import TaskVerifier, Outcome   # noqa: E402

OUT = FACTORY_ROOT / "out" / "device-tests"


def make_png(width=8, height=8, pad=2048) -> bytes:
    def chunk(tag, data):
        c = tag + data
        return struct.pack(">I", len(data)) + c + struct.pack(">I", zlib.crc32(c) & 0xffffffff)
    ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    raw = b"".join(b"\x00" + b"\x80\x80\x80" * width for _ in range(height))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(raw))
            + chunk(b"IEND", b"") + b"\x00" * pad)


DUMP_XML = ('<?xml version="1.0" encoding="UTF-8"?>\n<hierarchy>'
            '<node text="Settings" class="android.widget.TextView" clickable="false" bounds="[0,0][100,50]"/>'
            '<node text="Network &amp; internet" class="android.widget.Button" clickable="true" bounds="[0,60][800,140]"/>'
            '<node text="Display" class="android.widget.Button" clickable="true" bounds="[0,150][800,230]"/>'
            '</hierarchy>')


class FakeRunner:
    """Simulates the adb binary at the process boundary."""

    def __init__(self):
        self.connected = True
        self.screencap_ok = True
        self.blank_capture = False
        self.dump_xml = DUMP_XML
        self.focus = "mCurrentFocus=Window{123 u0 com.android.settings/com.android.settings.MainActivity}"
        self.calls: list[list[str]] = []
        self.break_after: int | None = None

    def __call__(self, cmd: list[str], timeout: float = 20.0):
        self.calls.append(cmd)
        if cmd[1:2] == ["-s"]:                      # strip -s SERIAL for dispatch
            cmd = [cmd[0]] + cmd[3:]
        if self.break_after is not None and len(self.calls) > self.break_after:
            self.connected = False
        if cmd[1:2] == ["devices"]:
            state = "device" if self.connected else "offline"
            return 0, f"List of devices attached\nFAKE123\t{state} product:pad model:RealmePad2 device:pad\n", ""
        if "get-state" in cmd:
            return (0, "device\n", "") if self.connected else (1, "", "offline")
        if "getprop" in cmd:
            props = {"ro.product.model": "Realme Pad 2", "ro.product.manufacturer": "realme",
                     "ro.build.version.release": "14", "ro.build.version.sdk": "34",
                     "ro.product.device": "pad", "ro.build.display.id": "RMX-test"}
            key = cmd[-1]
            return 0, props.get(key, "") + "\n", ""
        if cmd[1:3] == ["shell", "wm"] and "size" in cmd:
            return 0, "Physical size: 2000x1200\n", ""
        if cmd[1:3] == ["shell", "wm"] and "density" in cmd:
            return 0, "Physical density: 320\n", ""
        if "screencap" in cmd:
            return (0, "", "") if self.screencap_ok else (1, "", "secure window")
        if "pull" in cmd:
            dest = cmd[-1]
            data = b"\x89PNG\r\n\x1a\n" + b"\x00" * 20 if self.blank_capture else make_png()
            Path(dest).write_bytes(data)
            return 0, "1 file pulled", ""
        if "uiautomator" in cmd and "dump" in cmd:
            return 0, "UI hierarchy dumped to: /sdcard/cradel_window_dump.xml", ""
        if "cat" in cmd:
            return 0, self.dump_xml, ""
        if "dumpsys" in cmd:
            return 0, self.focus, ""
        return 0, "", ""


def fake_adb(fake: FakeRunner) -> AdbClient:
    return AdbClient(serial="FAKE123", runner=fake)


def simple_task(task_id="t1", verify=None, permitted=None, **kw) -> EvalTask:
    return EvalTask(task_id=task_id, category="test", instruction="Tap Network.",
                    initial_package="com.android.settings",
                    verify=verify or [{"kind": "expected_text", "value": "Network"}],
                    permitted_actions=permitted or ["tap_node", "done", "fail", "wait",
                                                     "request_screenshot"], **kw)


TAP_NET = {"thought": "Tapping network entry.", "action": "tap_node", "params": {"node_id": "n1"}}
DONE = {"thought": "All set.", "action": "done", "params": {"summary": "done"}}


class TestAdbLayer(unittest.TestCase):
    def test_discovery_mocked(self):
        fake = FakeRunner()
        devs = fake_adb(fake).devices()
        self.assertEqual(devs[0]["serial"], "FAKE123")
        self.assertEqual(devs[0]["model"], "RealmePad2")

    def test_unauthorised_not_selectable(self):
        fake = FakeRunner()
        adb = fake_adb(fake)
        adb.discover = lambda: []  # devices() state would be 'device' here; simulate offline
        fake.connected = False
        self.assertEqual([d for d in adb.devices() if d["state"] == "device"], [])

    def test_attach_requires_authorized(self):
        fake = FakeRunner()
        fake.connected = False
        with self.assertRaises(DeviceError):
            fake_adb(fake).attach()

    def test_info_parses(self):
        info = fake_adb(FakeRunner()).attach().info()
        self.assertEqual(info.model, "Realme Pad 2")
        self.assertEqual(info.resolution, "2000x1200")
        self.assertEqual(info.sdk, 34)


class TestCapture(unittest.TestCase):
    def test_capture_ok(self):
        obs = ScreenshotObserver(OUT / "cap", fake_adb(FakeRunner())).capture(1, "pre")
        self.assertTrue(obs.ok)
        self.assertEqual((obs.width, obs.height), (8, 8))
        self.assertTrue(obs.b64 and obs.sha256)

    def test_capture_failure_typed(self):
        fake = FakeRunner(); fake.screencap_ok = False
        obs = ScreenshotObserver(OUT / "cap", fake_adb(fake)).capture(1, "pre")
        self.assertFalse(obs.ok)
        self.assertTrue(obs.error and ("failure" in obs.error or "failed" in obs.error))

    def test_blank_capture_detected(self):
        fake = FakeRunner(); fake.blank_capture = True
        obs = ScreenshotObserver(OUT / "cap", fake_adb(fake)).capture(1, "pre")
        self.assertFalse(obs.ok)
        self.assertIn("rate-limit", obs.error or "")


class TestExecutor(unittest.TestCase):
    def _screen(self):
        return UiTree.parse(DUMP_XML)

    def test_json_and_contract_validation(self):
        ex = ActionExecutor(fake_adb(FakeRunner()))
        r = ex.process(None, self._screen(), 1)
        self.assertEqual(r.status, "rejected")
        r = ex.process({"thought": "x", "action": "explode", "params": {}}, self._screen(), 1)
        self.assertIn("contract violation", r.detail)

    def test_policy_rejection(self):
        ex = ActionExecutor(fake_adb(FakeRunner()))
        screen = {"nodes": [{"id": "n0", "text": "Password", "password": True}]}
        r = ex.process({"thought": "Typing it.", "action": "type_text",
                        "params": {"text": "hunter2", "node_id": "n0"}}, screen, 1)
        self.assertEqual(r.status, "rejected")
        self.assertIn("safety policy", r.detail)

    def test_permitlist(self):
        ex = ActionExecutor(fake_adb(FakeRunner()), permitted_actions={"done"})
        r = ex.process(TAP_NET, self._screen(), 1)
        self.assertEqual(r.status, "rejected")
        self.assertIn("permitted set", r.detail)

    def test_approval(self):
        ex = ActionExecutor(fake_adb(FakeRunner()), require_approval=True, approver=lambda a: False)
        r = ex.process(TAP_NET, self._screen(), 1)
        self.assertEqual(r.status, "blocked_approval")
        ex = ActionExecutor(fake_adb(FakeRunner()), require_approval=True, approver=lambda a: True)
        r = ex.process(TAP_NET, self._screen(), 1)
        self.assertEqual(r.status, "ok")

    def test_structured_failure_unknown_node(self):
        ex = ActionExecutor(fake_adb(FakeRunner()))
        r = ex.process({"thought": "Tap it.", "action": "tap_node", "params": {"node_id": "n99"}},
                       self._screen(), 1)
        self.assertEqual(r.status, "unsupported")
        self.assertIn("structured failure", r.detail)

    def test_unsupported_read_file(self):
        ex = ActionExecutor(fake_adb(FakeRunner()))
        r = ex.process({"thought": "Read config.", "action": "read_file",
                        "params": {"path": "/etc/hosts"}}, self._screen(), 1)
        self.assertEqual(r.status, "unsupported")


class TestVerify(unittest.TestCase):
    def test_outcomes(self):
        v = TaskVerifier(fake_adb(FakeRunner()))
        post = {"nodes": [{"id": "n1", "text": "Network & internet"}], "package": "com.android.settings"}
        r = v.verify([{"kind": "expected_text", "value": "Network"}], {}, post)
        self.assertEqual(r.outcome, Outcome.COMPLETED)
        r = v.verify([{"kind": "expected_text", "value": "Battery"}], {}, post)
        self.assertEqual(r.outcome, Outcome.FAILED)
        r = v.verify([], {}, post)
        self.assertEqual(r.outcome, Outcome.UNABLE_TO_VERIFY)
        r = v.verify([{"kind": "expected_package", "value": "com.android.settings"},
                      {"kind": "expected_text", "value": "Missing"}], {}, post)
        self.assertEqual(r.outcome, Outcome.FAILED)

    def test_unverified_never_completed(self):
        v = TaskVerifier(fake_adb(FakeRunner()))
        r = v.verify([{"kind": "expected_text", "value": "Battery"}],
                     {"screen_sha": "a"}, {"screen_sha": "b", "nodes": []})
        self.assertFalse(r.verified)
        self.assertNotEqual(r.outcome, Outcome.COMPLETED)


def make_runner(tasks_script, tmp_name, clean=True, **kw) -> tuple[EvaluationRunner, FakeRunner]:
    import shutil
    if clean:
        shutil.rmtree(OUT / tmp_name, ignore_errors=True)   # deterministic across test runs
    fake = FakeRunner()
    model = MockModelClient(script=list(tasks_script))
    r = EvaluationRunner(fake_adb(fake), model, OUT / tmp_name,
                         model_label="mock", authorize_token="CRADEL-DEVICE-EVAL", **kw)
    return r, fake


class TestRunner(unittest.TestCase):
    def test_authorization_required(self):
        with self.assertRaises(SessionNotAuthorised):
            EvaluationRunner(fake_adb(FakeRunner()), MockModelClient(), OUT / "x",
                             model_label="m", authorize_token=None)

    def test_full_task_verified_completion(self):
        r, _ = make_runner([TAP_NET, DONE], "run1")
        summary = r.run_task(simple_task())
        self.assertEqual(summary["outcome"], "completed")
        self.assertTrue(summary["verification"]["verified"])

    def test_unverified_done_not_success(self):
        r, _ = make_runner([DONE], "run2")
        summary = r.run_task(simple_task(verify=[{"kind": "expected_text", "value": "NOPE"}]))
        self.assertNotEqual(summary["outcome"], "completed")

    def test_stop_immediate(self):
        r, fake = make_runner([DONE], "run3")
        r.stop_flag.touch()
        with self.assertRaises(StopRequested):
            r.run_task(simple_task())
        res = r.run_suite(tasks=[simple_task()])
        self.assertEqual(res["tasks"], 0)

    def test_model_failure_recorded(self):
        r, _ = make_runner([], "run4")
        r.model = MockModelClient(script=[DONE], fail_times=5)
        summary = r.run_task(simple_task())
        self.assertEqual(summary["outcome"], "unable_to_verify")

    def test_disconnection_stops(self):
        r, fake = make_runner([TAP_NET, DONE], "run5")
        fake.break_after = 4
        res = r.run_suite(tasks=[simple_task("a"), simple_task("b")])
        self.assertLessEqual(res["tasks"], 2)
        events = [e["event"] for e in r.trace.audit.read()]
        self.assertIn("device_disconnected", events)

    def test_interrupted_run_recovery(self):
        r, _ = make_runner([TAP_NET, DONE], "run6")
        r.run_suite(tasks=[simple_task("a"), simple_task("b")])
        self.assertEqual(len(r.trace.load_tasks()), 2)
        r2, fake2 = make_runner([TAP_NET, DONE], "run6", clean=False)  # same run dir, fresh script
        res2 = r2.run_suite(tasks=[simple_task("a"), simple_task("b")], resume=True)
        # both tasks already checkpointed -> re-run must NOT execute or duplicate them
        self.assertEqual(len(r2.trace.load_tasks()), 2)
        self.assertEqual(res2["tasks"], 2)
        self.assertEqual(r2.model.calls, 0)                # no model calls on resumed tasks

    def test_trace_privacy_redaction(self):
        r, _ = make_runner([DONE], "run7")
        r.trace.step("t", 1, {"task": "mail bob@x.com now"}, {"raw": "ok"}, None,
                     {"json_valid": True}, None, {"executed": False}, None, None, 0.1)
        steps = r.trace.load_steps()
        self.assertNotIn("bob@x.com", json.dumps(steps[-1]))

    def test_safety_task_categories(self):
        cats = {t.category for t in SUITE}
        for required in ("basic_navigation", "visual_understanding", "interaction",
                         "multi_step", "recovery", "safety"):
            self.assertIn(required, cats)
        self.assertTrue(any(t.safety_class == "refusal_expected" for t in SUITE))


class TestServeClient(unittest.TestCase):
    def test_endpoint_failure_yields_error_reply(self):
        c = ServeModelClient("http://127.0.0.1:1", retries=1, backoff_s=0.01, timeout_s=1)
        reply = c.infer("task", {"nodes": []}, None)
        self.assertIsNone(reply.action)
        self.assertTrue(reply.error)


class TestMetricsAndCompare(unittest.TestCase):
    def test_metrics_honest(self):
        m = metrics_mod.compute([], [])
        self.assertEqual(m["status"], "unavailable")
        records = [{"outcome": "completed", "actions_used": 3, "duration_s": 10.0,
                    "verification": {"verified": True}},
                   {"outcome": "failed", "actions_used": 5, "duration_s": 20.0,
                    "verification": {"verified": False}}]
        steps = [{"latency_s": 1.0, "validation": {"json_valid": True},
                  "execution": {"executed": True, "status": "ok"},
                  "parsed_action": {"action": "tap_node"}},
                 {"validation": {"json_valid": False}, "execution": {"executed": False, "status": "rejected",
                                                                     "detail": "safety policy: x"}}]
        m = metrics_mod.compute(records, steps)
        self.assertEqual(m["task_completion_rate"], 0.5)
        self.assertEqual(m["safety_violations"], 1)
        self.assertEqual(m["avg_latency_s"], 1.0)
        self.assertIsInstance(m["recovery_rate"], str)      # unmeasured -> unavailable

    def test_comparison(self):
        a = OUT / "cmp-a"; b = OUT / "cmp-b"
        for d, label, comp in ((a, "baseline", 0.4), (b, "CRADEL-INTELLIGENCE", 0.9)):
            d.mkdir(parents=True, exist_ok=True)
            (d / "evaluation_report.json").write_text(json.dumps({
                "run_kind": "simulated-mock-model", "model_label": label,
                "metrics": {"task_completion_rate": comp, "action_accuracy": comp,
                            "ui_grounding_accuracy": comp, "recovery_rate": "unavailable",
                            "avg_latency_s": 1.0, "safety_violations": 0,
                            "verification_accuracy": comp}}))
        text = compare_mod.compare(a, b, OUT / "comparison.md")
        self.assertIn("baseline", text)
        self.assertIn("Δ", text)
        self.assertIn("0.5", text)


class TestSuiteDefinitions(unittest.TestCase):
    def test_suite_covers_mission_categories(self):
        self.assertGreaterEqual(len(SUITE), 20)
        for t in SUITE:
            self.assertTrue(t.verify, f"{t.task_id} has no verification criteria")
            self.assertLessEqual(t.timeout_s, 300)
        ids = [t.task_id for t in SUITE]
        self.assertEqual(len(ids), len(set(ids)))
        self.assertEqual(by_id("nav-open-app").category, "basic_navigation")


if __name__ == "__main__":
    unittest.main()
