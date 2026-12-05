#!/usr/bin/env python3
"""Helpers for scripts/device_smoke.sh (P1-9 phone-only smoke proof).

Subcommands:
  find "match text"   — read a uiautomator dump (XML) on stdin, print "x y"
                        center of the best node (exact match preferred over
                        contains; content-description counts as text).
  report --dir OUT --model M --sdk S --device D
                        — write OUT/REPORT.md from the pulled audit tarball,
                        screenshots, and the labels passed in (R6: screenshots
                        + audit are the evidence; unknown stays UNKNOWN).
  self-test           — assert find/report against the bundled fixture dump.
"""

from __future__ import annotations

import argparse
import io
import re
import sys
import tarfile
import xml.etree.ElementTree as ET
from pathlib import Path

FIXTURE = Path(__file__).parent / "fixtures" / "uiautomator-sample.xml"


def node_text(node) -> str:
    attrs = node.attrib
    return (attrs.get("text") or "") + " " + (attrs.get("content-desc") or "")


def find_center(dump_xml: str, match: str):
    root = ET.fromstring(dump_xml)
    best = None  # (score, cx, cy) score 2 = exact, 1 = contains
    for node in root.iter("node"):
        t = node_text(node).strip()
        if not t:
            continue
        if t == match:
            score = 2
        elif match.lower() in t.lower():
            score = 1
        else:
            continue
        bounds = node.attrib.get("bounds", "")
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", bounds)
        if not m:
            continue
        x1, y1, x2, y2 = (int(g) for g in m.groups())
        cx, cy = (x1 + x2) // 2, (y1 + y2) // 2
        if best is None or score > best[0]:
            best = (score, cx, cy)
    if best is None:
        return None
    return best[1], best[2]


def parse_audit_tar(path: Path):
    """Return (files, entries, summary-dict) from the pulled audit tarball."""
    files, entries = [], []
    if not path.exists() or path.stat().st_size == 0:
        return files, entries, None
    try:
        with tarfile.open(path) as tf:
            for member in tf.getmembers():
                if not member.isfile():
                    continue
                files.append(member.name)
                fh = tf.extractfile(member)
                if fh is None:
                    continue
                for line in fh.read().decode("utf-8", "replace").splitlines():
                    line = line.strip()
                    if line.startswith("{"):
                        try:
                            import json
                            entries.append(json.loads(line))
                        except Exception:
                            pass
    except Exception:
        return files, entries, None
    if not entries:
        return files, entries, None
    done = any(e.get("action") == "done" for e in entries)
    last = entries[-1]
    summary = {
        "entries": len(entries),
        "files": len(files),
        "saw_done": done,
        "last_action": last.get("action"),
        "last_result": (last.get("result") or "")[:200],
        "last_verified": last.get("verified"),
        "last_finish": last.get("finish"),
        "run": last.get("run"),
    }
    return files, entries, summary


def write_report(out_dir: Path, model: str, sdk: str, device: str) -> Path:
    shots = sorted((out_dir / "screenshots").glob("*.png")) if (out_dir / "screenshots").exists() else []
    audit_tar = out_dir / "audit.tar"
    files, entries, summary = parse_audit_tar(audit_tar)

    lines = [
        "# Phone-only smoke proof (P1-9)",
        "",
        f"- device: {device}",
        f"- model: {model}",
        f"- Android SDK: {sdk}",
        "",
        "## Evidence (rule R6)",
        "",
        f"- screenshots captured: {len(shots)}",
    ]
    for s in shots:
        lines.append(f"  - [{s.name}](screenshots/{s.name})")
    lines += [
        f"- audit pulled: {'yes' if audit_tar.exists() and audit_tar.stat().st_size else 'NO'} "
        f"({len(files)} file(s), {len(entries)} entries) "
        + (f"`{audit_tar.name}`" if audit_tar.exists() else ""),
        "",
        "## Task outcome",
        "",
    ]
    if summary is None:
        lines += [
            "- outcome: **UNKNOWN** — audit missing or unparseable; judge from the "
            "screenshots above (never assume success).",
        ]
    else:
        if summary["saw_done"]:
            verdict = "COMPLETED (model emitted `done`)"
        else:
            verdict = "not completed within the smoke window (no `done` entry) — see screenshots"
        lines += [
            f"- outcome: **{verdict}**",
            f"- audit entries: {summary['entries']} across {summary['files']} file(s) "
            f"(run `{summary['run']}`)",
            f"- last step: action=`{summary['last_action']}` verified=`{summary['last_verified']}` "
            f"finish=`{summary['last_finish']}`",
            f"- last result: {summary['last_result']!r}",
        ]
    lines += [
        "",
        "## Honesty",
        "",
        "- Screenshots and the pulled audit are the only evidence; text in this "
        "report is derived from them (R5/R6). Anything not derivable prints as UNKNOWN.",
        "",
    ]
    report = out_dir / "REPORT.md"
    report.write_text("\n".join(lines), encoding="utf-8")
    return report


def self_test() -> int:
    dump = FIXTURE.read_text(encoding="utf-8")
    # exact match wins over a contains-match
    c = find_center(dump, "Start task")
    assert c is not None and c == (540, 2100), c
    c = find_center(dump, "Task")  # nav label exact
    assert c is not None and c == (135, 2300), c
    c = find_center(dump, "What should PhoneAgent do?")
    assert c is not None and c == (540, 400), c
    assert find_center(dump, "no-such-node") is None
    # report generation with a synthetic audit tar
    import tempfile
    with tempfile.TemporaryDirectory() as td:
        out = Path(td)
        (out / "screenshots").mkdir()
        (out / "screenshots" / "step-01.png").write_bytes(b"\x89PNG\r\n\x1a\nfake")
        entry = ('{"ts":1,"run":"r1","step":1,"action":"tap","result":"ok",'
                 '"verified":true,"finish":null}\n'
                 '{"ts":2,"run":"r1","step":2,"action":"done","result":"opened",'
                 '"verified":true,"finish":"stop"}\n')
        with tarfile.open(out / "audit.tar", "w") as tf:
            data = entry.encode()
            info = tarfile.TarInfo("audit/audit-2026-12-05.jsonl")
            info.size = len(data)
            tf.addfile(info, io.BytesIO(data))
        report = write_report(out, model="fixture", sdk="34", device="fixture-device")
        text = report.read_text(encoding="utf-8")
        assert "COMPLETED" in text and "step-01.png" in text, text
        assert "fixture-device" in text
        # missing audit -> UNKNOWN, never success
        (out / "audit.tar").unlink()
        report = write_report(out, model="fixture", sdk="34", device="fixture-device")
        assert "UNKNOWN" in report.read_text(encoding="utf-8")
    print("smoke_ui self-test: OK")
    return 0


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    sub = ap.add_subparsers(dest="cmd", required=True)
    p_find = sub.add_parser("find")
    p_find.add_argument("match")
    p_rep = sub.add_parser("report")
    p_rep.add_argument("--dir", required=True)
    p_rep.add_argument("--model", default="unknown")
    p_rep.add_argument("--sdk", default="unknown")
    p_rep.add_argument("--device", default="unknown")
    sub.add_parser("self-test")
    args = ap.parse_args()

    if args.cmd == "find":
        dump = sys.stdin.read()
        c = find_center(dump, args.match)
        if c is None:
            print(f"node not found: {args.match!r}", file=sys.stderr)
            return 1
        print(f"{c[0]} {c[1]}")
        return 0
    if args.cmd == "report":
        out = write_report(Path(args.dir), args.model, args.sdk, args.device)
        print(f"wrote {out}")
        return 0
    if args.cmd == "self-test":
        return self_test()
    return 2


if __name__ == "__main__":
    sys.exit(main())
