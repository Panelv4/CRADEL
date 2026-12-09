# Collected reports

CI-generated diagnostics and benchmark outputs are stored here so the repository root stays focused on project entry points. These files are snapshots from particular runs, not current guarantees.

- `ci/` — unit-test summary, coverage-gate output, and Gradle diagnostics collected by CI.
- `benchmark/` — prompt/image-payload benchmark output and machine-readable device measurements.

Benchmark suite definitions and fixtures remain in the top-level `benchmarks/` directory; they are inputs, not reports. For context and methodology, see [`../BENCHMARKS.md`](../BENCHMARKS.md) and [`../LATENCY_BENCHMARK.md`](../LATENCY_BENCHMARK.md).
