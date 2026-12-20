"""Dataset preprocessing verification (mission §7).

Offline-verifiable checks over SFT records before training:
  - sequence-length validation against the student's max context
  - assistant-span label masking (only the assistant span is trained)
  - tokenizer compatibility between teachers and the student
  - padding/batching shape invariants of the record format

Sequence lengths are tokenizer-EXACT when a tokenizer is injected (GPU box
prep run). Without tokenizers (offline sandbox) the same code runs with the
documented chars-per-4-chars heuristic and labels its output
"approximate-chars-4" — an approximate length is never reported as exact.
"""
from __future__ import annotations

import json
import math
from typing import Callable

# name -> callable returning a HF tokenizer (GPU box) or None (offline)
TokenizerLoader = Callable[[str], object]

CHARS_PER_TOKEN_APPROX = 4.0


def approx_tokens(text: str) -> int:
    """Approximate token count (chars/4). NEVER presented as an exact count."""
    return max(1, math.ceil(len(text) / CHARS_PER_TOKEN_APPROX))


def record_token_len(rec: dict, tokenizer=None) -> dict:
    """Total input+target length of one SFT record.

    Returns {"tokens": int, "method": "tokenizer" | "approximate-chars-4"}.
    """
    text = "\n".join(m.get("content", "") for m in rec.get("messages", []))
    if tokenizer is not None:
        try:
            n = len(tokenizer.encode(text))
            return {"tokens": n, "method": "tokenizer"}
        except Exception as exc:  # injected tokenizer broken — do not fake exactness
            return {"tokens": approx_tokens(text),
                    "method": f"approximate-chars-4 (tokenizer failed: {type(exc).__name__})"}
    return {"tokens": approx_tokens(text), "method": "approximate-chars-4"}


def assistant_label_check(rec: dict) -> dict:
    """Verify label masking: train ONLY on the assistant span.

    Structure check (offline): exactly one non-empty assistant message last,
    system+user present. Token-accurate span boundaries come from the tokenizer
    on the GPU box; the record format (messages JSONL) masks by role there.
    """
    msgs = rec.get("messages", [])
    roles = [m.get("role") for m in msgs]
    problems = []
    if roles[:1] != ["system"]:
        problems.append("first message is not system")
    if "user" not in roles:
        problems.append("no user message")
    asst = [i for i, r in enumerate(roles) if r == "assistant"]
    if len(asst) != 1:
        problems.append(f"expected exactly 1 assistant message, got {len(asst)}")
    elif asst[0] != len(msgs) - 1:
        problems.append("assistant message is not last")
    elif not (msgs[asst[0]].get("content") or "").strip():
        problems.append("empty assistant content")
    else:
        try:
            action = json.loads(msgs[asst[0]]["content"])
            if not isinstance(action, dict) or not action.get("action"):
                problems.append("assistant content is not an action object")
        except Exception:
            problems.append("assistant content is not valid JSON")
    return {"labels_masked_prefix": not problems,   # system+user masked, assistant trained
            "assistant_span": [asst[0], asst[0]] if len(asst) == 1 else [],
            "problems": problems}


def check_tokenizer_compat(student_id: str, teacher_ids: list[str],
                           load_tokenizer: TokenizerLoader | None = None) -> dict:
    """Teacher/student tokenizer compatibility.

    With `load_tokenizer` (GPU box): actually loads each tokenizer and compares
    vocab sizes / special tokens. Without: reports every entry as
    'offline-unverified' — never claims compatibility it did not verify.
    """
    rows = []
    for tid in list(teacher_ids) + [student_id]:
        entry = {"model_id": tid, "role": "student" if tid == student_id else "teacher"}
        if load_tokenizer is None:
            entry["status"] = "offline-unverified"
            entry["vocab_size"] = None
        else:
            try:
                tok = load_tokenizer(tid)
                entry["status"] = "loaded"
                entry["vocab_size"] = len(tok)
            except Exception as exc:
                entry["status"] = f"load-failed: {type(exc).__name__}: {exc}"
                entry["vocab_size"] = None
        rows.append(entry)
    loaded = [r for r in rows if r["status"] == "loaded"]
    if len(loaded) == len(rows):
        ok = len({r["vocab_size"] for r in loaded}) == 1
        verdict = "compatible" if ok else "different-vocab-sizes"
    else:
        verdict = "offline-unverified"
    return {"rows": rows, "verdict": verdict,
            "note": "teacher tokenizers only matter for teacher-side generation;"
                    " the student trains on tokenized SFT records — mismatch is a"
                    " data-conversion concern, not a load-time crash."}


def verify_dataset(records: list[dict], max_seq_len: int = 8192,
                   tokenizer=None) -> dict:
    """Full preprocessing verification over SFT records."""
    lengths, overlong, label_bad = [], [], []
    for i, rec in enumerate(records):
        rid = rec.get("episode_id") or f"record-{i}"
        rl = record_token_len(rec, tokenizer)
        lengths.append(rl["tokens"])
        if rl["tokens"] > max_seq_len:
            overlong.append({"episode_id": rid, "tokens": rl["tokens"],
                             "max_seq_len": max_seq_len, "method": rl["method"]})
        lc = assistant_label_check(rec)
        if not lc["labels_masked_prefix"]:
            label_bad.append({"episode_id": rid, "problems": lc["problems"]})
    method = "tokenizer" if tokenizer is not None else "approximate-chars-4"
    return {
        "records": len(records),
        "max_seq_len": max_seq_len,
        "length_method": method,
        "max_observed_tokens": max(lengths) if lengths else 0,
        "mean_observed_tokens": (sum(lengths) / len(lengths)) if lengths else 0.0,
        "overlong": overlong,
        "overlong_count": len(overlong),
        "label_check_failed": label_bad,
        "label_check_failed_count": len(label_bad),
        "ok": not overlong and not label_bad,
    }


def batch_shape(records: list[dict], batch_size: int, max_seq_len: int) -> dict:
    """Padding/batching invariants a trainer must satisfy (documented check)."""
    if batch_size < 1 or max_seq_len < 1:
        return {"ok": False, "problems": ["batch_size and max_seq_len must be >= 1"]}
    n = len(records)
    full, rem = divmod(n, batch_size)
    return {
        "ok": True,
        "records": n, "batch_size": batch_size, "max_seq_len": max_seq_len,
        "full_batches": full, "last_batch_records": rem,
        "padding_policy": "dynamic-to-longest-in-batch, truncated at max_seq_len",
        "label_policy": "system+user positions masked to -100; assistant span trained",
    }
