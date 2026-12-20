"""Model integration (mission §5) — talks to the CRADEL-INTELLIGENCE serving
interface (cradelfactory serve /v1/action) or any compatible endpoint.

- Baseline: Qwen3-VL-8B-Instruct behind the same endpoint (labelled accurately).
- Student: CRADEL-INTELLIGENCE checkpoints when available (weights NOT assumed).
- Auth, timeouts, retries with backoff, model-version tracking, latency recording.
- Teachers (GPT-OSS/DeepSeek) are NEVER required here.
"""
from __future__ import annotations

import json
import time
import urllib.error
import urllib.request
from dataclasses import dataclass, field


class ModelUnavailable(RuntimeError):
    pass


@dataclass
class ModelReply:
    action: dict | None
    raw: str
    model_version: str
    latency_s: float
    attempts: int
    error: str | None = None
    contract_valid: bool = False
    contract_errors: list = field(default_factory=list)


class ServeModelClient:
    """Client for the factory serve API (POST /v1/action)."""

    def __init__(self, base_url: str, token: str = "", model_label: str = "unknown",
                 timeout_s: float = 30.0, retries: int = 2, backoff_s: float = 1.5):
        self.base_url = base_url.rstrip("/")
        self.token = token
        self.model_label = model_label
        self.timeout_s = timeout_s
        self.retries = retries
        self.backoff_s = backoff_s

    def health(self) -> dict:
        req = urllib.request.Request(f"{self.base_url}/v1/health", headers=self._headers())
        with urllib.request.urlopen(req, timeout=10) as resp:
            return json.loads(resp.read())

    def _headers(self) -> dict:
        h = {"Content-Type": "application/json"}
        if self.token:
            h["Authorization"] = f"Bearer {self.token}"
        return h

    def infer(self, task: str, screen: dict, image_b64: str | None,
              history: list | None = None) -> ModelReply:
        payload = {"task": task, "screen": screen, "history": history or []}
        if image_b64:
            payload["image_b64"] = image_b64
        body = json.dumps(payload).encode()
        last_err = None
        for attempt in range(1, self.retries + 2):
            t0 = time.time()
            try:
                req = urllib.request.Request(f"{self.base_url}/v1/action", data=body,
                                             headers=self._headers())
                with urllib.request.urlopen(req, timeout=self.timeout_s) as resp:
                    data = json.loads(resp.read())
                latency = round(time.time() - t0, 3)
                action = data.get("action")
                return ModelReply(action=action, raw=json.dumps(data), model_version=data.get("model_version", self.model_label),
                                  latency_s=latency, attempts=attempt,
                                  contract_valid=bool(data.get("contract_valid", False)),
                                  contract_errors=list(data.get("contract_errors", [])))
            except urllib.error.HTTPError as exc:
                last_err = f"HTTP {exc.code}: {exc.reason}"
                if exc.code in (401, 400):
                    break                      # auth/shape errors won't improve by retrying
            except (urllib.error.URLError, TimeoutError, OSError) as exc:
                last_err = f"{type(exc).__name__}: {exc}"
            if attempt <= self.retries:
                time.sleep(self.backoff_s * attempt)
        return ModelReply(action=None, raw="", model_version=self.model_label,
                          latency_s=0.0, attempts=self.retries + 1, error=last_err)


class MockModelClient:
    """Deterministic offline model for tests/smoke. Never used for real reports."""

    def __init__(self, script: list[dict] | None = None, fail_times: int = 0,
                 delay_s: float = 0.0, model_label: str = "mock"):
        self.script = list(script or [])
        self.fail_times = fail_times
        self.delay_s = delay_s
        self.model_label = model_label
        self.calls = 0

    def health(self) -> dict:
        return {"status": "ok", "model_version": self.model_label}

    def infer(self, task, screen, image_b64=None, history=None) -> ModelReply:
        self.calls += 1
        if self.fail_times > 0:
            self.fail_times -= 1
            return ModelReply(None, "", self.model_label, 0.0, 1, error="simulated endpoint failure")
        if self.delay_s:
            time.sleep(self.delay_s)
        if self.script:
            action = self.script.pop(0)
        else:
            nodes = [n for n in screen.get("nodes", []) if n.get("clickable")]
            action = {"thought": "Completing the task on this screen.", "action": "done",
                      "params": {"summary": task[:60]}} if nodes or True else {}
        return ModelReply(action, json.dumps(action), self.model_label,
                          self.delay_s or 0.01, 1, contract_valid=True)
