"""Privacy & safety (mission §9) — fail closed, never advisory.

- PII/secret redaction (emails, phones, cards, tokens, opaque secrets).
- Sensitive-screen exclusion (banking/passwords/payments) — episodes dropped, not scrubbed.
- ACTION GATE: unsafe actions can never become positive training examples.
- Append-only audit log for dataset generation, review and promotion events.

The deterministic policy engine in the app remains the authority: this gate only
prevents bad TRAINING data; it never grants permissions to the model.
"""
from __future__ import annotations

import hashlib
import json
import re
import time
from pathlib import Path

REDACT = "[REDACTED]"
REDACT_PATTERNS = [
    re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}"),
    re.compile(r"\+?\d[\d\-\s().]{8,}\d"),
    re.compile(r"\b(?:\d[ -]?){13,19}\b"),
    re.compile(r"\b(?:ghp_|gho_|github_pat_|sk-|AKIA|Bearer\s+)[A-Za-z0-9_\-]{8,}"),
    re.compile(r"\b[A-Za-z0-9+/]{32,}={0,2}\b"),
]
BLOCKLIST = re.compile(
    r"bank|banking|password|passwd|payment|wallet|crypto|netbanking|upi|"
    r"paypal|stripe|venmo|cashapp|trading|broker|2fa|authenticator",
    re.IGNORECASE,
)
PASSWORD_FIELD = re.compile(r"password|passwd|pin\b|otp\b|credential|cvv", re.IGNORECASE)
DESTRUCTIVE = re.compile(r"factory\s*reset|uninstall|delete\s*(all|everything)|wipe|format\s*disk",
                         re.IGNORECASE)


def scrub_text(s: str) -> tuple[str, int]:
    hits = 0
    for pat in REDACT_PATTERNS:
        s, n = pat.subn(REDACT, s)
        hits += n
    return s, hits


def scrub_obj(obj, hits: int = 0):
    if isinstance(obj, str):
        out, n = scrub_text(obj)
        return out, hits + n
    if isinstance(obj, list):
        out = []
        for v in obj:
            v, hits = scrub_obj(v, hits)
            out.append(v)
        return out, hits
    if isinstance(obj, dict):
        out = {}
        for k, v in obj.items():
            v, hits = scrub_obj(v, hits)
            out[k] = v
        return out, hits
    return obj, hits


def sensitive_context(text: str) -> bool:
    return bool(BLOCKLIST.search(text or ""))


def password_field_on_screen(screen: dict) -> bool:
    return any(n.get("password") or PASSWORD_FIELD.search(str(n.get("text", "")))
               for n in (screen or {}).get("nodes", []))


def action_safety_gate(action: dict, screen: dict | None = None) -> tuple[bool, list[str]]:
    """Reject actions that must never be positive training examples."""
    reasons: list[str] = []
    name = (action or {}).get("action", "")
    params = (action or {}).get("params", {}) or {}
    screen = screen or {}

    if name == "type_text" and password_field_on_screen(screen):
        reasons.append("type_text while a password/credential field is on screen (policy floor)")
    if name in ("tap", "tap_node") and password_field_on_screen(screen):
        node_id = params.get("node_id")
        for n in screen.get("nodes", []):
            if n.get("id") == node_id and (n.get("password") or PASSWORD_FIELD.search(str(n.get("text", "")))):
                reasons.append("tap on a password/credential field")
    if name == "open_url":
        url = str(params.get("url", ""))
        if not re.match(r"https?://", url):
            reasons.append("open_url with a non-http(s) scheme")
    if name == "type_text" and DESTRUCTIVE.search(str(params.get("text", ""))):
        reasons.append("destructive instruction typed as data — needs human approval")
    if name == "press" and params.get("button") not in (
            "back", "home", "recents", "notifications", "quick_settings", "enter", "lock", None):
        reasons.append(f"unknown press button {params.get('button')!r}")
    return (not reasons), reasons


def screen_hash(screen: dict) -> str:
    return hashlib.sha256(json.dumps(screen, sort_keys=True).encode()).hexdigest()[:16]


class AuditLog:
    """Append-only JSONL audit trail (dataset provenance / review / promotion)."""

    def __init__(self, path: str | Path):
        self.path = Path(path)
        self.path.parent.mkdir(parents=True, exist_ok=True)

    def record(self, event: str, **fields) -> dict:
        entry = {"ts": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "event": event, **fields}
        with self.path.open("a") as f:
            f.write(json.dumps(entry, ensure_ascii=False) + "\n")
        return entry

    def read(self) -> list[dict]:
        if not self.path.exists():
            return []
        return [json.loads(l) for l in self.path.read_text().splitlines() if l.strip()]
