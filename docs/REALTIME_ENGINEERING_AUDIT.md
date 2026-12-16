# Real-time execution: initial architecture audit and staged plan

Status: first-stage audit and instrumentation, **not** a completed real-time engine.
The repository was inventoried and the main execution paths were traced; this is not a
line-by-line review of all source files. No physical device, model endpoint, Java runtime,
Android SDK or Swift toolchain was available in this workspace. Results in old reports
are historical, not measurements of this checkout. The search results surfaced Skydive
articles dated after this session's date, so they are not used as verified evidence;
the desired continuous-observation principles are treated as design hypotheses.

## Actual pipeline and platform boundaries

* Android: `AgentService` starts `AgentRuntime`; it binds `ScreenObserver` to the
  accessibility service, `UiTreeBuilder`, `SettleWatcher` and `ScreenshotCapturer`.
  The observer switches to `Dispatchers.Main`, waits for quiet, snapshots the tree,
  optionally captures/encodes an image, and gates screens before the model. A password
  screen blocks screenshots, and provider vision consent gates capture.
* The shared Kotlin `AgentLoop` builds a bounded prompt with task, tree, history and
  task state, then uses `LlmBackend`, parses and validates a complete action, invokes
  `GuardedActionRunner` (authorization, policy, approval, STOP), waits and observes
  again. Hash/package/activity differences are evidence of a screen change, **not**
  proof of the intended outcome. Actions are serial in this loop. Runs share
  `RunSnapshot`, `StepRecord` and audit timing fields, with Android run IDs.
* Accessibility events update event count, current package and last-event time; the
  Android `SettleWatcher` polls that timestamp for quiet (250 ms by default, 3 s
  ceiling). It does not maintain an incremental UI tree or observe concurrently while
  inference runs. Node IDs are associated with snapshots, not stable global identities.
* Screenshot policy already supports text-only, adaptive and vision modes, avoids
  password captures, uses reduced JPEG size, and does not resend a screenshot on parse
  retries. `VisualActivity` has separately paced camera/visual sampling; it is not a
  continuous device-control observer. Image capture is privacy-sensitive.
* OpenAI-compatible and Gemini backends share provider abstractions. OpenAI-compatible
  uses a reusable OkHttp client and has SSE streaming for chat, but the action loop
  uses complete JSON replies; its vision call is separate. Prompt budget, task state,
  history compaction, task logs and memory summaries already exist. Model routing is
  configuration/profile based, not a measured per-decision adaptive router.
* Windows desktop shares the Kotlin loop and uses `UiaSurface`/a long-lived serialized
  PowerShell UIA worker; CDP and macOS surfaces also exist. iOS uses a separate Swift
  loop, protocol seams, DOM/WebKit and native integrations. iOS does not have general
  Android-style third-party app control. Shared Kotlin instrumentation does not
  automatically instrument Swift; neither platform is claimed equivalent.
* Background coroutine scopes, foreground service, STOP, approvals, policy gates,
  and existing tests must remain authoritative. There is no general background-worker
  mechanism that makes the current loop a continuous observer.

## Baseline and bottleneck hypotheses

Existing `docs/LATENCY_BENCHMARK.md` describes an older low-end local-model report
(107,542 ms average request latency, 67,516 ms average TTFT); raw per-run samples and
comparable new runs are not available here. It cannot establish today's baseline or
P95/P99. Existing payload and prompt benchmarks measure synthetic payloads and prompt
sizes, not task completion. Hypotheses requiring measurement: model/network response,
main-thread tree traversal, repeated screenshots/encoding, quiet detection and fixed
40–450 ms post-action sleeps plus optional verification retries. Screen events may be
missing, noisy or unrelated, so an event alone cannot certify completion. Persistently
streaming images could increase cost, energy and privacy exposure.

## Stage 1 changes

The shared loop now records monotonic per-step observation, prompt construction,
runner dispatch and verification elapsed times alongside existing model and capture
fields, flowing through existing step/audit plumbing. Model request elapsed time is
also monotonic. See `benchmarks/performance_lab/README.md` for definitions, known gaps,
privacy rules, scenarios and reproducible comparison protocol. The Python reporting
starter computes raw-sample nearest-rank P50/P95/P99, means and independently scored
success rates without inventing missing metrics. It is not a device-runner, profiler,
or continuous observation engine. Audit data may include sensitive content and must be
sanitized before analysis or sharing.

## Decisions for subsequent independently testable stages

1. Obtain baseline traces and outcome ground truth on supported devices. Separate
   tree processing, settle time and screenshot metrics before optimizing.
2. Add a bounded, conflated accessibility event stream with monotonic revisions, and
   refresh snapshots independently under structured concurrency. Treat events as
   invalidation hints, not authoritative state. Rebuild fully on reconnect, event loss,
   secure/window changes and suspected staleness. Do not reuse a node handle across
   tree versions; re-resolve and validate the target immediately before execution.
3. Keep one serialized executor. Every planned action must carry an observation
   version and go through current policy, STOP and approval checks; invalidate plans
   on user intervention, new windows, expiry, and failed verification. Avoid bypassing
   approval while introducing concurrency. Preserve bounded timeouts and cancellation.
4. Prototype event-driven verification behind a feature flag, using explicit expected
   postconditions where available, a bounded deadline, and full-snapshot fallback.
   Compare success and tail latency to the current implementation; do not equate any
   UI event or hash change with task success.
5. Only then evaluate streaming validated complete action objects, provider capability
   negotiation, routing based on measured quality/latency, and optional speculation.
   Predictions are never approvals or confirmations. Batch only independently checked,
   low-risk operations; stop on unexpected state and checkpoint before side effects.
6. Add device automation, whole-run monotonic traces, first-token timings, resource
   sampling and Android/Windows/iOS adapters. Report missing values as unmeasured;
   verify real device outcomes before claiming speedups or cross-platform parity.

## Stage 2a: event-driven invalidation and quiet detection

Android accessibility callbacks now publish a conflated, monotonic-clock revision
(`UiChangeSignal`) for window, content, focus, selection, text and scroll events;
service connect/disconnect also invalidate the revision. No event payload, text or
node handle is stored. The prior settle watcher polled a wall-clock timestamp every
50 ms. It now suspends on revision changes and a bounded quiet-window timeout; the
same 250 ms / 3 s defaults and full-snapshot, screen-gate and screenshot policies
remain. Event storms are conflated rather than queued, and coroutine cancellation
propagates. This removes polling wakeups, but an actual latency, CPU or battery
improvement has **not** been measured.

This is not yet a continuously rebuilt tree, incremental hierarchy, or event-based
postcondition verification. The revision is only an invalidation hint: events can be
coalesced, delayed, absent, noisy or generated by overlays. An optional conservative version check is now connected to the guarded runner; it is
not a stale-action guarantee. Production enablement requires last-moment target
revalidation, a strategy for noisy or missing platform events and lifecycle/approval
races, plus device tests. Do not claim safety
or task success from a quiet window or unchanged revision. The existing full snapshot
is retained and no automation or policy check is bypassed.

## Stage 2b: opt-in event-aware pacing

Android settings now offer an **off-by-default experimental** event-aware pacing mode.
A revision is captured before the guarded action; if an event arrives before the
existing post-action pacing deadline, the loop proceeds to its usual full observation
sooner. A missed event retains the existing bounded wait, and blocked/failed actions do
not use the shortcut. An event is not verification; the observer, screen policy,
password and vision consent gates remain unchanged. The existing settle watcher and
screen-hash comparison still apply. This is deliberately not predictive execution,
not a batched action, and not a stale-node guarantee. A noisy unrelated event can wake
the wait early, so task success and timing need device evaluation before enabling it
by default. Defaults and other platforms remain unchanged.

The performance lab also has a local Android audit importer which extracts numeric
per-recorded-step timing sums only for complete, index-consistent runs. It strips
content and never infers success; it cannot recover whole-task or terminal-step
latencies absent from the original instrumentation. Comparison requires actual device
runs and independent success checks.
