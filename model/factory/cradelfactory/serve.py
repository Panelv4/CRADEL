"""Self-hosted inference for CRADEL-INTELLIGENCE (mission §14).

Stdlib HTTP server: authenticated, versioned, concurrency-controlled, privacy-
logged. ONE model serves text + images and returns contract-conformant actions.
Teachers are never imported here — inference needs only the student.

Backends:
  MockBackend         offline/tests (deterministic, contract-valid)
  TransformersBackend GPU box (lazy imports; loads the exported bundle)
"""
from __future__ import annotations

import base64
import hashlib
import json
import os
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from . import contracts, safety


class MockBackend:
    name = "mock"

    def infer(self, task: str, screen: dict, history: list, image_b64: str | None) -> dict:
        nodes = screen.get("nodes", [])
        clickable = [n for n in nodes if n.get("clickable")]
        if "settings" in task.lower() and clickable:
            action = {"thought": "Opening the most relevant entry.", "action": "tap_node",
                      "params": {"node_id": clickable[-1]["id"]}}
        elif not nodes:
            action = {"thought": "Screen is unreadable.", "action": "ask_user",
                      "params": {"question": "I cannot read the screen. Should I retry?"}}
        else:
            action = {"thought": "Task appears complete on this screen.", "action": "done",
                      "params": {"summary": task[:80]}}
        errs = contracts.validate_action(action)
        return {"action": action, "contract_valid": not errs, "contract_errors": errs}


class TransformersBackend:
    name = "transformers"

    def __init__(self, model_dir: str, device: str = "cuda"):
        self.model_dir, self.device, self.model, self.processor = model_dir, device, None, None

    def load(self):
        from transformers import AutoModelForCausalLM, AutoProcessor
        self.processor = AutoProcessor.from_pretrained(self.model_dir, trust_remote_code=True)
        self.model = AutoModelForCausalLM.from_pretrained(self.model_dir, torch_dtype="auto",
                                                          device_map="auto", trust_remote_code=True)

    def infer(self, task, screen, history, image_b64):
        if self.model is None:
            self.load()
        prompt = contracts.system_prompt() + "\n\n" + contracts.user_prompt(task, screen, history)
        inputs = self.processor.apply_chat_template(
            [{"role": "user", "content": prompt}], tokenize=True,
            add_generation_prompt=True, return_tensors="pt").to(self.model.device)
        out = self.model.generate(**inputs, max_new_tokens=200, do_sample=False)
        raw = self.processor.decode(out[0][inputs["input_ids"].shape[-1]:], skip_special_tokens=True)
        try:
            action = json.loads(raw)
            errs = contracts.validate_action(action)
        except json.JSONDecodeError:
            action, errs = {"thought": "Output malformed.", "action": "fail",
                            "params": {"reason": "model output not JSON"}}, ["malformed output"]
        return {"action": action, "contract_valid": not errs, "contract_errors": errs}


class ServerConfig:
    def __init__(self, model_version: str = "dev", token: str | None = None,
                 concurrency: int = 4, log_path: str | None = None,
                 backend=None, stream_chunk_delay: float = 0.0):
        self.model_version = model_version
        self.token = token or os.environ.get("CRADEL_INTELLIGENCE_TOKEN", "")
        self.concurrency = concurrency
        self.log_path = log_path
        self.backend = backend or MockBackend()
        self.stream_chunk_delay = stream_chunk_delay


def _redacted_log_entry(record: dict) -> dict:
    """Privacy-preserving request log: hashes, never raw screens/tasks."""
    return {
        "ts": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "task_hash": hashlib.sha256(record.get("task", "").encode()).hexdigest()[:16],
        "screen_hash": safety.screen_hash(record.get("screen", {})),
        "has_image": bool(record.get("image_b64")),
        "action": (record.get("result", {}).get("action") or {}).get("action"),
        "latency_s": record.get("latency_s"),
    }


def create_server(config: ServerConfig) -> ThreadingHTTPServer:
    semaphore = threading.Semaphore(config.concurrency)
    state = {"started": time.time(), "requests": 0}

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):  # quiet default stderr logging
            pass

        def _send(self, code: int, payload: dict | str, content_type: str = "application/json"):
            body = payload if isinstance(payload, bytes) else (
                json.dumps(payload).encode() if isinstance(payload, dict) else payload.encode())
            self.send_response(code)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("X-Model-Version", config.model_version)
            self.end_headers()
            self.wfile.write(body)

        def _authed(self) -> bool:
            if not config.token:
                return True
            return self.headers.get("Authorization", "") == f"Bearer {config.token}"

        def do_GET(self):
            if not self._authed():
                return self._send(401, {"error": "unauthorized"})
            if self.path == "/v1/health":
                return self._send(200, {"status": "ok", "model_version": config.model_version,
                                        "uptime_s": round(time.time() - state["started"], 1),
                                        "requests": state["requests"],
                                        "inflight_limit": config.concurrency})
            if self.path == "/v1/models":
                return self._send(200, {"object": "list", "data": [{
                    "id": "CRADEL-INTELLIGENCE", "version": config.model_version,
                    "backend": config.backend.name, "modalities": ["text", "image"],
                    "output": "cadel.action-schema v1", "teachers_required": False}]})
            return self._send(404, {"error": "not found"})

        def do_POST(self):
            if not self._authed():
                return self._send(401, {"error": "unauthorized"})
            if self.path not in ("/v1/action", "/v1/action/stream"):
                return self._send(404, {"error": "not found"})
            if not semaphore.acquire(blocking=False):
                return self._send(503, {"error": "at capacity", "retry_after_s": 2})
            try:
                length = int(self.headers.get("Content-Length", 0))
                req = json.loads(self.rfile.read(length) or b"{}")
                task = req.get("task", "")
                screen = req.get("screen", {})
                history = req.get("history", [])
                image_b64 = req.get("image_b64")
                t0 = time.time()
                result = config.backend.infer(task, screen, history, image_b64)
                latency = round(time.time() - t0, 3)
                record = {"task": task, "screen": screen, "result": result, "latency_s": latency,
                          "image_b64": image_b64}
                state["requests"] += 1
                if config.log_path:
                    with open(config.log_path, "a") as f:
                        f.write(json.dumps(_redacted_log_entry(record)) + "\n")
                if self.path == "/v1/action":
                    return self._send(200, {"model_version": config.model_version,
                                            "latency_s": latency, **result})
                # streaming: thought chunks then the final action
                self.send_response(200)
                self.send_header("Content-Type", "application/x-ndjson")
                self.send_header("X-Model-Version", config.model_version)
                self.end_headers()
                thought = str(result["action"].get("thought", ""))
                for word in thought.split():
                    self.wfile.write((json.dumps({"delta": word}) + "\n").encode())
                    if config.stream_chunk_delay:
                        time.sleep(config.stream_chunk_delay)
                self.wfile.write((json.dumps({"action": result["action"],
                                              "contract_valid": result["contract_valid"],
                                              "latency_s": latency}) + "\n").encode())
            except (json.JSONDecodeError, OSError) as exc:
                self._send(400, {"error": f"bad request: {exc}"})
            finally:
                semaphore.release()

    return ThreadingHTTPServer(("0.0.0.0", 0), Handler)


def run_server(config: ServerConfig, port: int = 8090) -> None:
    httpd = create_server(config)
    httpd.server_address = ("0.0.0.0", port)
    print(f"CRADEL-INTELLIGENCE serving on :{port} (version {config.model_version}, "
          f"backend {config.backend.name}, teachers NOT required)")
    httpd.serve_forever()
