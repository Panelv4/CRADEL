# Frozen benchmark baselines (P8)

These files are the **last accepted measurements** of the deterministic JVM
benchmarks — not targets, not estimates (R5). `scripts/benchmark_regression.py`
compares each run's `PhoneAgent/app/build/reports/*.md` against them:

| File | Produced by | Compared cells |
|---|---|---|
| `prompt-benchmark.md` | `PromptBenchmarkTest` | all numeric columns (chars/tokens) |
| `image-payload-benchmark.md` | `ImagePayloadBenchmarkTest` | all **except** the trailing timing columns (`base64 ms`, `assemble ms` — noise by design) |

Gate rules: a grown cell, a missing row, or a new row fails CI. Improvements
pass (re-freeze optional). CI never edits this directory — only a human (or
the agent, visibly) runs:

```bash
python3 scripts/benchmark_regression.py \
  --baseline benchmarks/baseline \
  --current PhoneAgent/app/build/reports \
  --update
```

then commits the diff. The gate's own branches are exercised by
`--self-test`, which CI runs before the comparison.
