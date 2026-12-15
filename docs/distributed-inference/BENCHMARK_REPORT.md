# Benchmark report — local vs distributed

**Status: not run.** No four-device cluster was available in this engineering session. Numbers below would be fabricated if filled in. They are left blank on purpose.

## Protocol (when hardware exists)

Identical: GGUF, quantization, prompt, context length, temperature, greedy or fixed seed.

Configs:

| ID | Topology |
|---|---|
| A | Tablet-only LOCAL |
| B | Tablet + 8 GB phone |
| C | Tablet + 8 GB + 4 GB |
| D | Tablet + all three phones |

Record cold and warm. Repeat ≥5. Report median and range.

Metrics: load time, TTFT, tok/s, total generation, end-to-end task, peak RSS per device, Wi-Fi RTT, thermal, battery, failure rate.

## Results

| ID | TTFT median | tok/s median | Failures | Notes |
|---|---|---|---|---|
| A | — | — | — | pending hardware |
| B | — | — | — | pending hardware |
| C | — | — | — | pending hardware |
| D | — | — | — | pending hardware |

Do not assume D > A. DistAI and llama.cpp RPC docs say capacity can rise while decode **falls**.
