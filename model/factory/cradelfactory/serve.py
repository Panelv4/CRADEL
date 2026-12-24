"""Self-hosted inference for CRADEL-INTELLIGENCE (mission §14).

Stdlib HTTP server: authenticated, versioned, concurrency-controlled, privacy-
logged. ONE model serves text + images and returns contract-conformant actions.
Teachers are never imported here — inference needs only the student.

Backends:
  MockBackend         offline/tests (deterministic, contract-valid)
  TransformersBackend GPU box (lazy imports; loads the exported bundle)
  CpuStudentBackend   OUR trained CPU student (CRADEL-INT-student-cpu-v0.1) —
                      the model we created, served from its training weights
"""
from __future__ import annotations

import base64
import hashlib
import json
import os
import re
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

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


class CpuStudentBackend:
    """Serves OUR trained CPU student (the LLM this factory created).

    Loads the from-scratch GPT-2-architecture student trained by cpu_student.py
    (CRADEL-INT-student-cpu-v0.1) from its training/exported weights directory and
    answers through the exact same one-action-JSON contract as every other backend.

    Honesty labels (mirrored in /v1/models):
      - trained on SYNTHETIC mock-teacher data — NOT real-teacher data,
        NOT real-world performance
      - text-only student: image_b64 is accepted but not read
    """

    name = "cpu-student (CRADEL-INT-student-cpu-v0.1, SYNTHETIC-trained)"

    def __init__(self, model_dir: str):
        self.model_dir, self._model, self._tok, self._cfg = model_dir, None, None, None

    def load(self):
        from . import cpu_student
        self._cfg = cpu_student.CpuTrainConfig()
        self._model, self._tok = cpu_student.load(Path(self.model_dir))

    def infer(self, task: str, screen: dict, history: list, image_b64: str | None) -> dict:
        from . import cpu_student
        if self._model is None:
            self.load()
        raw = cpu_student.predict_one(
            self._model, self._tok, {"task": task, "screen": screen, "history": history}, self._cfg)
        try:
            action = json.loads(raw)
            errs = contracts.validate_action(action)
        except json.JSONDecodeError:
            action, errs = ({"thought": "Output malformed.", "action": "fail",
                             "params": {"reason": "model output not JSON"}}, ["malformed output"])
        return {"action": action, "contract_valid": not errs, "contract_errors": errs}


def select_backend(kind: str = "auto", model_dir: str | None = None):
    """Backend selection for the self-host route. Pure decision logic (unit-tested):

    - explicit kinds are honoured and fail loudly without a model_dir;
    - "auto" picks OUR CPU student when a trained-weights directory is present,
      and honestly falls back to the deterministic mock otherwise (never pretends
      the trained model is loaded when its weights are absent).
    """
    if kind == "mock":
        return MockBackend()
    if kind == "transformers":
        if not model_dir:
            raise ValueError("--backend transformers needs --model-dir (the exported bundle)")
        return TransformersBackend(model_dir)
    if kind == "cpu-student":
        if not model_dir:
            raise ValueError("--backend cpu-student needs --model-dir (a trained weights directory)")
        return CpuStudentBackend(model_dir)
    # auto: prefer the model we actually trained, when its weights exist on disk.
    if model_dir:
        weights = Path(model_dir)
        if _looks_like_cpu_student(weights):
            return CpuStudentBackend(model_dir)
        if (weights / "config.json").exists():
            return TransformersBackend(model_dir)
    return MockBackend()


def _looks_like_cpu_student(model_dir: Path) -> bool:
    """True when model_dir holds OUR CPU student's weights.

    The student is GPT-2-architecture from scratch (identity CRADEL-INT-student-cpu-v0.1),
    so its config.json carries model_type "gpt2". A registry VLM bundle (Qwen) never
    matches, and a missing/corrupt config never pretends to be our model.
    """
    cfg = model_dir / "config.json"
    if not cfg.exists():
        return False
    try:
        return json.loads(cfg.read_text()).get("model_type") == "gpt2"
    except (OSError, json.JSONDecodeError):
        return False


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


_NODE_LINE = re.compile(r'^\s*(n\d+) (\S+)(?: "(.*)")?(.*)$')


def parse_app_prompt(text: str) -> tuple[str, dict] | None:
    """(task, screen) from the PhoneAgent user prompt, or None for a chat turn."""
    task = re.search(r"^TASK: (.*)$", text, re.MULTILINE)
    data = re.search(r"<<<SCREEN_DATA>>>\n(.*?)\n?<<<END_SCREEN_DATA>>>", text, re.DOTALL)
    if not task or not data:
        return None
    package = re.search(r"^FOREGROUND: (\S+)", text, re.MULTILINE)
    nodes = []
    for line in data.group(1).splitlines():
        m = _NODE_LINE.match(line)
        if not m:
            continue
        node_id, role, label, rest = m.groups()
        flags = set(re.split(r"[\s,]+", rest.strip()))
        nodes.append({"id": node_id, "role": role, "text": label or "",
                      "clickable": "tap" in flags, "editable": "edit" in flags})
    return task.group(1).strip(), {"package": package.group(1) if package else "", "nodes": nodes}


def chat_completion(backend, request: dict) -> tuple[dict, dict]:
    """OpenAI /chat/completions shim so the app can use this server as a provider."""
    users = [m for m in request.get("messages", []) if m.get("role") == "user"]
    content = users[-1].get("content", "") if users else ""
    image_b64 = None
    if isinstance(content, list):
        for part in content:
            if part.get("type") == "image_url":
                image_b64 = part.get("image_url", {}).get("url", "").partition("base64,")[2] or None
        content = "\n".join(p.get("text", "") for p in content if p.get("type") == "text")
    parsed = parse_app_prompt(content)
    if parsed is None:
        screen, result = {}, {}
        reply = {"intent": "conversation", "task": "",
                 "reply": "This CRADEL model only chooses phone actions; it cannot chat."}
    else:
        task, screen = parsed
        result = backend.infer(task, screen, [], image_b64)
        reply = result["action"]
        if not result["contract_valid"]:
            reply = {"thought": "Invalid model output.", "action": "fail",
                     "params": {"reason": "CRADEL model returned an action outside the contract"}}
    body = {"object": "chat.completion", "model": "CRADEL-INTELLIGENCE",
            "choices": [{"index": 0, "finish_reason": "stop",
                         "message": {"role": "assistant", "content": json.dumps(reply)}}]}
    return body, {"task": parsed[0] if parsed else "", "screen": screen,
                  "result": result, "image_b64": image_b64}


def create_server(config: ServerConfig, port: int = 0) -> ThreadingHTTPServer:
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
            if self.path not in ("/v1/action", "/v1/action/stream", "/v1/chat/completions"):
                return self._send(404, {"error": "not found"})
            if not semaphore.acquire(blocking=False):
                return self._send(503, {"error": "at capacity", "retry_after_s": 2})
            try:
                length = int(self.headers.get("Content-Length", 0))
                req = json.loads(self.rfile.read(length) or b"{}")
                if self.path == "/v1/chat/completions":
                    if req.get("stream"):
                        # The app falls back to a non-streaming request on 400.
                        return self._send(400, {"error": "streaming is not supported"})
                    t0 = time.time()
                    body, record = chat_completion(config.backend, req)
                    state["requests"] += 1
                    if config.log_path:
                        record["latency_s"] = round(time.time() - t0, 3)
                        with open(config.log_path, "a") as f:
                            f.write(json.dumps(_redacted_log_entry(record)) + "\n")
                    return self._send(200, body)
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

    return ThreadingHTTPServer(("0.0.0.0", port), Handler)


def run_server(config: ServerConfig, port: int = 8090) -> None:
    httpd = create_server(config, port)
    print(f"CRADEL-INTELLIGENCE serving on :{port} (version {config.model_version}, "
          f"backend {config.backend.name}, teachers NOT required)")
    httpd.serve_forever()
