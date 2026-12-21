"""Phase-4 acceptance tests — >=50k-step floor mechanics.

Regression coverage for the mission-minimum run guarantees:
  * ``patience <= 0`` disables early stopping so a mandated step floor
    (e.g. 50,000 optimizer steps) can never be cut short;
  * a positive patience still early-stops (default behaviour preserved);
  * the ``train`` CLI wires ``--eval-every`` / ``--patience`` through to
    ``CpuTrainConfig`` unchanged;
  * long-run manifests keep the honest SYNTHETIC labels.

Run:  PYTHONPATH=model/factory python3 -m unittest discover -s tests -t .
"""
from __future__ import annotations

import shutil
import sys
import unittest
from pathlib import Path
from unittest import mock

FACTORY_ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(FACTORY_ROOT))
sys.path.insert(0, str(FACTORY_ROOT / "tests"))

from cradelfactory import cpu_student  # noqa: E402
from cradelfactory import cli  # noqa: E402
from test_phase3 import _tiny_dataset  # noqa: E402

OUT = FACTORY_ROOT / "out" / "test-phase4"


def _no_val_dataset(root: Path) -> Path:
    """Tiny train-only splits: val_loss is deterministically None every eval.

    With val_loss=None the 'no improvement' counter increments at every eval,
    so the patience mechanism is exercised exactly (not by luck of the curve).
    """
    data = _tiny_dataset(root)
    (data / "val.jsonl").write_text("")
    return data


class TestStepFloorGuards(unittest.TestCase):
    """The mandated step floor must never be cut short by early stopping."""

    @classmethod
    def setUpClass(cls):
        cls.data = _no_val_dataset(OUT / "data-nov")
        cls.run_a = OUT / "run-patience0"
        cls.run_b = OUT / "run-patience1"
        for d in (cls.run_a, cls.run_b):
            if d.exists():
                shutil.rmtree(d)
        common = dict(n_layer=2, n_embd=64, n_head=2, max_seq_len=128,
                      max_steps=6, eval_every=2, warmup_steps=1,
                      batch_size=2, grad_accum=1, seed=7)
        cls.m0 = cpu_student.run_training(
            cls.run_a, cls.data, cpu_student.CpuTrainConfig(patience=0, **common))
        cls.m1 = cpu_student.run_training(
            cls.run_b, cls.data, cpu_student.CpuTrainConfig(patience=1, **common))

    def test_patience_zero_reaches_step_floor(self):
        """patience=0 => run always reaches max_steps; floor never truncated."""
        self.assertEqual(self.m0["steps_run"], 6)
        self.assertFalse(self.m0["early_stopped"])
        self.assertEqual(self.m0["config"]["patience"], 0)

    def test_patience_positive_still_early_stops(self):
        """Default safety valve preserved: patience>0 may stop before max_steps."""
        self.assertTrue(self.m1["early_stopped"])
        self.assertLess(self.m1["steps_run"], 6)

    def test_long_run_manifest_keeps_honest_labels(self):
        for m in (self.m0, self.m1):
            labels = m["honest_labels"]
            self.assertIn("SYNTHETIC", labels["data"])
            self.assertIn("FROM SCRATCH", labels["model"])
            self.assertIn("synthetic", labels["eval_basis"])


class TestCliWiring(unittest.TestCase):
    """`train --device cpu` forwards the step-floor knobs to the config verbatim."""

    def test_eval_every_and_patience_wire_through(self):
        captured = {}

        def fake_run_training(out, data, cfg, resume=False):
            captured["cfg"] = cfg
            captured["resume"] = resume
            return {"status": "trained"}

        ns = mock.Mock(device="cpu", steps=50000, out=str(OUT / "wiring"),
                       eval_every=500, patience=0, resume=True,
                       oversample=None, dry_run=False)
        with mock.patch.object(cpu_student, "run_training", fake_run_training):
            rc = cli.cmd_train(ns)
        self.assertEqual(rc, 0)
        cfg = captured["cfg"]
        self.assertEqual(cfg.max_steps, 50000)
        self.assertEqual(cfg.eval_every, 500)
        self.assertEqual(cfg.patience, 0)
        self.assertTrue(captured["resume"])

    def test_defaults_unchanged_without_flags(self):
        """No flags => previous behaviour (patience 6, auto eval_every)."""
        captured = {}

        def fake_run_training(out, data, cfg, resume=False):
            captured["cfg"] = cfg
            return {"status": "trained"}

        ns = mock.Mock(device="cpu", steps=600, out=str(OUT / "wiring2"),
                       eval_every=None, patience=None, resume=False,
                       oversample=None, dry_run=False)
        with mock.patch.object(cpu_student, "run_training", fake_run_training):
            cli.cmd_train(ns)
        cfg = captured["cfg"]
        self.assertEqual(cfg.patience, 6)
        self.assertEqual(cfg.eval_every, 50)


if __name__ == "__main__":
    unittest.main()
