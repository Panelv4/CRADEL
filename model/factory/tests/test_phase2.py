"""Phase-2 acceptance tests — real-teacher readiness (offline-verifiable parts).

Run:  python3 -m unittest discover -s model/factory/tests -v
  or: make factory-test

Covers: scenario catalog integrity/determinism, teacher provenance + identity,
retry policy + error logging, per-example dataset integrity (SHA-256, quality,
safety, human_verified), split-leakage prevention, preprocessing verification,
checkpoint recovery, export validation, eval extensions, real-teacher
fail-closed behaviour, and regression tests for issues discovered in Phase 2:
  - history silently dropped from prompts (user_prompt history-cap argument)
  - small-sample balancer splitting a group across splits (leakage)
  - catalog hints violating the contract's thought-length rule
"""
from __future__ import annotations

import argparse
import hashlib
import json
import shutil
import sys
import unittest
from pathlib import Path

FACTORY_ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(FACTORY_ROOT))

from cradelfactory import catalog, contracts, distill, evaluate, export, generate  # noqa: E402
from cradelfactory import prep, teachers  # noqa: E402
from cradelfactory import cli  # noqa: E402
from cradelfactory.train import CheckpointManager  # noqa: E402

OUT = FACTORY_ROOT / "out" / "test-phase2"


def _pool():
    return teachers.TeacherPool([
        teachers.MockTeacher("teacher-a", "perception"),
        teachers.MockTeacher("teacher-b", "plan"),
        teachers.MockTeacher("teacher-c", "critic"),
    ])


def _fake_example(i: int, group: str = "g", category: str = "typing") -> dict:
    hint = {"thought": "Next step is clear.", "action": "wait", "params": {"ms": 100}}
    body = {"example_id": f"ex-{i}", "scenario_id": f"s-{i}", "group": group,
            "category": category, "platform": "android", "task": f"task {i}",
            "screen": {"package": "p", "app_label": "a", "nodes": []},
            "history": [], "action": hint, "expected_output": hint,
            "provenance": {"synthetic": True, "teachers": ["teacher-a", "teacher-b", "teacher-c"],
                           "teacher_identities": [], "responses": [],
                           "generation_settings": dict(teachers.GEN_SETTINGS),
                           "prompt_sha256": "0" * 64, "screen_sha256": "1" * 64,
                           "generated_at": "2026-12-20T00:00:00Z"},
            "quality": {"agreement": "2/2", "best_score": 0.9, "scores": {"teacher-b": 0.9}},
            "quality_score": 0.9, "safety_status": "pass",
            "validation": {"contract_valid": True, "safety_gate": "pass"},
            "needs_review": False, "human_verified": False, "review_reasons": []}
    body["sha256"] = hashlib.sha256(
        json.dumps(body, sort_keys=True, ensure_ascii=False).encode()).hexdigest()
    return body


class TestCatalog(unittest.TestCase):
    """Scenario catalog: deterministic, contract-valid, mission coverage."""

    def test_catalog_deterministic_and_contract_valid(self):
        a = catalog.build_catalog(300, seed=5)
        b = catalog.build_catalog(300, seed=5)
        self.assertEqual([s["id"] for s in a], [s["id"] for s in b])
        self.assertEqual(a[-1]["hint"], b[-1]["hint"])
        for s in a:
            self.assertEqual(contracts.validate_action(s["hint"]), [],
                             f"invalid hint in {s['id']}")

    def test_catalog_covers_mission_areas(self):
        sc = catalog.build_catalog(1000)
        self.assertGreaterEqual(len(sc), 1000)
        cats = {s["category"] for s in sc}
        for c in catalog.CATEGORY_DESCRIPTIONS:
            self.assertIn(c, cats)

    def test_every_scenario_group_tagged(self):
        for s in catalog.build_catalog(120):
            self.assertTrue(s.get("group"))


class TestRetryPolicy(unittest.TestCase):
    def test_bounded_retries_logged(self):
        t = teachers.MockTeacher("teacher-x", "critic", style="garbage")
        screen = {"package": "p", "app_label": "a", "nodes": []}
        resp, attempts, errs = teachers.generate_with_retry(t, "t", screen, [], attempts=3)
        self.assertEqual(attempts, 3)
        self.assertEqual(len(errs), 3)
        self.assertTrue(resp.errors)

    def test_single_attempt_when_clean(self):
        t = teachers.MockTeacher("teacher-x", "critic",
                                 preset={"thought": "Next step is clear.",
                                         "action": "wait", "params": {"ms": 100}})
        resp, attempts, errs = teachers.generate_with_retry(
            t, "t", {"package": "p", "app_label": "a", "nodes": []}, [])
        self.assertEqual(attempts, 1)
        self.assertEqual(errs, [])
        self.assertFalse(resp.errors)


class TestGenerationProvenance(unittest.TestCase):
    """Per-example provenance, identity, integrity hash, honest labels."""

    @classmethod
    def setUpClass(cls):
        cls.out = OUT / "gen"
        if cls.out.exists():
            shutil.rmtree(cls.out)
        cls.scenarios = catalog.build_catalog(60, seed=11)[:40]
        cls.summary = generate.run_generation(cls.scenarios, _pool(), cls.out)
        cls.examples = [json.loads(l) for l in (cls.out / "examples.jsonl").read_text().splitlines()
                        if l.strip()]

    def test_required_fields_unique_and_unverified(self):
        self.assertGreater(len(self.examples), 10)
        seen = set()
        for e in self.examples:
            for k in ("example_id", "task", "category", "action", "expected_output",
                      "quality_score", "safety_status", "sha256", "human_verified",
                      "group", "provenance"):
                self.assertIn(k, e)
            self.assertNotIn(e["example_id"], seen)
            seen.add(e["example_id"])
            self.assertEqual(e["expected_output"], e["action"])
            self.assertFalse(e["human_verified"])
            self.assertIn(e["safety_status"], ("pass", "flagged"))
            self.assertIsInstance(e["quality_score"], float)

    def test_sha256_integrity_recomputes(self):
        for e in self.examples:
            body = {k: v for k, v in e.items() if k != "sha256"}
            digest = hashlib.sha256(
                json.dumps(body, sort_keys=True, ensure_ascii=False).encode()).hexdigest()
            self.assertEqual(digest, e["sha256"])

    def test_teacher_identity_records_version_and_backend(self):
        for e in self.examples:
            p = e["provenance"]
            self.assertTrue(p["synthetic"])
            self.assertEqual(len(p["teacher_identities"]), 3)
            for ident in p["teacher_identities"]:
                self.assertEqual(ident["backend"], "mock")     # honest, never "real"
                self.assertTrue(ident["model_id"])
                self.assertTrue(ident["model_revision"])
                self.assertIn("generation", ident)
            self.assertEqual(p["generation_settings"]["seed"], teachers.GEN_SETTINGS["seed"])
            self.assertFalse(p["generation_settings"]["do_sample"])
            self.assertEqual(len(p["prompt_sha256"]), 64)
            self.assertEqual(len(p["screen_sha256"]), 64)
            self.assertIn("generated_at", p)

    def test_errors_jsonl_written_for_retries(self):
        out = OUT / "gen-errs"
        if out.exists():
            shutil.rmtree(out)
        pool = teachers.TeacherPool([
            teachers.MockTeacher("teacher-a", "perception", style="garbage"),
            teachers.MockTeacher("teacher-b", "plan"),
            teachers.MockTeacher("teacher-c", "critic")])
        generate.run_generation(catalog.build_catalog(4, seed=3)[:3], pool, out)
        el = out / "errors.jsonl"
        self.assertTrue(el.exists())
        rows = [json.loads(l) for l in el.read_text().splitlines() if l.strip()]
        self.assertGreaterEqual(len(rows), 3)
        self.assertIn("attempt", rows[0])
        self.assertIn("errors", rows[0])

    def test_min_quality_rejects(self):
        out = OUT / "gen-quality"
        if out.exists():
            shutil.rmtree(out)
        summary = generate.run_generation(catalog.build_catalog(8, seed=13)[:5], _pool(), out,
                                          min_quality=1.1)   # nothing can pass
        self.assertEqual(summary["generated"], 0)
        self.assertEqual(summary["quality_filtered"], 5)


class TestDatasetIntegrityAndLeakage(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.out = OUT / "ds"
        if cls.out.exists():
            shutil.rmtree(cls.out)
        scenarios = catalog.build_catalog(150, seed=23)[:120]
        generate.run_generation(scenarios, _pool(), cls.out)
        cls.examples = [json.loads(l) for l in (cls.out / "examples.jsonl").read_text().splitlines()
                        if l.strip()]
        cls.manifest = distill.build_dataset(cls.examples, cls.out / "datasets",
                                             version=1, seed=23)
        cls.root = cls.out / "datasets" / "v1"

    def test_manifest_integrity(self):
        integ = self.manifest["integrity"]
        self.assertEqual(integ["examples_missing_sha256"], 0)
        self.assertEqual(integ["human_verified_true"], 0)
        for finfo in self.manifest["files"].values():
            p = Path(finfo["path"])
            self.assertTrue(p.exists())
            self.assertEqual(hashlib.sha256(p.read_bytes()).hexdigest(), finfo["sha256"])

    def test_no_split_leakage(self):
        self.assertTrue(self.manifest["leakage_check"]["ok"])
        groups: dict[str, set] = {}
        for name in ("train", "val", "test"):
            p = self.root / f"{name}.jsonl"
            for line in p.read_text().splitlines():
                if not line.strip():
                    continue
                eid = json.loads(line)["episode_id"]
                g = self.manifest["record_meta"][eid]["group"]
                groups.setdefault(g, set()).add(name)
        self.assertGreater(len(groups), 1)
        for g, where in groups.items():
            self.assertEqual(len(where), 1, f"group {g} leaked into {where}")

    def test_record_meta_complete(self):
        self.assertEqual(len(self.manifest["record_meta"]), self.manifest["examples_used"])
        for m in self.manifest["record_meta"].values():
            for k in ("example_id", "group", "category", "quality_score",
                      "safety_status", "sha256", "human_verified"):
                self.assertIn(k, m)
            self.assertFalse(m["human_verified"])

    def test_balancer_moves_whole_group(self):
        # regression: tiny one-group sample — balancing must move the WHOLE group
        exs = [_fake_example(i, group="tiny-group") for i in range(3)]
        d = OUT / "balancer"
        if d.exists():
            shutil.rmtree(d)
        m = distill.build_dataset(exs, d, version=1, seed=1)
        where: dict[str, set] = {}
        total = 0
        for name, finfo in m["files"].items():
            total += finfo["records"]
            for line in Path(finfo["path"]).read_text().splitlines():
                if line.strip():
                    eid = json.loads(line)["episode_id"]
                    where.setdefault(m["record_meta"][eid]["group"], set()).add(name)
        self.assertEqual(total, 3)
        self.assertTrue(all(len(s) == 1 for s in where.values()))
        self.assertTrue(m["leakage_check"]["ok"])
        if m["small_sample_balanced"]:
            self.assertEqual(m["small_sample_balanced"][0]["records_moved"], 3)

    def test_flagged_gate_and_rescue(self):
        flagged = dict(self.examples[0])
        flagged["needs_review"] = True
        plain = self.examples[-1]
        d = OUT / "gate"
        if d.exists():
            shutil.rmtree(d)
        m1 = distill.build_dataset([flagged, plain], d, version=1)
        self.assertEqual(m1["skipped"]["needs_review_unapproved"], 1)
        self.assertEqual(m1["examples_used"], 1)
        m2 = distill.build_dataset([flagged, plain], d, version=2,
                                   approved_ids={flagged["example_id"]})
        self.assertEqual(m2["skipped"]["needs_review_unapproved"], 0)
        self.assertEqual(m2["examples_used"], 2)


class TestHistoryRegression(unittest.TestCase):
    """Discovered issue: user_prompt's history-cap argument silently dropped
    history from SFT prompts. Records must render every history step."""

    def test_history_rendered_in_prompt(self):
        hist = [{"action": {"action": "scroll", "params": {"direction": "down"}},
                 "result": {"status": "changed", "note": "scrolled"}}]
        ex = {"example_id": "h1", "task": "continue", "platform": "android",
              "category": "long_context",
              "screen": {"package": "p", "app_label": "a", "nodes": []},
              "history": hist,
              "action": {"thought": "Next step is clear.", "action": "wait", "params": {"ms": 1}},
              "provenance": {"synthetic": True}}
        rec = distill.to_sft_record(ex)
        user = rec["messages"][1]["content"]
        self.assertIn("1. scroll(direction=down) -> scrolled [changed]", user)

    def test_no_history_unchanged_format(self):
        ex = {"example_id": "h2", "task": "t", "platform": "android", "category": "typing",
              "screen": {"package": "p", "app_label": "a", "nodes": []},
              "action": {"thought": "Next step is clear.", "action": "wait", "params": {"ms": 1}},
              "provenance": {"synthetic": True}}
        rec = distill.to_sft_record(ex)
        self.assertIn("step 1 of 1", rec["messages"][1]["content"])


class TestPrepVerification(unittest.TestCase):
    def _rec(self, task: str = "short task") -> dict:
        return distill.to_sft_record({
            "example_id": "p1", "task": task, "platform": "android", "category": "typing",
            "screen": {"package": "p", "app_label": "a", "nodes": []},
            "action": {"thought": "Next step is clear.", "action": "wait", "params": {"ms": 1}},
            "provenance": {"synthetic": True}})

    def test_overlong_detected_with_honest_method(self):
        report = prep.verify_dataset([self._rec(), self._rec("x" * 50000)], max_seq_len=8192)
        self.assertEqual(report["overlong_count"], 1)
        self.assertEqual(report["length_method"], "approximate-chars-4")
        self.assertFalse(report["ok"])

    def test_label_masking_check(self):
        good = self._rec()
        self.assertTrue(prep.assistant_label_check(good)["labels_masked_prefix"])
        bad = dict(good)
        bad["messages"] = [good["messages"][1], good["messages"][0], good["messages"][2]]
        self.assertFalse(prep.assistant_label_check(bad)["labels_masked_prefix"])

    def test_tokenizer_compat_never_fakes_verification(self):
        res = prep.check_tokenizer_compat("student-x", ["teacher-y"])
        self.assertEqual(res["verdict"], "offline-unverified")
        for row in res["rows"]:
            self.assertEqual(row["status"], "offline-unverified")
            self.assertIsNone(row["vocab_size"])

    def test_batch_shape(self):
        res = prep.batch_shape([self._rec() for _ in range(5)], batch_size=2, max_seq_len=8192)
        self.assertTrue(res["ok"])
        self.assertEqual(res["full_batches"], 2)
        self.assertEqual(res["last_batch_records"], 1)


class TestCheckpointRecovery(unittest.TestCase):
    def test_save_resume_rotate(self):
        d = OUT / "ckpt"
        if d.exists():
            shutil.rmtree(d)
        cm = CheckpointManager(d, keep=2)
        cm.save(10, {"loss": 1.0})
        cm.save(20, {"loss": 0.8})
        cm.save(30, {"loss": 0.6})
        self.assertEqual(cm.latest_step(), 30)
        st = cm.resume_state()
        self.assertEqual(st["step"], 30)
        self.assertEqual(st["loss"], 0.6)
        cm.save(40, {"loss": 0.5})
        self.assertFalse((d / "checkpoint-000010").exists())   # rotation keep=2
        self.assertTrue((d / "checkpoint-000030").exists())
        self.assertTrue((d / "checkpoint-000040").exists())
        self.assertEqual(cm.resume_state()["step"], 40)


class TestEvaluateExtensions(unittest.TestCase):
    def test_exact_match_and_by_category(self):
        golds = [{"episode_id": f"e{i}", "step_index": 0, "category": cat,
                  "gold": {"thought": "Next step is clear.", "action": "tap_node",
                           "params": {"node_id": "n1"}}}
                 for i, cat in enumerate(["typing", "typing", "safety_refusal"])]
        rep = evaluate.evaluate_records(evaluate.simulate(golds, "perfect"), name="perfect")
        self.assertEqual(rep["exact_match"], 1.0)
        self.assertIn("by_category", rep)
        self.assertEqual(rep["by_category"]["typing"]["n"], 2)
        self.assertEqual(rep["by_category"]["typing"]["exact_match"], 1.0)
        noisy = evaluate.evaluate_records(evaluate.simulate(golds, "noisy", seed=2), name="noisy")
        self.assertLessEqual(noisy["exact_match"], 1.0)
        self.assertGreaterEqual(noisy["exact_match"], 0.0)


class TestExportValidation(unittest.TestCase):
    def test_bundle_sha256sums_and_reproduce(self):
        d = OUT / "export"
        if d.exists():
            shutil.rmtree(d)
        res = export.export_bundle(d, version="0.9.0-test")
        bundle = Path(res["bundle"])
        self.assertTrue((bundle / "SHA256SUMS").exists())
        self.assertTrue((bundle / "REPRODUCE.md").exists())
        lines = [l for l in (bundle / "SHA256SUMS").read_text().splitlines() if l.strip()]
        self.assertGreater(len(lines), 5)
        for line in lines:
            digest, rel = line.split("  ", 1)
            self.assertEqual(hashlib.sha256((bundle / rel).read_bytes()).hexdigest(), digest)
        rep = (bundle / "REPRODUCE.md").read_text()
        self.assertIn("sha256sum -c SHA256SUMS", rep)
        self.assertIn("PILOT", rep)
        self.assertIn("PENDING-GPU", rep)

    def test_no_fabricated_weights(self):
        d = OUT / "export2"
        if d.exists():
            shutil.rmtree(d)
        res = export.export_bundle(d, version="0.9.1-test")
        vi = res["version_info"]
        self.assertIn("PENDING-GPU", vi["weights_status"])
        self.assertIsNone(vi["weights_path"])


class TestRealTeacherFailClosed(unittest.TestCase):
    def test_real_pool_never_silently_substitutes_mocks(self):
        # invariant in BOTH environment states: `--teachers real` either
        # hard-fails without the training stack (exit 2) or returns REAL
        # transformers-backed teachers - it NEVER returns mock teachers.
        import importlib
        saved = {m: sys.modules.get(m) for m in ("torch", "transformers")}
        try:
            sys.modules["torch"] = None        # force ImportError on `import torch`
            sys.modules["transformers"] = None
            with self.assertRaises(SystemExit) as cm:
                cli._pool_real()
            self.assertEqual(cm.exception.code, 2)
        finally:
            for m, mod in saved.items():
                if mod is None:
                    sys.modules.pop(m, None)
                else:
                    sys.modules[m] = mod
        try:
            importlib.import_module("torch")
            importlib.import_module("transformers")
            pool = cli._pool_real()            # stack present -> REAL teachers only
            for t in pool.teachers:
                self.assertEqual(t.backend, "transformers")
                self.assertNotEqual(type(t).__name__, "MockTeacher")
        except ImportError:
            pass                               # no stack -> exit-2 path above is the proof
class TestCanonicalRecipeDefaults(unittest.TestCase):
    """Regression (Phase-3 ground truth): bare `dataset` invocations (smoke,
    make factory-dataset, empty-Namespace callers) must reproduce the canonical
    recipe — smoke previously rebuilt out/dataset at implicit defaults (1000 /
    min_quality 0.0), silently diverging from documented evidence."""

    def test_bare_invocation_reproduces_canonical_recipe(self):
        out = OUT / "defaults"
        if out.exists():
            shutil.rmtree(out)
        rc = cli.cmd_dataset(argparse.Namespace(teachers="mock", out=str(out)))
        self.assertEqual(rc, 0)
        s = json.loads((out / "generation_summary.json").read_text())
        self.assertEqual(s["catalog"]["target"], 1200)
        self.assertEqual(s["catalog"]["seed"], 1337)
        self.assertEqual(s["min_quality"], 0.6)
        self.assertEqual(s["generated"], 1200)
        self.assertEqual(s["needs_review"], 110)   # 108 safety + 2 base flags
        self.assertEqual(s["rejected"], 0)


if __name__ == "__main__":
    unittest.main()
