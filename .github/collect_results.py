#!/usr/bin/env python3
"""Summarise Gradle unit-test XML results into one plain-text file.

Used by the CI workflow so test pass/fail state can be read back from the branch
(the sandbox cannot reach the Actions log CDN).

Usage: collect_results.py <test-results-dir> <output-file>
"""
import glob
import os
import sys
import xml.etree.ElementTree as ET


def main(results_dir: str, out_path: str) -> int:
    files = sorted(glob.glob(os.path.join(results_dir, "*.xml")))
    lines = []
    if not files:
        lines.append("NO TEST RESULTS FOUND (the build likely failed before tests ran).")
    else:
        tests = failures = errors = skipped = 0
        failed_cases = []
        for f in files:
            try:
                root = ET.parse(f).getroot()
            except Exception as exc:  # noqa: BLE001 - keep going on a bad XML
                lines.append(f"warning: could not parse {os.path.basename(f)}: {exc}")
                continue
            tests += int(root.get("tests", 0) or 0)
            failures += int(root.get("failures", 0) or 0)
            errors += int(root.get("errors", 0) or 0)
            skipped += int(root.get("skipped", 0) or 0)
            for tc in root.iter("testcase"):
                if tc.find("failure") is not None or tc.find("error") is not None:
                    failed_cases.append(
                        f"{tc.get('classname', '?')}.{tc.get('name', '?')}"
                    )
        lines.append(
            f"tests={tests} failures={failures} errors={errors} skipped={skipped} "
            f"suites={len(files)}"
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
    if len(sys.argv) != 3:
        print("usage: collect_results.py <results-dir> <out-file>", file=sys.stderr)
        sys.exit(2)
    sys.exit(main(sys.argv[1], sys.argv[2]))
