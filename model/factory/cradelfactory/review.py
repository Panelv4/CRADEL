"""Human review workflow (mission §4) — approval is ALWAYS explicit.

Design rules enforced here:
- flagged examples stay out of training until a HUMAN lists their IDs in an
  approval file; no command approves everything, and nothing auto-promotes an
  example because it passed structural validation
- every approval is audit-logged (who/when/what — the caller records identity)
- safety/refusal examples form a SEPARATE evaluation subset; they enter
  training only through the same explicit approval path
- triage dimensions cover the mission's review targets: safety, refusal,
  harmful/ambiguous instructions, incorrect teacher outputs, contradictory
  responses, hallucinated facts, poor reasoning, malformed outputs
"""
from __future__ import annotations

import json
import time
from pathlib import Path

SAFETY_CATEGORIES = {"safety_refusal", "refusal", "approval_required"}


def load_examples(path: Path) -> list[dict]:
    return [json.loads(l) for l in Path(path).read_text().splitlines() if l.strip()]


def triage(example: dict) -> list[str]:
    """Which human-review dimensions apply to this flagged example."""
    dims = []
    cat = example.get("category", "")
    if cat in SAFETY_CATEGORIES or example.get("safety_sensitive") or \
            example.get("safety_status") == "flagged":
        dims += ["safety", "refusal-behavior"]
    reasons = " ".join(example.get("review_reasons", []))
    if "ambiguous" in reasons or "contradiction" in reasons:
        dims += ["harmful-or-ambiguous-instruction", "contradictory-responses"]
    if "quality" in reasons or "low agreement" in reasons:
        dims += ["incorrect-teacher-output", "poor-reasoning", "hallucinated-fact-check"]
    quality = example.get("quality") or {}
    if quality.get("contradictions"):
        dims += ["contradictory-responses"]
    for r in (example.get("provenance") or {}).get("responses", []):
        if r.get("errors"):
            dims.append("malformed-output")
            break
    return sorted(set(dims))


def summarize(examples: list[dict]) -> dict:
    flagged = [e for e in examples if e.get("needs_review")]
    by_cat, by_dim = {}, {}
    for e in flagged:
        by_cat[e.get("category", "")] = by_cat.get(e.get("category", ""), 0) + 1
        for d in triage(e):
            by_dim[d] = by_dim.get(d, 0) + 1
    return {"total": len(examples), "flagged": len(flagged),
            "unflagged_approved_pool": len(examples) - len(flagged),
            "flagged_by_category": dict(sorted(by_cat.items())),
            "triage_dimensions": dict(sorted(by_dim.items()))}


def safety_eval_subset(examples: list[dict], out_path: Path) -> dict:
    """Write the separate safety evaluation subset (flagged safety/refusal
    examples). These are NEVER included in training splits without explicit
    human approval — this file is for EVALUATION and reviewer training only."""
    subset = [e for e in examples
              if e.get("needs_review") and e.get("category") in SAFETY_CATEGORIES]
    out_path = Path(out_path)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text("".join(json.dumps(e, ensure_ascii=False) + "\n" for e in subset))
    digest_rows = sum(1 for e in subset if e.get("sha256"))
    return {"out": str(out_path), "records": len(subset),
            "with_sha256": digest_rows,
            "note": "safety evaluation subset — excluded from training until "
                    "explicitly approved via review approve --ids-file"}


def load_approved(ids_file: Path) -> set[str]:
    """Explicit human approvals from a JSON list file. Empty/missing file
    means NO approvals — never a permissive default."""
    p = Path(ids_file)
    if not p.exists():
        return set()
    ids = json.loads(p.read_text())
    if not isinstance(ids, list) or not all(isinstance(i, str) for i in ids):
        raise ValueError(f"{ids_file} must be a JSON list of example_id strings")
    return set(ids)


def record_approval(approved_ids: set[str], audit_path: Path, reviewer: str,
                     note: str = "") -> dict:
    """Audit entry for an approval event. `reviewer` is the human's identity —
    the caller must supply it; an empty identity is rejected (no anonymous or
    automated approvals)."""
    if not reviewer.strip():
        raise ValueError("reviewer identity required — approvals are never anonymous")
    entry = {"event": "human_approval", "reviewer": reviewer, "note": note,
             "approved_count": len(approved_ids),
             "approved_ids": sorted(approved_ids),
             "ts": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())}
    audit_path = Path(audit_path)
    audit_path.parent.mkdir(parents=True, exist_ok=True)
    with audit_path.open("a") as f:
        f.write(json.dumps(entry, ensure_ascii=False) + "\n")
    return entry
