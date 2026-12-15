# Repository audit — distributed inference

Date: 2026-12-03. Branch `arena/c81ef63b-phone-agent`.

## Existing LLM interfaces

- `LlmBackend` in `PhoneAgent/core/agent/.../llm/OpenAiCompatBackend.kt`: `complete`, `completeVision`, now `completeStreaming`.
- `createBackend(ProviderProtocol, ...)` → `OpenAiCompatBackend` or `GeminiBackend`.
- Chat and the agent loop share this seam. No second LLM stack.

## Current local inference

- **Not in-process llama.cpp.** Default is Termux `llama-server` on `http://127.0.0.1:8080/v1` (`AppSettings.DEFAULT_BASE_URL`, `localOnly = true`).
- `TermuxGuide` generates `llama-server --host 127.0.0.1` (never `0.0.0.0`).
- `BackendKind.ON_DEVICE` exists and **refuses** to start a run (`runRefusal()`). There is no JNI GGUF loader in the APK.
- `ModelStore` verifies GGUF checksums on disk; it does not load tensors.

## llama.cpp integration

- HTTP OpenAI-compatible client only.
- Grammar / `json_schema` / optional `tools[]`.
- No `GGML_RPC`, no `llama-rpc-server` binary bundled.

## Android services

- `AgentService` foreground special-use: one `AgentLoop` at a time, STOP, overlay, wake lock.
- Accessibility service for UI automation.
- Collab: `CollabNode` + `TcpCollabTransport` + ECDH pairing (`CollabCrypto`) for **task** collaboration, not tensor RPC.

## Networking

- `network_security_config.xml` allows cleartext **only** for localhost.
- `LocalOnlyPolicy` blocks non-loopback when `localOnly` is on.
- Collab TCP is paired and encrypted. llama.cpp RPC (upstream) is **not**.

## Safety

- Policy engine, approvals, STOP, audit log, task authorization tracker.
- Distributed mode must not bypass these. Inference RPC is a sidecar; actions still go through `GuardedActionRunner`.

## Tests / CI

- `:core:agent:test` via `coverageReport` in `.github/workflows/build.yml`.
- No device farm for four-phone clusters.

## Reuse vs rewrite

Reuse: `LlmBackend`, Termux loopback server, collab pairing crypto, STOP, policy.
Do **not** rewrite the agent loop to speak ggml-rpc. Coordinator remains `llama-server --rpc …` behind the existing HTTP client.

## Required changes (implemented in this cut)

- Scheduler + capability model (JVM).
- Termux RPC command generators (loopback bind).
- Docs. Hardware execution: **pending**.
