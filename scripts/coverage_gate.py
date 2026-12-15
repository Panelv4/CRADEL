#!/usr/bin/env python3
"""P1-10 coverage gate — enforce >=80% line coverage on the Phase-1 core
packages (parser, policy, loop, backend) from the JaCoCo XML report.

Usage:
  python3 scripts/coverage_gate.py --xml <coverageReport.xml> [--enforce]
  python3 scripts/coverage_gate.py --xml ... --threshold 80   (default)

Exit codes: 0 = all groups >= threshold (or report-only), 1 = below threshold
or report missing, 2 = usage error. Report-only prints the baseline without
failing (used to measure the current baseline first, per the proposal).
"""

from __future__ import annotations

import argparse
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

# Phase-1 §13 groups: parser, policy, loop, backend — matched against JaCoCo
# class names (slashes), longest-prefix wins so nothing is double counted.
# Note: ActionParser lives in dev.phoneagent.actions (not ..agent); the file
# facade class ActionParserKt is covered by the same prefix.
GROUP_PREFIXES = {
    "parser": ["dev/phoneagent/actions/ActionParser"],
    "loop": [
        "dev/phoneagent/agent/AgentLoop",
        "dev/phoneagent/agent/LoopGuard",
        "dev/phoneagent/agent/TokenBudget",
        "dev/phoneagent/agent/AgentModels",
    ],
    "policy": ["dev/phoneagent/policy/"],
    "backend": ["dev/phoneagent/llm/"],
}


def classify(class_name: str) -> str | None:
    for group, prefixes in GROUP_PREFIXES.items():
        for prefix in prefixes:
            if class_name.startswith(prefix):
                return group
    return None


def load_counters(xml_path: Path):
    """Return ({group: (covered, missed)}, (app_covered, app_missed))."""
    root = ET.parse(xml_path).getroot()
    groups = {g: [0, 0] for g in GROUP_PREFIXES}
    for pkg in root.findall("package"):
        for cls in pkg.findall("class"):
            name = cls.get("name", "")
            group = classify(name)
            if group is None:
                continue
            for counter in cls.findall("counter"):
                if counter.get("type") == "LINE":
                    groups[group][0] += int(counter.get("covered", 0))
                    groups[group][1] += int(counter.get("missed", 0))
    app = [0, 0]
    for counter in root.findall("counter"):
        if counter.get("type") == "LINE":
            app[0] += int(counter.get("covered", 0))
            app[1] += int(counter.get("missed", 0))
    return {g: tuple(v) for g, v in groups.items()}, tuple(app)


def pct(covered: int, missed: int) -> float:
    total = covered + missed
    return 100.0 * covered / total if total else 0.0


def compress_ranges(nums) -> str:
    nums = sorted(set(nums))
    if not nums:
        return ""
    parts, start, prev = [], nums[0], nums[0]
    for n in nums[1:]:
        if n == prev + 1:
            prev = n
            continue
        parts.append(f"{start}-{prev}" if start != prev else str(start))
        start = prev = n
    parts.append(f"{start}-{prev}" if start != prev else str(start))
    return ", ".join(parts)


def missed_lines_for_group(root, group):
    """Missed source lines for the source files behind a group's classes."""
    wanted = set()  # (package, sourcefile name)
    for pkg in root.findall("package"):
        for cls in pkg.findall("class"):
            if classify(cls.get("name", "")) != group:
                continue
            simple = cls.get("name", "").rsplit("/", 1)[-1]
            names = {simple + ".kt"}
            if simple.endswith("Kt"):
                names.add(simple[:-2] + ".kt")
            for n in names:
                wanted.add((pkg.get("name"), n))
    out = {}
    for pkg in root.findall("package"):
        for sf in pkg.findall("sourcefile"):
            key = (pkg.get("name"), sf.get("name"))
            if key not in wanted:
                continue
            lines = [int(ln.get("nr")) for ln in sf.findall("line")
                     if int(ln.get("mi", 0)) > 0]
            if lines:
                out[sf.get("name")] = lines
    return out


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--xml", required=True, help="JaCoCo XML report path")
    ap.add_argument("--threshold", type=float, default=80.0)
    ap.add_argument("--enforce", action="store_true",
                    help="exit 1 below threshold (omit to only print the baseline)")
    args = ap.parse_args()

    path = Path(args.xml)
    if not path.exists():
        print(f"coverage gate: report not found: {path} "
              f"(run ./gradlew coverageReport first)", file=sys.stderr)
        return 1

    groups, app = load_counters(path)
    print(f"coverage gate — line coverage from {path}")
    print(f"{'group':<10} {'covered':>8} {'missed':>8} {'total':>8} {'pct':>7}")
    failed = []
    for group, (covered, missed) in groups.items():
        p = pct(covered, missed)
        flag = "OK" if p >= args.threshold else "BELOW"
        if p < args.threshold:
            failed.append(group)
        print(f"{group:<10} {covered:>8} {missed:>8} {covered + missed:>8} {p:>6.1f}% {flag}")
    total_c = sum(c for c, _ in groups.values())
    total_m = sum(m for _, m in groups.values())
    overall = pct(total_c, total_m)
    print(f"{'core':<10} {total_c:>8} {total_m:>8} {total_c + total_m:>8} {overall:>6.1f}% "
          f"{'OK' if overall >= args.threshold else 'BELOW'}")
    print(f"{'app':<10} {app[0]:>8} {app[1]:>8} {app[0] + app[1]:>8} {pct(*app):>6.1f}% (informational)")

    # Missed-line detail for groups below the threshold (which lines to test).
    if failed:
        root = ET.parse(path).getroot()
        for group in failed:
            detail = missed_lines_for_group(root, group)
            for name, lines in sorted(detail.items()):
                print(f"missed in {group}/{name}: {compress_ranges(lines)}")

    if not args.enforce:
        print("report-only (baseline measurement) — not enforcing")
        return 0
    if failed or overall < args.threshold:
        parts = []
        if failed:
            parts.append("groups: " + ", ".join(failed))
        if overall < args.threshold:
            parts.append(f"core overall {overall:.1f}%")
        print(f"FAIL: below {args.threshold}% — " + "; ".join(parts))
        return 1
    print(f"PASS: every core group and the combined core coverage >= {args.threshold}%")
    return 0


if __name__ == "__main__":
    sys.exit(main())
