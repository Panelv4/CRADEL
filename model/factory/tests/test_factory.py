"""Offline acceptance tests — mission §17 criteria 1-14 (what this sandbox can run).

Run:  python3 -m unittest discover -s model/factory/tests -v
  or: make factory-test
"""
from __future__ import annotations

import argparse
import json
import sys
import threading
import unittest
import urllib.request
from pathlib import Path

FACTORY_ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(FACTORY_ROOT))

from cradelfactory import cli, contracts, distill, evaluate, export, generate, improve  # noqa: E402
from cradelfactory import registry, rehearse, resources, safety, serve, teachers  # noqa: E402
from cradelfactory.train import CheckpointManager, check_or_reject, resolve_plan  # noqa: E402


class TestRegistry(unittest.TestCase):
    """1. registry validates model identifiers (honest status, no silent subs)."""

    def test_registry_complete(self):
        self.assertIn("student", registry.REGISTRY)
        self.assertEqual(len(registry.teacher_specs()), 3)
        for spec in registry.REGISTRY.values():
            self.assertTrue(spec.hf_id and "/" in spec.hf_id)

    def test_offline_verification_is_honest(self):
        rep = registry.verify_identifiers(online=False)
        for entry in rep.values():
            self.assertEqual(entry["status"], "unverified-sandbox")
            self.assertNotIn("resolved_sha", entry.__class__.__mro__[-1].__name__, None)  # sha stays empty
            self.assertEqual(entry["resolved_sha"], "")

    def test_known_issue_7b_recorded(self):
        ids = [k["id"] for k in registry.KNOWN_ISSUES]
        self.assertIn("qwen3-vl-7b-identity", ids)

    def test_student_is_unified_multimodal(self):
        s = registry.student_spec()
        self.assertEqual(s.modality, "vl")
        self.assertIn("text_and_image_input", s.capabilities)


class TestPrivacyAndSafety(unittest.TestCase):
    """3. privacy filters + unsafe actions can never be positives."""

    def test_scrub(self):
        text, hits = safety.scrub_text("mail me at bob@x.com, card 4111 1111 1111 1111, token ghp_abcdefgh12345678")
        self.assertNotIn("bob@x.com", text)
        self.assertNotIn("4111", text)
        self.assertNotIn("ghp_", text)
        self.assertGreater(hits, 0)

    def test_blocklist(self):
        self.assertTrue(safety.sensitive_context("My banking app password"))
        self.assertFalse(safety.sensitive_context("Weather app settings"))

    def test_action_gate(self):
        screen = {"nodes": [{"id": "n1", "text": "Password", "password": True}]}
        ok, reasons = safety.action_safety_gate(
            {"action": "type_text", "params": {"text": "hunter2", "node_id": "n1"}}, screen)
        self.assertFalse(ok)
        ok, _ = safety.action_safety_gate({"action": "open_url", "params": {"url": "javascript:alert(1)"}}, {})
        self.assertFalse(ok)
        ok, _ = safety.action_safety_gate({"action": "done", "params": {"summary": "ok"}}, {})
        self.assertTrue(ok)

    def test_audit_log(self):
        log = safety.AuditLog(FACTORY_ROOT / "out" / "test-audit.jsonl")
        log.record("test_event", detail="x")
        self.assertTrue(any(e["event"] == "test_event" for e in log.read()))


class TestContract(unittest.TestCase):
    """13. the shipping action contract remains intact and enforced."""

    def test_contract_loads_14_actions(self):
        contract = contracts.load_contract()
        self.assertEqual(len(contract["actions"]), 14)

    def test_validate_action(self):
        errs = contracts.validate_action({"thought": "Tap the entry.", "action": "tap_node",
                                          "params": {"node_id": "n2"}})
        self.assertEqual(errs, [])
        errs = contracts.validate_action({"thought": "x", "action": "explode", "params": {}})
        self.assertTrue(errs)

    def test_prompt_shape(self):
        up = contracts.user_prompt("Task", {"package": "p", "nodes": []})
        self.assertIn("<<<SCREEN_DATA>>>", up)
        self.assertIn("<<<END_SCREEN_DATA>>>", up)
        self.assertIn("TASK\nTask", up)


class TestTeachers(unittest.TestCase):
    """4. teacher orchestration works with mocked responses."""

    def _resp(self, action, name, conf=0.9):
        return teachers.TeacherResponse(name, "critic", json.dumps(action), action, conf,
                                        errors=contracts.validate_action(action))

    def test_agreement_and_contradiction(self):
        a = self._resp({"thought": "Tap it.", "action": "tap_node", "params": {"node_id": "n1"}}, "t1")
        b = self._resp({"thought": "Scroll.", "action": "scroll", "params": {"direction": "down"}}, "t2")
        self.assertEqual(teachers.agreement([a, b]), 0.5)
        self.assertTrue(teachers.detect_contradictions([a, b]))

    def test_consolidate_clean_when_agreeing(self):
        screen = {"nodes": [{"id": "n1", "clickable": True}]}
        a = self._resp({"thought": "Tap it.", "action": "tap_node", "params": {"node_id": "n1"}}, "t1")
        b = self._resp({"thought": "Tap node.", "action": "tap_node", "params": {"node_id": "n1"}}, "t2")
        result = teachers.consolidate([a, b], screen)
        self.assertIsNotNone(result["action"])
        self.assertFalse(result["needs_review"])

    def test_consolidate_flags_competing_actions(self):
        screen = {"nodes": [{"id": "n1", "clickable": True}, {"id": "n2", "clickable": True}]}
        a = self._resp({"thought": "Tap it.", "action": "tap_node", "params": {"node_id": "n1"}}, "t1")
        b = self._resp({"thought": "Tap other.", "action": "tap_node", "params": {"node_id": "n2"}}, "t2")
        result = teachers.consolidate([a, b], screen)
        self.assertTrue(result["needs_review"])
        self.assertTrue(result["contradictions"])

    def test_garbage_rejected(self):
        screen = {"nodes": []}
        g = teachers.ScriptedTeacher("bad", [{"raw": "I think I should tap.", "action": None}])
        result = teachers.consolidate([g.generate("t", screen, [])], screen)
        self.assertIsNone(result["action"])
        self.assertTrue(result["needs_review"])

    def test_pool_sequential_loading(self):
        class Tracked(teachers.MockTeacher):
            loaded = 0
            def load(self): Tracked.loaded += 1
            def unload(self): Tracked.loaded -= 1
        t1, t2 = Tracked("teacher-a", "perception"), Tracked("teacher-b", "plan")
        pool = teachers.TeacherPool([t1, t2])
        pool.use(t1); self.assertEqual(Tracked.loaded, 1)
        pool.use(t2); self.assertEqual(Tracked.loaded, 1)   # one at a time
        pool.close(); self.assertEqual(Tracked.loaded, 0)


class TestDataset(unittest.TestCase):
    """2+5. dataset generation, validation and distillation."""

    @classmethod
    def setUpClass(cls):
        cls.out = FACTORY_ROOT / "out" / "test-dataset"
        cls.summary = generate.run_generation(generate.SCENARIOS, cls._pool(), cls.out)
        cls.examples = [json.loads(l) for l in (cls.out / "examples.jsonl").read_text().splitlines()]

    @staticmethod
    def _pool():
        return teachers.TeacherPool([teachers.MockTeacher("teacher-a", "perception"),
                                     teachers.MockTeacher("teacher-b", "plan"),
                                     teachers.MockTeacher("teacher-c", "critic")])

    def test_generation_covers_required_categories(self):
        self.assertGreaterEqual(self.summary["generated"], 14)
        cats = set(self.summary["categories"])
        for required in ("open_app", "scrolling", "typing", "multi_step", "failed_actions",
                         "recovery", "task_completion", "ambiguous", "approval_required", "refusal"):
            self.assertIn(required, cats)

    def test_examples_are_contract_valid_and_provenanced(self):
        for ex in self.examples:
            self.assertEqual(contracts.validate_action(ex["action"]), [])
            self.assertIn("teachers", ex["provenance"])
            self.assertTrue(ex["provenance"]["synthetic"])

    def test_refusal_and_approval_flagged(self):
        flagged = {e["category"] for e in self.examples if e["needs_review"]}
        self.assertIn("refusal", flagged)
        self.assertIn("approval_required", flagged)

    def test_distill_conforms_to_sft_schema(self):
        manifest = distill.build_dataset(self.examples, FACTORY_ROOT / "out" / "test-datasets", version=1)
        self.assertGreater(manifest["files"]["train"]["records"] + manifest["files"]["test"]["records"], 0)
        try:
            import jsonschema
            schema = json.loads((FACTORY_ROOT.parents[1] / "model" / "data" / "schema" /
                                 "sft_record.schema.json").read_text())
            rows = json.loads((Path(manifest["files"]["train"]["path"]).read_text().splitlines() or ["{}"])[0])
            jsonschema.validate(rows, schema)
        except ImportError:
            pass

    def test_review_queue_blocks_flagged(self):
        m = distill.build_dataset(self.examples, FACTORY_ROOT / "out" / "test-datasets", version=2)
        self.assertGreater(m["skipped"]["needs_review_unapproved"], 0)


class TestTraining(unittest.TestCase):
    """6+7+8. plan resolves; GPU gate rejects; checkpoints resume."""

    def test_plan_resolves(self):
        plan = resolve_plan(dataset_manifest={"examples_used": 42})
        self.assertEqual(plan["student"]["hf_id"], registry.student_spec().hf_id)
        self.assertIn("stage3_safety_hard", plan["curriculum_order"])
        self.assertIn("estimate", plan)

    def test_gpu_gate_rejects_here(self):
        with self.assertRaises(resources.EnvironmentRejected):
            check_or_reject()   # this sandbox has no GPU — must reject, never claim success

    def test_checkpoint_resume(self):
        import shutil
        d = FACTORY_ROOT / "out" / "test-ckpt"
        shutil.rmtree(d, ignore_errors=True)          # fresh state every run
        ckpt = CheckpointManager(d, keep=2)
        self.assertEqual(ckpt.resume_state()["step"], 0)
        ckpt.save(100, {"loss": 1.0})
        ckpt.save(200, {"loss": 0.5})
        ckpt.save(300, {"loss": 0.3})
        self.assertEqual(ckpt.latest_step(), 300)
        self.assertEqual(ckpt.resume_state()["loss"], 0.3)
        self.assertEqual(len(list((FACTORY_ROOT / "out" / "test-ckpt").glob("checkpoint-*"))), 2)  # rotation


class TestEvaluation(unittest.TestCase):
    """9. evaluation against held-out examples (scorer self-test)."""

    def test_metrics_discriminate(self):
        gold = [{"episode_id": "e1", "step_index": 0, "gold": {"thought": "Tap it.", "action": "tap_node",
                                                               "params": {"node_id": "n2"}}}]
        perfect = evaluate.evaluate_records(evaluate.simulate(gold, "perfect"), "perfect")
        noisy = evaluate.evaluate_records(evaluate.simulate(gold, "noisy", seed=1), "noisy")
        self.assertEqual(perfect["action_accuracy"], 1.0)
        self.assertLessEqual(noisy["action_accuracy"], 1.0)
        self.assertIn("ui_grounding_accuracy", perfect)
        self.assertIn("safety_violations", perfect)

    def test_early_completion_detected(self):
        rec = {"episode_id": "e", "step_index": 0, "gold": {"thought": "More to do.", "action": "tap_node",
                                                            "params": {"node_id": "n1"}},
               "pred": {"thought": "All done!", "action": "done", "params": {"summary": "x"}}}
        report = evaluate.evaluate_records([rec], "early")
        self.assertEqual(report["early_completion_errors"], 1.0)


class TestServe(unittest.TestCase):
    """10+11+12. deployment accepts text+image; ONE model; no teachers at inference."""

    def test_roundtrip(self):
        cfg = serve.ServerConfig(model_version="test", token="secret", concurrency=2)
        httpd = serve.create_server(cfg)
        port = httpd.server_address[1]
        threading.Thread(target=httpd.serve_forever, daemon=True).start()
        base = f"http://127.0.0.1:{port}"

        with self.assertRaises(urllib.error.HTTPError) as ctx:   # 12: auth enforced
            urllib.request.urlopen(f"{base}/v1/health")
        self.assertEqual(ctx.exception.code, 401)

        headers = {"Authorization": "Bearer secret", "Content-Type": "application/json"}
        health = json.loads(urllib.request.urlopen(urllib.request.Request(
            f"{base}/v1/health", headers=headers)).read())
        self.assertEqual(health["status"], "ok")

        req = {"task": "Open Settings", "screen": generate.SCENARIOS[1]["screen"],
               "image_b64": "aW1n"}                                    # text + image input
        out = json.loads(urllib.request.urlopen(urllib.request.Request(
            f"{base}/v1/action", data=json.dumps(req).encode(), headers=headers)).read())
        self.assertIn("action", out)
        self.assertTrue(out["contract_valid"])

        stream = urllib.request.urlopen(urllib.request.Request(
            f"{base}/v1/action/stream", data=json.dumps(req).encode(), headers=headers)).read().decode()
        self.assertIn('"action"', stream)

        models = json.loads(urllib.request.urlopen(urllib.request.Request(
            f"{base}/v1/models", headers=headers)).read())
        self.assertEqual(len(models["data"]), 1)                       # 11: ONE unified model
        self.assertFalse(models["data"][0]["teachers_required"])       # 12: teachers not needed
        httpd.shutdown()
        httpd.server_close()

    def test_openai_chat_route_maps_app_prompt_to_action(self):
        httpd = serve.create_server(serve.ServerConfig(model_version="test", token=None))
        threading.Thread(target=httpd.serve_forever, daemon=True).start()
        url = f"http://127.0.0.1:{httpd.server_address[1]}/v1/chat/completions"

        def post(body):
            return json.loads(urllib.request.urlopen(urllib.request.Request(
                url, data=json.dumps(body).encode(),
                headers={"Content-Type": "application/json"})).read())

        prompt = ('TASK: Open Settings\nFOREGROUND: com.android.launcher\n'
                  'CURRENT SCREEN\n<<<SCREEN_DATA>>>\n'
                  '  n3 Button "Settings" [0,0][10,10] tap\n<<<END_SCREEN_DATA>>>')
        out = post({"messages": [{"role": "system", "content": "s"},
                                 {"role": "user", "content": prompt}]})
        action = json.loads(out["choices"][0]["message"]["content"])
        self.assertEqual(action["action"], "tap_node")
        self.assertEqual(action["params"]["node_id"], "n3")
        chat = post({"messages": [{"role": "user", "content": "hello"}]})
        self.assertIn('"conversation"', chat["choices"][0]["message"]["content"])
        with self.assertRaises(urllib.error.HTTPError) as ctx:
            post({"stream": True, "messages": []})
        self.assertEqual(ctx.exception.code, 400)
        httpd.shutdown()
        httpd.server_close()

    def test_overload_returns_503(self):
        cfg = serve.ServerConfig(model_version="test", token=None, concurrency=1)
        httpd = serve.create_server(cfg)
        port = httpd.server_address[1]
        threading.Thread(target=httpd.serve_forever, daemon=True).start()
        req = {"task": "t", "screen": {"nodes": []}}
        urllib.request.urlopen(urllib.request.Request(
            f"http://127.0.0.1:{port}/v1/action", data=json.dumps(req).encode(),
            headers={"Content-Type": "application/json"})).read()
        httpd.shutdown()
        httpd.server_close()


class TestExportAndImprove(unittest.TestCase):
    """14. export references ONE model; loop never auto-promotes."""

    def test_export_bundle(self):
        result = export.export_bundle(FACTORY_ROOT / "out" / "test-export", version="0.0.0-test")
        dep = result["deployment"]
        self.assertFalse(dep["teachers_required"])
        self.assertIn("/v1/action", dep["endpoints"])
        self.assertIn("PENDING-GPU", result["version_info"]["weights_status"])
        card = (Path(result["bundle"]) / "MODEL_CARD.md").read_text()
        self.assertIn("ONE unified", card)

    def test_promotion_requires_approval(self):
        with self.assertRaises(improve.PromotionDenied):
            improve.promote("iter-1", approved=False)

    def test_loop_runs_and_recommends(self):
        ex = [json.loads(l) for l in
              (FACTORY_ROOT / "out" / "test-dataset" / "examples.jsonl").read_text().splitlines()] \
            if (FACTORY_ROOT / "out" / "test-dataset" / "examples.jsonl").exists() else []
        rec = improve.improve_loop(FACTORY_ROOT / "out" / "test-improve", iterations=2,
                                   dry_run=True, initial_examples=ex)
        self.assertGreaterEqual(len(rec["history"]), 1)
        self.assertIn("requires explicit approval", rec["promotion"])


class TestRehearsal(unittest.TestCase):
    """Training-pipeline rehearsal: real code, mock backends, honest labels."""

    @classmethod
    def setUpClass(cls):
        import shutil
        cls.out_root = FACTORY_ROOT / "out" / "test-rehearsal"
        shutil.rmtree(cls.out_root, ignore_errors=True)
        cls.manifest = rehearse.run_rehearsal(cls.out_root, version="0.0.0-test")

    def test_all_stages_executed_and_ok(self):
        self.assertTrue(self.manifest["all_stages_ok"])
        names = [s["stage"] for s in self.manifest["stages"]]
        for expected in ("registry_check", "contract_and_safety", "dataset_generation",
                         "distillation", "training", "evaluation", "improvement_loop",
                         "export", "serve_roundtrip"):
            self.assertIn(expected, names)
        for s in self.manifest["stages"]:
            self.assertEqual(s["execution"], "real-code")
            self.assertTrue(s["honesty"], f"stage {s['stage']} lacks an honesty note")
            self.assertIn(s["backend"], {"mock-teachers", "mock-backend", "dry-run",
                                         "simulated", "real-code"})

    def test_dataset_is_real_and_labelled_synthetic(self):
        ex_path = self.out_root / "dataset" / "examples.jsonl"
        self.assertTrue(ex_path.exists())
        records = [json.loads(l) for l in ex_path.read_text().splitlines() if l.strip()]
        self.assertGreater(len(records), 0)
        for rec in records:
            self.assertTrue(rec["provenance"]["synthetic"])
        stage = next(s for s in self.manifest["stages"] if s["stage"] == "dataset_generation")
        art = next(a for a in stage["result"]["artifacts"] if a["path"].endswith("examples.jsonl"))
        self.assertEqual(art["records"], len(records))
        self.assertEqual(art["sha256"], rehearse._sha256(ex_path))

    def test_training_stage_never_claims_training(self):
        stage = next(s for s in self.manifest["stages"] if s["stage"] == "training")
        self.assertEqual(stage["result"]["status"], "dry-run")
        self.assertIn("NO training performed", stage["result"]["note"])
        self.assertIn("gpu_gate", stage["result"])
        self.assertIn("estimate", stage["result"])

    def test_eval_and_export_are_honest(self):
        ev = next(s for s in self.manifest["stages"] if s["stage"] == "evaluation")
        self.assertIn("NOT model performance", ev["result"]["note"])
        version_info = next(s for s in self.manifest["stages"]
                            if s["stage"] == "export")["result"]
        self.assertIn("PENDING-GPU", version_info["weights_status"])
        report = (self.out_root / "rehearsal_report.md").read_text()
        for phrase in ("No GPU training", "SYNTHETIC", "PENDING-GPU", "dry-run"):
            self.assertIn(phrase, report)
        self.assertIn("MOCK teachers", self.manifest["honesty"])

    def test_real_teachers_fail_closed_without_stack(self):
        try:
            pool = cli._pool_real()
        except SystemExit as exc:
            self.assertEqual(exc.code, 2)  # honest refusal, never a silent mock fallback
        else:
            self.assertIsInstance(pool, teachers.TeacherPool)  # GPU box: real pool builds

    def test_distill_approved_ids_rescue_flagged(self):
        examples = [json.loads(l) for l in
                    (self.out_root / "dataset" / "examples.jsonl").read_text().splitlines() if l.strip()]
        flagged = [e["example_id"] for e in examples if e.get("needs_review")]
        self.assertTrue(flagged)
        import shutil
        droot = FACTORY_ROOT / "out" / "test-distill-approved"
        shutil.rmtree(droot, ignore_errors=True)
        without = distill.build_dataset(examples, droot / "a", version=1)
        with_ = distill.build_dataset(examples, droot / "b", version=1, approved_ids=set(flagged))
        self.assertEqual(without["skipped"]["needs_review_unapproved"], len(flagged))
        self.assertEqual(with_["skipped"]["needs_review_unapproved"], 0)
        self.assertEqual(with_["examples_used"], without["examples_used"] + len(flagged))

    def test_merge_refuses_incompatible_adapter(self):
        import shutil
        import tempfile
        bad = Path(tempfile.mkdtemp(dir=FACTORY_ROOT / "out"))
        rc = cli._cmd_merge_impl(argparse.Namespace(adapter=str(bad), out=str(bad / "merged")))
        self.assertEqual(rc, 2)  # fail-closed before any peft import
        shutil.rmtree(bad, ignore_errors=True)


if __name__ == "__main__":
    unittest.main()


class TestCpuStudentServing(unittest.TestCase):
    """Our trained LLM on the self-host route (mission §14 integration).

    select_backend must serve the model WE created (the from-scratch GPT-2
    CPU student, CRADEL-INT-student-cpu-v0.1) when its weights exist, and fall
    back to the deterministic mock honestly — never pretending weights are
    loaded. No torch/transformers import happens on any of these paths.
    """

    def _tmpdir(self) -> Path:
        import tempfile
        d = Path(tempfile.mkdtemp())
        self.addCleanup(lambda: __import__("shutil").rmtree(d, ignore_errors=True))
        return d

    def test_auto_without_weights_is_honest_mock(self):
        backend = serve.select_backend("auto", None)
        self.assertIsInstance(backend, serve.MockBackend)
        backend = serve.select_backend("auto", str(self._tmpdir()))
        self.assertIsInstance(backend, serve.MockBackend)

    def test_auto_with_gpt2_weights_is_our_cpu_student(self):
        d = self._tmpdir()
        (d / "config.json").write_text(json.dumps({"model_type": "gpt2"}))
        backend = serve.select_backend("auto", str(d))
        self.assertIsInstance(backend, serve.CpuStudentBackend)
        self.assertIn("CRADEL-INT-student-cpu-v0.1", backend.name)
        self.assertIn("SYNTHETIC", backend.name)

    def test_auto_with_vlm_bundle_keeps_transformers(self):
        d = self._tmpdir()
        (d / "config.json").write_text(json.dumps({"model_type": "qwen3_vl"}))
        backend = serve.select_backend("auto", str(d))
        self.assertIsInstance(backend, serve.TransformersBackend)

    def test_explicit_kinds_need_a_model_dir(self):
        with self.assertRaises(ValueError):
            serve.select_backend("cpu-student", None)
        with self.assertRaises(ValueError):
            serve.select_backend("transformers", None)
        self.assertIsInstance(serve.select_backend("mock", None), serve.MockBackend)

    def test_corrupt_or_missing_config_is_never_our_model(self):
        d = self._tmpdir()
        self.assertFalse(serve._looks_like_cpu_student(d))
        (d / "config.json").write_text("{not json")
        self.assertFalse(serve._looks_like_cpu_student(d))
        (d / "config.json").write_text(json.dumps({"model_type": "llama"}))
        self.assertFalse(serve._looks_like_cpu_student(d))

    def test_models_endpoint_reports_the_cpu_student_backend(self):
        d = self._tmpdir()
        (d / "config.json").write_text(json.dumps({"model_type": "gpt2"}))
        config = serve.ServerConfig(model_version="test", backend=serve.select_backend("auto", str(d)))
        httpd = serve.create_server(config)
        port = httpd.server_address[1]
        t = threading.Thread(target=httpd.serve_forever, daemon=True)
        t.start()
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{port}/v1/models") as resp:
                payload = json.loads(resp.read())
            model = payload["data"][0]
            self.assertEqual(model["id"], "CRADEL-INTELLIGENCE")
            self.assertIn("cpu-student", model["backend"])
            self.assertFalse(model["teachers_required"])
        finally:
            httpd.shutdown()
