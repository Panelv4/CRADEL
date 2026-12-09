#!/usr/bin/env python3
"""Summarise Gradle unit-test XML results into one plain-text file.

Used by the CI workflow so test pass/fail state can be read back from the branch
(the sandbox cannot reach the Actions log CDN).

Usage: collect_results.py <test-results-dir> [<test-results-dir> ...] <output-file>

All leading directories are scanned (Phase B: :app and :core:agent each write
their own test-results tree); the last argument is the output file.
"""
import glob
import os
import sys
import xml.etree.ElementTree as ET


def collect_dir(results_dir: str, totals: dict, failed_cases: list, lines: list) -> int:
    files = sorted(glob.glob(os.path.join(results_dir, "*.xml")))
    if not files:
        return 0
    suites = 0
    for f in files:
        try:
            root = ET.parse(f).getroot()
        except Exception as exc:  # noqa: BLE001 - keep going on a bad XML
            lines.append(f"warning: could not parse {os.path.basename(f)}: {exc}")
            continue
        suites += 1
        totals["tests"] += int(root.get("tests", 0) or 0)
        totals["failures"] += int(root.get("failures", 0) or 0)
        totals["errors"] += int(root.get("errors", 0) or 0)
        totals["skipped"] += int(root.get("skipped", 0) or 0)
        for tc in root.iter("testcase"):
            if tc.find("failure") is not None or tc.find("error") is not None:
                failed_cases.append(
                    f"{tc.get('classname', '?')}.{tc.get('name', '?')}"
                )
    return suites


def main(result_dirs: list, out_path: str) -> int:
    lines = []
    totals = {"tests": 0, "failures": 0, "errors": 0, "skipped": 0}
    failed_cases: list = []
    suites = 0
    for d in result_dirs:
        suites += collect_dir(d, totals, failed_cases, lines)
    if suites == 0 and not lines:
        lines.append("NO TEST RESULTS FOUND (the build likely failed before tests ran).")
    else:
        lines.append(
            f"tests={totals['tests']} failures={totals['failures']} "
            f"errors={totals['errors']} skipped={totals['skipped']} "
            f"suites={suites}"
        )
        if failed_cases:
            lines.append("failed tests:")
            lines.extend(f"  - {c}" for c in failed_cases)
        else:
            lines.append("all tests passed")

    os.makedirs(os.path.dirname(out_path) or ".", exist_ok=True)
    with open(out_path, "w", encoding="utf-8") as fh:
        fh.write("\n".join(lines) + "\n")
    print("\n".join(lines))
    return 0


if __name__ == "__main__":
    if len(sys.argv) < 3:
        print(
            "usage: collect_results.py <results-dir> [<results-dir> ...] <out-file>",
            file=sys.stderr,
        )
        sys.exit(2)
    sys.exit(main(sys.argv[1:-1], sys.argv[-1]))
