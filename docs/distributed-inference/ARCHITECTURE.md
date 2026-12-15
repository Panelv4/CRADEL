# Architecture — optional distributed compute

```
[CRADEL UI / conversation / AgentLoop]
        │  existing LlmBackend HTTP
        ▼
[llama-server 127.0.0.1:8080]   ← tablet Termux, LOCAL mode
        │
        │  only if ComputeMode.DISTRIBUTED and plan.viable
        ▼
[llama-server --rpc phone8:50052,phone4:50052]
        │           │
        ▼           ▼
 [rpc-server]  [rpc-server]     ← Termux on paired phones
```

Three CRADEL engines stay separate:

| Engine | Owns | Must not |
|---|---|---|
| Conversation | Dialogue, compact context, streaming reply | Mutate `TaskSlots` / AgentLoop |
| Task | `AgentLoop`, slots, postconditions, STOP | Steal the chat HTTP call |
| Voice | Listen / speak / interrupt | Stop an unrelated device run |

Distributed inference is **behind** `LlmBackend`. Tokens still enter CRADEL as chat-completions (streamed when the server supports SSE).

## Components (this repo)

- `dev.phoneagent.distributed.WorkerCapabilities`
- `HeterogeneousScheduler` — RAM-weighted shares, exclusions
- `ComputeMode` LOCAL | DISTRIBUTED | AUTOMATIC
- `DistributedInferenceEngine` — mode pick + Termux command strings
- `TermuxGuide.rpcWorkerCommand` / `rpcCoordinatorCommand`

No ggml JNI. No unauthenticated listener inside the APK.

## Device roles (provisional)

| Device | Role if eligible |
|---|---|
| 8 GB tablet | Coordinator (`llama-server`) |
| 8 GB phone | Primary RPC worker |
| 4 GB phone | Secondary worker |
| 2 GB phone | Excluded unless the model cannot fit without it |

## Failure

Worker drop / Wi-Fi loss → llama-server errors → existing `LlmFailure.Unreachable` / HTTP. Chat retries once. Agent loop already fails honest. Fallback: user switches LOCAL (Termux without `--rpc`). Automatic process failover is **not** implemented.
