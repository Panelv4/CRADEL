# Technical research — distributed Android inference

Sources consulted (2026-12-03):

- llama.cpp RPC README (ggml-org/llama.cpp `tools/rpc`) [1](https://github.com/ggml-org/llama.cpp/blob/master/tools/rpc/README.md)
- DistAI (live repo **PC267/DistAi**, not alex8819/DistAi) [4](https://github.com/PC267/DistAi)
- Third-party write-ups of phone RPC nodes

## llama.cpp RPC

- `ggml-rpc-server` exposes a CPU (or GPU) device over TCP. Coordinator `llama-server --rpc host:port,…` splits **weights and KV** by reported memory (`--tensor-split` optional).
- Upstream labels it **proof-of-concept, fragile, insecure**. Never on an open network.
- Default bind is `127.0.0.1:50052`. LAN bind is an explicit choice.
- This is **pipeline-style layer offload**, not tensor parallelism. Every decode step waits on the slowest hop **plus** Wi-Fi RTT.
- Android is not a first-class RPC host in llama.cpp docs. Termux builds with `-DGGML_RPC=ON` are community / DistAI territory.

## DistAI

- Android app + llama.cpp RPC, auto-discovery, split planner.
- Their own docs: **distributing a model works; it costs speed.** A 7B on PC+phone ≈ 2 tok/s in their notes. Splitting a model that already fits makes it slower.
- RPC: no auth, no encryption. Trusted LAN or USB (`adb forward`) only.
- We do **not** vendor DistAI. We generate Termux commands compatible with the same RPC flag.

## Heterogeneous phones (2 / 4 / 8 GB + 8 GB tablet)

- Physical RAM is not a shared pool. OS reserve ~1.5 GiB (`WorkerCapabilities.OS_RESERVE_MB`).
- 2 GB phone: usable RAM after reserve is typically **below** a useful shard. Scheduler excludes it unless the model cannot fit otherwise — and even then it is likely a net loss.
- Thermal throttling and battery kill on Android make a phone shard the slowest pipeline stage.

## Can the tablet be coordinator?

Yes, **if** Termux on the tablet runs `llama-server --rpc …` and workers run `llama-rpc-server`. CRADEL on the tablet keeps talking to `127.0.0.1:8080/v1`. No APK rewrite of the loop.

## Verified on our hardware?

**No.** Not tested on the four devices in this session.

## Safer implementation

- Pairing allowlist (reuse collab identity later); RPC bind loopback + `adb reverse`, or firewall to paired IPs.
- Same llama.cpp **build and GGUF** on every node.
- Automatic fallback to LOCAL when the plan is not viable or a worker drops.
- STOP still cancels the HTTP call to llama-server (existing OkHttp cancel).
