#!/usr/bin/env python3
"""P8 — frozen-baseline regression gate for the deterministic JVM benchmarks.

The prompt-size and image-payload benchmarks are deterministic (fixed inputs,
same JDK in CI), so their measured numbers can be FROZEN in
`benchmarks/baseline/` and compared on every run:

  - a cell that GREW vs baseline  -> regression, exit 1 (fix or consciously
    re-freeze with --update);
  - a cell that shrank            -> improvement, pass (re-freeze optional);
  - a missing scenario/row        -> exit 1 (benchmarks must not silently lose
    coverage);
  - a new scenario/row            -> exit 1 (accept consciously via --update);
  - timing columns (image-payload "base64 ms"/"assemble ms") are NOISE by
    design and are never compared.

No numeric target is invented here: the baseline IS the last accepted
measurement (R5). Stdlib only, like the rest of scripts/.

Usage:
  python3 scripts/benchmark_regression.py --self-test
  python3 scripts/benchmark_regression.py \
      --baseline benchmarks/baseline \
      --current PhoneAgent/app/build/reports
  python3 scripts/benchmark_regression.py ... --update   # re-freeze baseline
"""

import argparse
import pathlib
import sys
import tempfile

# Per-file parsing policy.
#   key_cells:        leading cells that together identify a row (image rows
#                     repeat "longest edge" values, so quality is part of the key).
#   skip_tail_numeric: trailing numeric cells to ignore (timing = noise).
SUITES = {
    "prompt-benchmark.md": {"key_cells": 1, "skip_tail_numeric": 0},
    "image-payload-benchmark.md": {"key_cells": 2, "skip_tail_numeric": 2},
}


def parse_table(path, policy):
    """Return {row_key: [compared numeric cells]} from the first data tables."""
    key_cells = policy["key_cells"]
    skip_tail = policy["skip_tail_numeric"]
    rows = {}
    for line in pathlib.Path(path).read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line.startswith("|"):
            continue
        cells = [c.strip() for c in line.strip("|").split("|")]
        if len(cells) <= key_cells:
            continue
        key = "|".join(cells[:key_cells])
        nums = []
        for c in cells[key_cells:]:
            c = c.replace(",", "")
            try:
                nums.append(int(c))
            except ValueError:
                try:
                    nums.append(float(c))
                except ValueError:
                    continue  # non-numeric cell (e.g. "460x1024") — not compared
        if skip_tail:
            nums = nums[: len(nums) - skip_tail] if len(nums) >= skip_tail else []
        if nums:
            rows[key] = nums
    return rows


def compare(baseline, current):
    """Return a list of human-readable problems (empty = pass)."""
    problems = []
    for key in sorted(baseline):
        if key not in current:
            problems.append(f"missing row: {key}")
            continue
        bvals, cvals = baseline[key], current[key]
        if len(bvals) != len(cvals):
            problems.append(
                f"{key}: {len(cvals)} compared cells, baseline has {len(bvals)}"
            )
            continue
        for i, (b, c) in enumerate(zip(bvals, cvals)):
            if c > b:
                problems.append(f"{key}: cell {i} grew {b} -> {c}")
    for key in sorted(current):
        if key not in baseline:
            problems.append(f"new row not in baseline: {key} (re-freeze with --update)")
    return problems


def run_suite(baseline_dir, current_dir, name, update):
    policy = SUITES[name]
    baseline_path = pathlib.Path(baseline_dir) / name
    current_path = pathlib.Path(current_dir) / name
    if not current_path.is_file():
        return [f"{name}: current report missing ({current_path}) — benchmark test did not run?"]
    if update:
        baseline_path.parent.mkdir(parents=True, exist_ok=True)
        baseline_path.write_text(current_path.read_text(encoding="utf-8"), encoding="utf-8")
        print(f"{name}: baseline re-frozen from current report")
        return []
    if not baseline_path.is_file():
        return [f"{name}: baseline missing ({baseline_path}) — run with --update to freeze one"]
    problems = compare(parse_table(baseline_path, policy), parse_table(current_path, policy))
    for p in problems:
        print(f"FAIL {name}: {p}")
    if not problems:
        print(f"OK {name}: within frozen baseline")
    return problems


def self_test():
    """Synthetic tables exercise every gate branch without touching real baselines."""
    with tempfile.TemporaryDirectory() as tmp:
        tmp = pathlib.Path(tmp)
        base = tmp / "baseline"
        cur = tmp / "current"
        base.mkdir()
        cur.mkdir()

        # prompt: identical -> pass
        (base / "prompt-benchmark.md").write_text(
            "| Scenario | Total |\n|---|---:|\n| alpha | 100 |\n| beta | 200 |\n",
            encoding="utf-8",
        )
        (cur / "prompt-benchmark.md").write_text(
            "| Scenario | Total |\n|---|---:|\n| alpha | 100 |\n| beta | 200 |\n",
            encoding="utf-8",
        )
        assert not run_suite(base, cur, "prompt-benchmark.md", update=False)

        # growth -> fail
        (cur / "prompt-benchmark.md").write_text(
            "| Scenario | Total |\n|---|---:|\n| alpha | 101 |\n| beta | 200 |\n",
            encoding="utf-8",
        )
        assert run_suite(base, cur, "prompt-benchmark.md", update=False)

        # shrink -> pass
        (cur / "prompt-benchmark.md").write_text(
            "| Scenario | Total |\n|---|---:|\n| alpha | 90 |\n| beta | 200 |\n",
            encoding="utf-8",
        )
        assert not run_suite(base, cur, "prompt-benchmark.md", update=False)

        # missing row -> fail
        (cur / "prompt-benchmark.md").write_text(
            "| Scenario | Total |\n|---|---:|\n| alpha | 90 |\n",
            encoding="utf-8",
        )
        assert run_suite(base, cur, "prompt-benchmark.md", update=False)

        # new row -> fail, accepted by --update
        (cur / "prompt-benchmark.md").write_text(
            "| Scenario | Total |\n|---|---:|\n| alpha | 90 |\n| beta | 200 |\n| gamma | 5 |\n",
            encoding="utf-8",
        )
        assert run_suite(base, cur, "prompt-benchmark.md", update=False)
        assert not run_suite(base, cur, "prompt-benchmark.md", update=True)
        assert not run_suite(base, cur, "prompt-benchmark.md", update=False)

        # image: composite key + timing columns ignored (noise must not fail)
        header = (
            "| longest edge | quality | scaled | JPEG bytes | base64 ms | assemble ms |\n"
            "|---:|---:|---:|---:|---:|---:|\n"
        )
        img_base = header + (
            "| 1024 | 80 | 460x1024 | 51140 | 1 | 0 |\n"
            "| 1024 | 70 | 460x1024 | 38437 | 1 | 0 |\n"
        )
        img_cur = header + (
            "| 1024 | 80 | 460x1024 | 51140 | 9 | 8 |\n"  # timings moved — must be ignored
            "| 1024 | 70 | 460x1024 | 38437 | 7 | 6 |\n"
        )
        (base / "image-payload-benchmark.md").write_text(img_base, encoding="utf-8")
        (cur / "image-payload-benchmark.md").write_text(img_cur, encoding="utf-8")
        assert not run_suite(base, cur, "image-payload-benchmark.md", update=False), (
            "timing columns must be ignored"
        )

        # image: JPEG bytes growth still fails (only timing is noise)
        grown = img_cur.replace("| 51140 |", "| 61140 |")
        (cur / "image-payload-benchmark.md").write_text(grown, encoding="utf-8")
        assert run_suite(base, cur, "image-payload-benchmark.md", update=False)

        # duplicate first-cell keys must not collide (composite key)
        dup = (
            "| longest edge | quality | scaled | JPEG bytes | base64 ms | assemble ms |\n"
            "|---:|---:|---:|---:|---:|---:|\n"
            "| 1024 | 80 | 460x1024 | 51140 | 1 | 0 |\n"
            "| 1024 | 70 | 460x1024 | 38437 | 1 | 0 |\n"
        )
        (base / "image-payload-benchmark.md").write_text(dup, encoding="utf-8")
        (cur / "image-payload-benchmark.md").write_text(dup, encoding="utf-8")
        assert not run_suite(base, cur, "image-payload-benchmark.md", update=False)
        rows = parse_table(base / "image-payload-benchmark.md", SUITES["image-payload-benchmark.md"])
        assert len(rows) == 2, f"composite key collision: {rows}"

    print("self-test: all benchmark_regression branches behaved as specified")
    return 0


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--baseline", default="benchmarks/baseline")
    ap.add_argument("--current", default="PhoneAgent/app/build/reports")
    ap.add_argument("--update", action="store_true", help="re-freeze baseline from current")
    ap.add_argument("--self-test", action="store_true")
    args = ap.parse_args(argv)

    if args.self_test:
        return self_test()

    problems = []
    for name in SUITES:
        problems.extend(run_suite(args.baseline, args.current, name, args.update))
    if problems:
        print(f"benchmark regression: {len(problems)} problem(s)")
        return 1
    print("benchmark regression: all suites within frozen baseline")
    return 0


if __name__ == "__main__":
    sys.exit(main())
