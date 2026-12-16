import importlib.util
import unittest
from pathlib import Path

spec = importlib.util.spec_from_file_location("performance_lab", Path(__file__).resolve().parents[1] / "performance_lab.py")
lab = importlib.util.module_from_spec(spec)
spec.loader.exec_module(lab)


def run(trace="a", **changes):
    row = dict(trace_id=trace, scenario="launch", variant="baseline", device="test",
               os="test", model="test", provider="test", config="same", success=True,
               metrics={"task_ms": 100})
    row.update(changes)
    return row


class PerformanceLabTest(unittest.TestCase):
    def test_nearest_rank_and_mean(self):
        self.assertEqual(lab.stats([1, 2, 3, 4]),
                         {"n": 4, "mean": 2.5, "p50": 2, "p95": 4, "p99": 4})
        self.assertIsNone(lab.stats([]))

    def test_grouping_missing_values_and_success(self):
        result = lab.summarize([run(), run("b", success=False, metrics={}),
                                run("c", variant="optimized", success=None)])
        self.assertEqual(len(result), 2)
        baseline = result[0]
        self.assertEqual(baseline["success"], {"evaluated": 2, "passed": 1, "rate": .5})
        self.assertEqual(baseline["metrics"]["task_ms"]["stats"]["n"], 1)
        self.assertIsNone(baseline["metrics"]["ttft_ms"]["stats"])
        self.assertIsNone(result[1]["success"]["rate"])

    def test_bad_values_and_duplicate_ids_rejected(self):
        with self.assertRaises(ValueError): lab.summarize([run(), run()])
        for value in [-1, float("nan"), True, "4"]:
            with self.subTest(value=value), self.assertRaises(ValueError):
                lab.summarize([run(metrics={"task_ms": value})])
        with self.assertRaises(ValueError): lab.summarize([run(metrics={"made_up": 3})])
        with self.assertRaises(ValueError): lab.summarize([run(success="yes")])


if __name__ == "__main__":
    unittest.main()
