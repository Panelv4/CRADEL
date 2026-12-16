import importlib.util
import unittest
from pathlib import Path

spec = importlib.util.spec_from_file_location("lab_import", Path(__file__).resolve().parents[1] / "performance_lab_import_android.py")
lab_import = importlib.util.module_from_spec(spec)
spec.loader.exec_module(lab_import)

LABELS = {key: "test" for key in lab_import.LABELS}


class ImportTest(unittest.TestCase):
    def test_extracts_only_complete_numeric_stage_sums(self):
        rows = [
            {"run": "r", "step": 0, "thought": "private", "latencies_ms": {"observation": 10, "prompt": 1, "dispatch": 4, "verification": 5}},
            {"run": "r", "step": 1, "latencies_ms": {"observation": 12, "prompt": 2, "verification": 8}},
            {"run": "r", "decision": "end", "step": 2, "result": "private"},
        ]
        result = lab_import.extract(rows, "r", "anonymous", LABELS)
        self.assertEqual(result["metrics"], {"observation_ms": 22, "prompt_ms": 3, "verification_ms": 13})
        self.assertIsNone(result["success"])
        self.assertNotIn("private", str(result))
        self.assertNotIn("r", result.values())

    def test_refuses_incomplete_and_duplicate_runs(self):
        step = {"run": "r", "step": 0, "latencies_ms": {"observation": 1}}
        end = {"run": "r", "decision": "end", "step": 1}
        for rows in ([step], [step, end, end], [step, step, end], [end], [step, {"run": "r", "decision": "end", "step": 2}]):
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                lab_import.extract(rows, "r", "anon", LABELS)

    def test_bad_values_not_fabricated(self):
        rows = [{"run": "r", "step": 0, "latencies_ms": {"observation": True, "prompt": -1}},
                {"run": "r", "decision": "end", "step": 1}]
        self.assertEqual(lab_import.extract(rows, "r", "anon", LABELS)["metrics"], {})


if __name__ == "__main__":
    unittest.main()
