# Network security — distributed inference

## Facts

- llama.cpp RPC has **no authentication and no encryption** (upstream warning).
- CRADEL's generated worker command binds **`127.0.0.1` only**.
- CRADEL's llama-server command also binds loopback.
- `LocalOnlyPolicy` still blocks cloud URLs when local-only is on.
- Collab traffic is ECDH+AES-GCM; **RPC is not collab**.

## Rules

1. Do not pass `--host 0.0.0.0` to `llama-rpc-server` on a phone that joins a public or guest Wi-Fi.
2. Prefer `adb reverse` / USB.
3. If you must use LAN, firewall TCP 50052 to the tablet's MAC/IP and keep the SSID private. CRADEL will not open that hole for you.
4. STOP cancels the HTTP client to llama-server. It cannot remotely SIGTERM a worker; kill Termux on that phone if needed.
5. Never put API keys in RPC flags. RPC does not use them.

## Threat model (honest)

A process that can reach a LAN-bound rpc-server can **read and write tensors**. That is remote code-adjacent. Treat it like exposing a debugger.
