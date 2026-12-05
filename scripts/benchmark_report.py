#!/usr/bin/env python3
"""Aggregate every registered benchmark suite into docs/BENCHMARKS.md (stdlib only).

Percentile policy (master prompt R5 — never fabricate):
  * p50/p90 are computed from RAW SAMPLES only (n >= 2), nearest-rank.
  * A single measurement prints as `n=1 (p50 = p90 = value)`.
  * No data prints as `unmeasured` with the command that would produce it.
  * Every number carries device/server/model labels and the prompt revision.

Usage:
  python3 scripts/benchmark_report.py            # write docs/BENCHMARKS.md
  python3 scripts/benchmark_report.py --self-test  # assert the aggregator on fixtures, exit 0/1
"""

from __future__ import annotations

import argparse
import datetime
import json
import os
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SUITES = ROOT / "benchmarks" / "suites.json"
OUT = ROOT / "docs" / "BENCHMARKS.md"
FIXTURE = ROOT / "benchmarks" / "fixtures" / "device-latency.sample.json"


def percentile_nearest_rank(values, p):
    """Nearest-rank percentile (ceil(p/100 * n)); values must be non-empty."""
    import math
    s = sorted(values)
    if not s:
        raise ValueError("empty sample")
    k = max(0, min(len(s) - 1, math.ceil(p / 100.0 * len(s)) - 1))
    return s[k]


def stats_line(values, unit, fmt="{:.2f}"):
    """Honest one-line statistics for a sample list (R5)."""
    if not values:
        return "unmeasured (no samples)"
    if len(values) == 1:
        return f"n=1 (p50 = p90 = {fmt.format(values[0])} {unit})"
    p50 = percentile_nearest_rank(values, 50)
    p90 = percentile_nearest_rank(values, 90)
    return (
        f"n={len(values)} p50 = {fmt.format(p50)} {unit}, "
        f"p90 = {fmt.format(p90)} {unit}, "
        f"min = {fmt.format(min(values))} {unit}, max = {fmt.format(max(values))} {unit}"
    )


def parse_markdown_table(path):
    """Return (header, rows) of the first markdown table in a report, or (None, [])."""
    if not path.exists():
        return None, []
    header, rows = None, []
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line.startswith("|"):
            continue
        cells = [c.strip() for c in line.strip("|").split("|")]
        if header is None:
            header = cells
        elif set("".join(cells)) <= set("-:") and cells:
            continue  # separator row
        else:
            rows.append(cells)
    return header, rows


def git_info():
    commit = os.environ.get("GITHUB_SHA", "")
    try:
        commit = subprocess.check_output(
            ["git", "rev-parse", "--short", "HEAD"], cwd=ROOT, text=True,
            stderr=subprocess.DEVNULL,
        ).strip() or commit
    except Exception:
        pass
    return {
        "commit": commit or "unknown",
        "ci_run": os.environ.get("GITHUB_RUN_ID", "local"),
        "generated": datetime.datetime.now(datetime.timezone.utc)
        .strftime("%Y-%m-%d %H:%M UTC"),
    }


def load_prompt_revision():
    header, rows = parse_markdown_table(ROOT / "benchmark" / "prompt-benchmark.md")
    if not rows:
        return "unmeasured"
    # system chars are identical across scenarios; take the first row's column 1
    m = re.search(r"system prompt = (\d+) chars",
                  (ROOT / "benchmark" / "prompt-benchmark.md").read_text(encoding="utf-8"))
    if m:
        return f"system prompt = {m.group(1)} chars"
    return f"system prompt = {rows[0][1]} chars (first scenario)"


def render_suite(suite):
    lines = [f"### {suite['id']}", "", suite["description"], ""]
    labels = suite.get("labels", {})
    lines.append(
        "Labels — device: {device} · server: {server} · model: {model}".format(**labels)
    )
    lines.append("")
    path = ROOT / suite["report"]
    kind = suite["kind"]

    if kind == "markdown":
        if not path.exists():
            lines.append(f"**unmeasured** — report missing (`{suite['report']}`); "
                         "run the gradle benchmark tests to generate it.")
        else:
            header, rows = parse_markdown_table(path)
            if not rows:
                lines.append(f"**unmeasured** — no table parsed in `{suite['report']}`.")
            else:
                lines.append("| " + " | ".join(header) + " |")
                lines.append("|" + "|".join(["---"] * len(header)) + "|")
                for row in rows:
                    lines.append("| " + " | ".join(row) + " |")
                lines.append("")
                lines.append(
                    f"Percentiles: n=1 per cell (single deterministic measurement; "
                    f"p50 = p90 = value). Report: [`{suite['report']}`]({suite['report']})."
                )
    elif kind == "samples":
        if not path.exists():
            lines.append(
                "**unmeasured** — no device samples in the workspace. Produce them with:\n"
                "```sh\n./scripts/latency_benchmark.sh --source screenshot.png "
                "--json-out benchmark/device-latency.json\n```"
            )
        else:
            data = json.loads(path.read_text(encoding="utf-8"))
            meta = data.get("meta", {})
            lines.append(
                "Labels — device: {device} · server: {server} · model: {model} · "
                "quality: {quality}".format(
                    device=meta.get("device", "unknown"),
                    server=meta.get("base_url", "unknown"),
                    model=meta.get("model", "unknown"),
                    quality=meta.get("quality", "?"),
                )
            )
            lines.append("")
            lines.append("| longest edge | samples | latency stats | payload | accuracy |")
            lines.append("|---:|---:|---|---:|---|")
            samples = data.get("samples", {})
            for r in data.get("results", []):
                dim = str(r["dim"])
                vals = [float(v) for v in samples.get(dim, [])]
                if not vals and "p50_s" in r and "avg_s" in r:
                    # stored summary only (no raw samples) — report honestly as n unknown
                    stats = (
                        f"stored summary: avg {r['avg_s']:.2f} s, "
                        f"p50 {r.get('p50_s', float('nan')):.2f} s, "
                        f"p90 {r.get('p90_s', float('nan')):.2f} s (raw samples absent)"
                    )
                    n = "?"
                else:
                    stats = stats_line(vals, "s")
                    n = str(len(vals))
                lines.append(
                    f"| {dim} | {n} | {stats} | {r.get('jpeg_bytes', '?')} B | "
                    f"{r.get('accuracy', '?')} |"
                )
            lines.append("")
            lines.append(f"Source: [`{suite['report']}`]({suite['report']}).")
    elif kind == "doc":
        if not path.exists():
            lines.append(f"**unmeasured** — `{suite['report']}` missing.")
        else:
            text = path.read_text(encoding="utf-8")
            avg = re.search(r"avg latency\s+\*\*([\d,]+) ms\*\*", text)
            ttft = re.search(r"avg (?:TTFT|time to first token)\s+\*\*([\d,]+) ms\*\*", text)
            toks = re.search(r"prompt tokens\s+\*\*([\d,]+)\*\*", text)
            bits = []
            if avg:
                bits.append(f"avg latency {avg.group(1)} ms")
            if ttft:
                bits.append(f"avg TTFT {ttft.group(1)} ms")
            if toks:
                bits.append(f"prompt tokens {toks.group(1)}")
            lines.append(
                "Reported device baseline: " + (", ".join(bits) if bits else "see report")
                + " — averages as reported (raw per-request samples not stored); "
                f"see [`{suite['report']}`]({suite['report']})."
            )
    lines.append("")
    return "\n".join(lines)


def render():
    registry = json.loads(SUITES.read_text(encoding="utf-8"))
    info = git_info()
    out = [
        "# Benchmark suite — aggregated report",
        "",
        f"Generated by `scripts/benchmark_report.py` on **{info['generated']}** · "
        f"commit `{info['commit']}` · CI run `{info['ci_run']}`.",
        "",
        f"Prompt revision: {load_prompt_revision()}.",
        "",
        "**Percentile policy (R5):** p50/p90 come only from raw samples (n ≥ 2, "
        "nearest-rank). Single measurements print as `n=1 (p50 = p90 = value)`; "
        "missing data prints `unmeasured` with the command that would produce it. "
        "Nothing here is interpolated or assumed.",
        "",
        "---",
        "",
    ]
    for suite in registry["suites"]:
        out.append(render_suite(suite))
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text("\n".join(out), encoding="utf-8")
    return OUT


def self_test():
    assert percentile_nearest_rank([1, 2, 3, 4], 50) == 2
    assert percentile_nearest_rank([1, 2, 3, 4], 90) == 4
    assert percentile_nearest_rank([5], 50) == 5
    line = stats_line([3.0], "s")
    assert "n=1" in line and "p50 = p90 = 3.00" in line, line
    line = stats_line([1.0, 2.0, 3.0], "s")
    assert "n=3" in line and "p50 = 2.00" in line, line
    assert "unmeasured" in stats_line([], "s")
    assert FIXTURE.exists(), f"missing fixture {FIXTURE}"
    data = json.loads(FIXTURE.read_text(encoding="utf-8"))
    vals = [float(v) for v in data["samples"]["768"]]
    assert f"n={len(vals)}" in stats_line(vals, "s")
    # Exercise the samples branch against the fixture (raw-sample percentiles).
    fixture_suite = {
        "id": "fixture", "kind": "samples",
        "report": "benchmarks/fixtures/device-latency.sample.json",
        "unit": "s", "description": "self-test fixture",
        "labels": {"device": "fixture", "server": "fixture", "model": "fixture"},
    }
    fixture_text = render_suite(fixture_suite)
    assert "n=3" in fixture_text, fixture_text
    assert "p50 = 7.50" in fixture_text and "p90 = 7.90" in fixture_text, fixture_text
    assert "p50 = 12.90" in fixture_text, fixture_text
    # The full render must succeed against the real workspace state.
    out = render()
    text = out.read_text(encoding="utf-8")
    assert "Percentile policy" in text and "device-latency" in text
    print("benchmark_report self-test: OK")
    return 0


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--self-test", action="store_true")
    args = ap.parse_args()
    if args.self_test:
        return self_test()
    out = render()
    print(f"wrote {out.relative_to(ROOT)} ({out.stat().st_size} bytes)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
