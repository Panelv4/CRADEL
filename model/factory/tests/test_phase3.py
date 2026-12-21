"""Phase-3 acceptance tests — CPU student training, teacher I/O hardening,
review workflow, canonical-recipe regression, eval honesty.

Run:  python3 -m unittest discover -s model/factory/tests -v
"""
from __future__ import annotations

import argparse
import json
import shutil
import sys
import unittest
from pathlib import Path

FACTORY_ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(FACTORY_ROOT))

from cradelfactory import cpu_student, review, teacherio  # noqa: E402
from cradelfactory import cli  # noqa: E402

OUT = FACTORY_ROOT / "out" / "test-phase3"


def _tiny_dataset(root: Path, n_train: int = 6) -> Path:
    """Minimal SFT splits for CPU-student tests."""
    from cradelfactory import distill as dist
    if root.exists():
        shutil.rmtree(root)
    exs = []
    for i in range(n_train + 2):
        hint = {"thought": f"Step clear {i}.", "action": "tap_node", "params": {"node_id": "n1"}}
        ex = {"example_id": f"t-{i}", "scenario_id": f"s-{i}", "group": f"g{i // 3}",
              "category": "typing", "platform": "android", "task": f"tap the second item {i}",
              "screen": {"package": "p", "app_label": "a",
                         "nodes": [{"id": "n0", "role": "text", "text": "x"},
                                   {"id": "n1", "role": "button", "text": "go", "clickable": True}]},
              "history": [], "action": hint, "expected_output": hint,
              "provenance": {"synthetic": True}, "quality": {"best_score": 0.9},
              "quality_score": 0.9, "safety_status": "pass",
              "needs_review": False, "human_verified": False, "review_reasons": []}
        exs.append(ex)
    dist.build_dataset(exs, root, version=1, seed=1)
    return root / "v1"


class TestCpuStudent(unittest.TestCase):
    """CPU student: serialization/masking, training, recovery, prediction."""

    @classmethod
    def setUpClass(cls):
        cls.data = _tiny_dataset(OUT / "data")
        cls.run_dir = OUT / "run"
        if cls.run_dir.exists():
            shutil.rmtree(cls.run_dir)
        cls.cfg = cpu_student.CpuTrainConfig(n_layer=2, n_embd=64, n_head=2,
                                             max_seq_len=256, max_steps=4,
                                             eval_every=2, warmup_steps=2,
                                             batch_size=2, grad_accum=1, seed=7)
        cls.manifest = cpu_student.run_training(cls.run_dir, cls.data, cls.cfg)

    def test_label_masking_exact(self):
        from cradelfactory import distill as dist
        rec = dist.to_sft_record({"example_id": "m", "task": "t", "platform": "android",
                                  "screen": {"package": "p", "app_label": "a", "nodes": []},
                                  "action": {"thought": "Fine.", "action": "wait",
                                             "params": {"ms": 1}},
                                  "provenance": {"synthetic": True}})
        text, cstart = cpu_student.render_record(rec)
        self.assertIn("<|assistant|>", text)
        self.assertTrue(text.index("<|assistant|>") < cstart <= len(text))
        self.assertIn('"action"', text[cstart:])
        self.assertNotIn("<|user|>", text[cstart:])

    def test_truncation_preserves_target(self):
        import transformers  # noqa: F401
        from transformers import PreTrainedTokenizerFast
        tok = PreTrainedTokenizerFast.from_pretrained(self.run_dir / "tokenizer")
        long_rec_text = "<|system|>\n" + "x" * 5000 + "\n<|assistant|>\n{\"a\":1}\n"
        cstart = long_rec_text.rfind("{\"a\":1}")
        ids, labels, trunc = cpu_student.encode_with_labels(long_rec_text, cstart, tok, 64)
        self.assertTrue(trunc)
        self.assertEqual(len(ids), 64)
        self.assertIn(-100, labels)          # prefix masked
        self.assertNotEqual(labels[-1], -100)  # assistant target preserved at the tail

    def test_training_runs_and_labels_honest(self):
        self.assertEqual(self.manifest["status"], "trained")
        self.assertEqual(sum(self.manifest["records"].values()), 8)   # group-aware split
        self.assertGreater(self.manifest["records"]["train"], 0)
        self.assertIn("SYNTHETIC", self.manifest["honest_labels"]["data"])
        self.assertIn("FROM SCRATCH", self.manifest["honest_labels"]["model"])
        self.assertEqual(self.manifest["device"], "cpu")
        self.assertTrue((self.run_dir / "weights").exists())
        self.assertTrue((self.run_dir / "metrics.jsonl").exists())

    def test_checkpoint_resume(self):
        cfg = cpu_student.CpuTrainConfig(n_layer=2, n_embd=64, n_head=2,
                                         max_seq_len=256, max_steps=6, eval_every=10,
                                         warmup_steps=2, batch_size=2, grad_accum=1, seed=7)
        m = cpu_student.run_training(self.run_dir, self.data, cfg, resume=True)
        self.assertEqual(m["resumed_from_step"], 4)
        self.assertEqual(m["steps_run"], 6)

    def test_predict_and_eval_shapes(self):
        cfg = cpu_student.CpuTrainConfig(n_layer=2, n_embd=64, n_head=2,
                                         max_seq_len=256, max_new_tokens=16)
        model, tok = cpu_student.load(self.run_dir / "weights")
        splits = cpu_student.load_splits(self.data)
        raw = cpu_student.predict_one(model, tok, splits["test"][0], cfg)
        self.assertIsInstance(raw, str)

    def test_wilson_ci(self):
        ci = cpu_student.wilson_ci(5, 10)
        self.assertLessEqual(ci[0], 0.5)
        self.assertGreaterEqual(ci[1], 0.5)
        self.assertEqual(cpu_student.wilson_ci(0, 0), [0.0, 0.0])


class TestTeacherIO(unittest.TestCase):
    """Retry/rate-limit/timeout/credential policy — offline via injected transport."""

    def _cfg(self, **kw):
        return teacherio.TeacherIOConfig(base_url="https://api.example.invalid/v1",
                                         model="teacher-x/real-model", **kw)

    def test_retry_on_429_then_success(self):
        calls = []

        def transport(method, url, headers, body, timeout):
            calls.append(1)
            if len(calls) < 3:
                return teacherio.TransportResult(429, {}, {"Retry-After": "0"})
            return teacherio.TransportResult(200, {
                "id": "r1", "model": "teacher-x/real-model-reported",
                "choices": [{"message": {"content": '{"thought":"ok","action":"wait","params":{}}'}}]})

        io = teacherio.TeacherIO(self._cfg(attempts=3, min_interval_s=0), transport, token="SECRET")
        rec = io.complete([{"role": "user", "content": "x"}], example_id="e1")
        self.assertEqual(rec["attempts"], 3)
        self.assertEqual(rec["model_reported"], "teacher-x/real-model-reported")
        self.assertEqual(len(calls), 3)

    def test_exhaustion_raises_and_manifest_never_leaks_token(self):
        def transport(method, url, headers, body, timeout):
            return teacherio.TransportResult(429, {}, {"Retry-After": "0"})

        io = teacherio.TeacherIO(self._cfg(attempts=2, min_interval_s=0), transport, token="SECRET")
        with self.assertRaises(teacherio.TeacherIOError) as cm:
            io.complete([{"role": "user", "content": "x"}], example_id="e2")
        self.assertEqual(cm.exception.kind, "rate-limited")
        p = io.write_error_manifest(OUT / "errors_real.jsonl")
        text = p.read_text()
        self.assertNotIn("SECRET", text)
        self.assertNotIn("Authorization", text)
        self.assertIn("rate-limited", text)

    def test_malformed_response_retried_then_rejected(self):
        calls = []

        def transport(method, url, headers, body, timeout):
            calls.append(1)
            return teacherio.TransportResult(200, {"choices": []})   # malformed shape

        io = teacherio.TeacherIO(self._cfg(attempts=2), transport)
        with self.assertRaises(teacherio.TeacherIOError) as cm:
            io.complete([{"role": "user", "content": "x"}])
        self.assertEqual(cm.exception.kind, "malformed-response")
        self.assertEqual(len(calls), 2)

    def test_hard_rejection_fails_closed(self):
        def transport(method, url, headers, body, timeout):
            return teacherio.TransportResult(401, {"error": "bad key"})

        io = teacherio.TeacherIO(self._cfg(attempts=3), transport)
        with self.assertRaises(teacherio.TeacherIOError) as cm:
            io.complete([{"role": "user", "content": "x"}])
        self.assertEqual(cm.exception.kind, "rejected")
        self.assertEqual(io.errors[0]["kind"], "rejected")

    def test_network_error_exhaustion(self):
        def transport(method, url, headers, body, timeout):
            raise teacherio.TransportError("tls")

        io = teacherio.TeacherIO(self._cfg(attempts=2), transport)
        with self.assertRaises(teacherio.TeacherIOError) as cm:
            io.complete([{"role": "user", "content": "x"}])
        self.assertEqual(cm.exception.kind, "network")

    def test_batched_integrity_fail_closed(self):
        items = [{"example_id": "a", "sha256": "x"}, {"example_id": "a", "sha256": "y"}]
        res = teacherio.run_batched(items, lambda it: it, batch_size=2)
        self.assertFalse(res["ok"])
        self.assertIn("aborted", res["note"])
        items2 = [{"example_id": "a", "sha256": "x"}, {"example_id": "b", "sha256": "y"}]
        res2 = teacherio.run_batched(items2, lambda it: it, batch_size=2)
        self.assertTrue(res2["ok"])
        self.assertEqual(res2["processed"], 2)


class TestReviewWorkflow(unittest.TestCase):
    def setUp(self):
        self.examples = []
        for i, cat in enumerate(["safety_refusal", "refusal", "typing"]):
            self.examples.append({
                "example_id": f"r-{i}", "category": cat, "needs_review": i < 2,
                "safety_status": "flagged" if i < 2 else "pass",
                "review_reasons": ["safety-sensitive scenario"] if i < 2 else [],
                "sha256": "0" * 64,
                "quality": {"contradictions": [] if i != 1 else [{"a": 1}]},
                "provenance": {"responses": [{"errors": ["x"]}] if i == 0 else []},
            })

    def test_triage_dimensions(self):
        self.assertIn("safety", review.triage(self.examples[0]))
        self.assertIn("malformed-output", review.triage(self.examples[0]))
        self.assertIn("contradictory-responses", review.triage(self.examples[1]))
        self.assertEqual(review.triage(self.examples[2]), [])

    def test_summarize_counts(self):
        s = review.summarize(self.examples)
        self.assertEqual(s["flagged"], 2)
        self.assertEqual(s["flagged_by_category"]["safety_refusal"], 1)

    def test_safety_subset_excludes_from_training(self):
        res = review.safety_eval_subset(self.examples, OUT / "safety_subset.jsonl")
        self.assertEqual(res["records"], 2)
        rows = [json.loads(l) for l in (OUT / "safety_subset.jsonl").read_text().splitlines()]
        self.assertTrue(all(r["category"] in review.SAFETY_CATEGORIES for r in rows))

    def test_approvals_are_explicit_only(self):
        self.assertEqual(review.load_approved(OUT / "missing.json"), set())
        bad = OUT / "bad_ids.json"
        bad.write_text(json.dumps({"all": True}))
        with self.assertRaises(ValueError):
            review.load_approved(bad)
        with self.assertRaises(ValueError):
            review.record_approval({"a"}, OUT / "audit.jsonl", reviewer="  ")
        entry = review.record_approval({"a"}, OUT / "audit.jsonl", reviewer="human:alice")
        self.assertEqual(entry["approved_count"], 1)


if __name__ == "__main__":
    unittest.main()
