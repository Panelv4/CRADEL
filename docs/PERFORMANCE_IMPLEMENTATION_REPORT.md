# Performance initiative: instrumentation and pacing implementation report

## Status

Partial implementation, **not production-ready and not a completed initiative**.
Existing screenshot-consent, password, STOP, approval and action policy gates remain.
No new predictive or speculative action execution was added. Android's pre-existing
speculative-first-action feature was not changed. Version checking and event pacing
are separate, **off-by-default experimental** Android settings; neither is a security
boundary nor proven safe on a physical device.

## Changes

- `PhoneAgent/core/agent/.../observation/UiChangeSignal.kt`: conflated, bounded
  accessibility-event revisions and event/quiet waits using monotonic time.
- `PhoneAgent/app/.../service/PhoneAgentAccessibilityService.kt`,
  `observation/SettleWatcher.kt`, `res/xml/accessibility_service_config.xml`: publish
  event/lifecycle invalidations and wait on events instead of polling every 50 ms.
- `PhoneAgent/core/agent/.../agent/AgentModels.kt`: optional `stateVersion`, null for
  platforms that do not provide one. Android `AgentRuntime.kt` records the revision
  before tree traversal, so events during traversal/capture also invalidate the result.
- `PhoneAgent/core/agent/.../service/GuardedActionRunner.kt`: injectable freshness
  check immediately before policy and again following approval and before execution;
  a stale snapshot is blocked and requires a new observation and plan. Android wires
  this to the revision signal only when experimental stale-screen guard is enabled.
  Authorization is also checked again after approval. Both checks are conservative.
- `AgentLoop.kt`: monotonic stage measurements and optional bounded event pacing; the
  event only ends a pacing wait, and the normal post-action observation remains.
  `AppSettings.kt`, `SettingsRepository.kt`, and `SettingsScreen.kt` persist and expose
  the two experimental switches. Cross-platform loops retain their existing defaults.
- `scripts/performance_lab*.py`, `benchmarks/performance_lab/`, `.github/workflows/build.yml`:
  sanitized timing aggregation/import, independent-outcome reporting, test harnesses,
  and Python test CI. `scripts/test_jvm_smoke.sh` compiles and runs focused JVM checks.
- Tests: `UiChangeSignalTest.kt`, `GuardedActionRunnerTest.kt`, `AgentLoopTest.kt`,
  `AppSettingsTest.kt` contain corresponding regression coverage; standalone harnesses
  cover a subset without Gradle.

## Validation actually performed

- Installed JDK 17.0.9 and Kotlin compiler 2.0.21 in temporary directories (not
  committed). `scripts/test_jvm_smoke.sh` **passed** on the real `UiChangeSignal`,
  `Observation`, `GuardedActionRunner`, approval ledger and supporting Kotlin classes.
  Signal checks covered no prior event, pre-subscription event, duplicate, missed,
  late, cancellation, and an unrelated-event wake. Guard checks covered fresh and stale
  versions, a change during approval, denial and expired authorization.
- Python performance-lab tests: **6 passed**. `git diff --check`: passed.
- Full Gradle compilation, Android build, Kotlin JUnit/Gradle suites and emulator tests
  **not run**: JDK is now present, but this sandbox cannot access
  `services.gradle.org` to fetch Gradle or Maven/Google repositories for dependencies.
  Standalone checks do not compile `AgentLoop.kt` or Android bindings and are not a
  substitute. No physical Android, Windows or iOS device was available.

To repeat the focused JVM checks, install JDK 17 and a Kotlin 2.0.21 distribution, then:

```sh
JAVA_HOME=/path/to/jdk KOTLIN_HOME=/path/to/kotlinc scripts/test_jvm_smoke.sh
python3 -B -m unittest discover -s scripts/tests -v
```

In this sandbox JDK was obtained through the `jdk4py==17.0.9.2` PyPI package and the
Kotlin distribution through `npm pack kotlin-compiler@2.0.21`. These are temporary
runtime tools, not new application dependencies. A normal developer/CI environment
must additionally run `cd PhoneAgent && ./gradlew :core:agent:test :desktop:test
assembleDebug assembleDebugAndroidTest` with Android SDK and repository access.

## Measurements

One local JVM microbenchmark run, alternating 24 fixed-wait and 24 event-wait trials,
using a simulated event after approximately 5 ms and an original fixed wait of 40 ms:

| Isolated wait | n | mean | P50 | P95 | P99 |
|---|---:|---:|---:|---:|---:|
| Fixed 40 ms | 24 | 40.24 ms | 40.23 ms | 40.30 ms | 40.31 ms |
| Event signal | 24 | 5.52 ms | 5.39 ms | 6.15 ms | 6.78 ms |

This measures only a deliberately signalled coroutine wait on the local JVM: **not**
Android event delivery, screen settling, model latency, battery, task success, or
end-to-end performance. N=24 gives weak tail estimates. Missing events retain the
original wait; an irrelevant event currently also wakes early. No valid baseline vs
optimized physical-device sample exists, so task completion time, P95/P99, success rate,
CPU, battery and thermal comparisons are **unmeasured**. See the performance-lab
protocol for data collection and privacy requirements.

## Findings and remaining risks

- Events can be delayed, coalesced, missing, duplicated, or unrelated. Revision equality
  only means no event has been received, not that the screen is unchanged. An event
  may arrive immediately after the final check. UI events from approval dialogs or
  overlays can invalidate the snapshot and block an otherwise authorized action.
  Default-off is intentional until event filtering, target revalidation and device
  tests establish acceptable behavior. Fresh screen and task postconditions must still
  be verified; an event or changed hash is not success.
- Event pacing currently accepts irrelevant events as wakeups. The mandatory subsequent
  observation still happens, but can be earlier than intended. Treat the switch as an
  experiment, not a production optimization; verify relevant expected postconditions
  and delayed rendering before considering default-on.
- Incremental tree update investigation: `UiTreeBuilder` numbers nodes by DFS order,
  `lastIndex` holds platform node objects, window/root ordering can change, and a
  partial update can miss password state or cause a node ID to point to a different
  target. Accessibility events do not reliably carry a complete replacement subtree.
  Therefore no incremental tree mutation or cached-node reuse was enabled. A future
  implementation needs stable window-scoped identities, subtree removal/reordering,
  sensitive-field handling, versioned diff synchronization and full-tree recovery on
  dropped/ambiguous events, reconnect, window changes and bounds/identity mismatch.
- The largest **measured historical** latency in the existing repository report was
  local multimodal model latency (107,542 ms average request, 67,516 ms average TTFT),
  but its raw data and a comparable current device baseline are absent. It is a strong
  hypothesis, **not** a current ranking. The new microbenchmark cannot identify the
  largest end-to-end bottleneck. Measure model completion, tree traversal, screenshots,
  settle and dispatch on the target phone before routing or optimization decisions.
- The rest of the initiative—safe concurrent snapshot publication, expected-state
  verification, streaming action parsing, measured model routing, bounded batch
  execution, cross-platform adapters and actual device benchmarking—remains unfinished.
  Do not add predictive execution until the user explicitly permits it and freshness,
  consent, policy and cancellation behavior are established.
