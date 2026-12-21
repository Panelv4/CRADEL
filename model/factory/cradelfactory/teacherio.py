"""Real-teacher inference I/O hardening (mission §2 + §3).

A transport-agnostic client for teacher inference with the production concerns
the mission requires: bounded retries, rate-limit handling (429 / Retry-After),
timeouts, per-batch integrity verification, malformed-output rejection and a
complete error manifest. Transport is INJECTED — unit tests exercise every
policy offline; real hosts are plugged in on a machine that can reach them.

Credential policy: the API key comes ONLY from the environment variable named
by `token_env` (default CRADEL_INFERENCE_API_KEY). It is sent in the
Authorization header and NEVER written to logs, manifests, or error reports.

Every response records the ACTUAL model identifier the endpoint reports —
model identity is never assumed or substituted.
"""
from __future__ import annotations

import hashlib
import json
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Callable

DEFAULT_TIMEOUT_S = 120.0
DEFAULT_ATTEMPTS = 3
DEFAULT_MIN_INTERVAL_S = 0.0     # set >0 to client-side rate-limit
USER_AGENT = "CRADEL-Intelligence-TeacherIO/1"


@dataclass
class TeacherIOConfig:
    base_url: str
    model: str
    token_env: str = "CRADEL_INFERENCE_API_KEY"
    timeout_s: float = DEFAULT_TIMEOUT_S
    attempts: int = DEFAULT_ATTEMPTS
    min_interval_s: float = DEFAULT_MIN_INTERVAL_S
    temperature: float = 0.0
    max_tokens: int = 200
    seed: int = 1337

    def generation_settings(self) -> dict:
        return {"temperature": self.temperature, "max_tokens": self.max_tokens,
                "seed": self.seed, "timeout_s": self.timeout_s,
                "attempts": self.attempts, "min_interval_s": self.min_interval_s}


@dataclass
class TransportResult:
    status: int
    body: dict
    headers: dict = field(default_factory=dict)


class TransportError(Exception):
    """Network/TLS failure — no HTTP response."""


class TeacherIOError(Exception):
    def __init__(self, kind: str, detail: str):
        super().__init__(f"{kind}: {detail}")
        self.kind, self.detail = kind, detail


def openai_chat_messages(task: str, screen_flat: str, history_flat: str,
                         system_prompt: str) -> list[dict]:
    user = (f"TASK\n{task}\n\nCURRENT SCREEN\n{screen_flat}\n\nHISTORY\n{history_flat}\n")
    return [{"role": "system", "content": system_prompt},
            {"role": "user", "content": user}]


class TeacherIO:
    """POST {base_url}/chat/completions with retry/rate-limit/timeout policy.

    `transport(method, url, headers, body, timeout)` returns TransportResult
    or raises TransportError. Real transports: urllib/requests on a network
    that can reach the provider.
    """

    def __init__(self, cfg: TeacherIOConfig, transport: Callable, token: str | None = None):
        self.cfg = cfg
        self.transport = transport
        self._token = token            # injected for tests; prod: read from env by caller
        self._last_call = 0.0
        self.errors: list[dict] = []

    def _headers(self) -> dict:
        h = {"Content-Type": "application/json", "User-Agent": USER_AGENT}
        if self._token:
            h["Authorization"] = f"Bearer {self._token}"
        return h

    def _throttle(self) -> None:
        if self.cfg.min_interval_s > 0:
            wait = self.cfg.min_interval_s - (time.time() - self._last_call)
            if wait > 0:
                time.sleep(wait)
        self._last_call = time.time()

    def complete(self, messages: list[dict], *, example_id: str = "") -> dict:
        """One completion with bounded retries. Returns normalized record:
        {text, model_reported, latency_s, attempts, response_id}.
        Raises TeacherIOError after bounded attempts — never returns fake text.
        """
        body = {"model": self.cfg.model, "messages": messages,
                "temperature": self.cfg.temperature, "max_tokens": self.cfg.max_tokens}
        url = self.cfg.base_url.rstrip("/") + "/chat/completions"
        last_kind = "unknown"
        for attempt in range(1, self.cfg.attempts + 1):
            self._throttle()
            t0 = time.time()
            try:
                res = self.transport("POST", url, self._headers(), body, self.cfg.timeout_s)
            except TransportError as exc:
                last_kind = "network"
                self._log_error(example_id, attempt, "network", str(exc)[:200])
                continue
            latency = round(time.time() - t0, 3)
            if res.status == 429:
                last_kind = "rate-limited"
                self._log_error(example_id, attempt, "rate-limited",
                                f"retry-after={res.headers.get('Retry-After', '?')}")
                time.sleep(min(30.0, float(res.headers.get("Retry-After", 2))))
                continue
            if res.status >= 500:
                last_kind = "server-error"
                self._log_error(example_id, attempt, "server-error", f"status={res.status}")
                continue
            if res.status != 200:
                detail = str(res.body)[:200]
                self._log_error(example_id, attempt, "rejected", f"status={res.status}")
                raise TeacherIOError("rejected", detail)
            try:
                text = res.body["choices"][0]["message"]["content"]
                model_reported = res.body.get("model", "")
            except (KeyError, IndexError, TypeError) as exc:
                last_kind = "malformed-response"
                self._log_error(example_id, attempt, "malformed-response",
                                f"shape: {type(exc).__name__}")
                continue
            return {"text": text, "model_reported": model_reported,
                    "model_requested": self.cfg.model, "latency_s": latency,
                    "attempts": attempt, "response_id": res.body.get("id", ""),
                    "settings": self.cfg.generation_settings()}
        raise TeacherIOError(last_kind, f"exhausted {self.cfg.attempts} attempts")

    def _log_error(self, example_id: str, attempt: int, kind: str, detail: str) -> None:
        self.errors.append({"example_id": example_id, "attempt": attempt,
                            "kind": kind, "detail": detail,
                            "ts": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())})

    def write_error_manifest(self, path: Path) -> Path:
        path = Path(path)
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text("".join(json.dumps(e, ensure_ascii=False) + "\n" for e in self.errors))
        return path


def integrity_check(batch: list[dict]) -> dict:
    """Per-batch integrity verification before the next batch runs (mission §3)."""
    ids = [e.get("example_id", "") for e in batch]
    hashed = sum(1 for e in batch if e.get("sha256"))
    dup_ids = len(ids) - len(set(ids))
    problems = []
    if dup_ids:
        problems.append(f"{dup_ids} duplicate example_ids")
    if hashed != len(batch):
        problems.append(f"{len(batch) - hashed} examples missing sha256")
    digest = hashlib.sha256(
        "\n".join(sorted(e.get("sha256", "") for e in batch)).encode()).hexdigest()
    return {"batch_records": len(batch), "sha256_covered": hashed,
            "duplicate_ids": dup_ids, "batch_digest": digest,
            "ok": not problems, "problems": problems}


def run_batched(items: list[dict], fn: Callable[[dict], dict], batch_size: int = 25,
                on_batch: Callable[[dict], None] | None = None) -> dict:
    """Process items in batches; verify integrity between batches and ABORT the
    batch stream on integrity failure (fail-closed — never keep generating on a
    corrupt batch)."""
    results, done, batches = [], 0, 0
    for i in range(0, len(items), batch_size):
        batch = items[i:i + batch_size]
        out = []
        for it in batch:
            rec = fn(it)
            out.append(rec)
        chk = integrity_check([dict(it, **{"sha256": it.get("sha256", "")}) for it in batch])
        batches += 1
        if on_batch:
            on_batch({"batch": batches, "integrity": chk})
        if not chk["ok"]:
            return {"ok": False, "processed": done, "batches": batches,
                    "results": results, "failed_integrity": chk,
                    "note": "batch stream aborted (fail-closed) — fix data and re-run"}
        results.extend(out)
        done += len(out)
    return {"ok": True, "processed": done, "batches": batches, "results": results}
