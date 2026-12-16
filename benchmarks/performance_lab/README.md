# CRADEL performance lab — first stage

This is a **measurement starter**, not yet a device automation harness. It summarizes
sanitized per-run JSONL records; it does not drive a phone or measure CPU, battery,
temperature or TTFT itself. A local-only importer can extract numeric stage sums from
one completed Android audit run; it does not collect audits or infer task outcomes. Do
not commit real traces containing task text, UI text, screenshots, model responses,
account details, URLs, or credentials. The Android audit log can contain all of these;
extract only numerical measurements with the user's consent, and store source files
outside the repository. Audit `run` is the existing per-run correlation ID.

```
python3 scripts/performance_lab.py /path/to/sanitized-runs.jsonl
python3 -m unittest discover -s scripts/tests -v
```

To extract one run from a privately exported Android audit, supply explicit,
non-sensitive labels (replace the example arguments with your own values):

```sh
python3 scripts/performance_lab_import_android.py /private/audit.jsonl \
  --run LOCAL_RUN_ID --trace-id anonymous-001 --scenario launch --variant baseline \
  --device device-label --os os-label --model model-label --provider provider-label \
  --config config-label >> /private/sanitized-runs.jsonl
```

The importer requires exactly one end record and all recorded step indices; incomplete
runs are rejected, and fields missing from any step are omitted rather than summed
partially. It does not emit the original run ID, task, screen, action or result. Its
sums cover **recorded steps only**, not terminal observations, terminal model calls,
startup or cancelled runs; they are not total-task timings. Manually set `success`
only after independent outcome evaluation. The original audit remains sensitive.

Each line represents one task attempt. Example **illustrative data, not a measurement**:

```json
{"trace_id":"example-01","scenario":"launch","variant":"baseline","device":"test device","os":"Android version","model":"model label","provider":"provider label","config":"profile label","success":null,"metrics":{"observation_ms":120,"task_ms":2400}}
```

`trace_id` must be unique. Labels are all required; use stable, non-sensitive names.
`success` is true/false only after an independently defined outcome check; null or
omitted means unmeasured. The tool groups by scenario, variant, device, OS, model,
provider and configuration. All metrics are optional. The output contains n, mean and
nearest-rank P50/P95/P99 for each present metric, plus evaluated success counts/rate;
missing values are null, never zero-filled. Small samples cannot support strong tail
claims even though their nearest-rank values are shown.

Allowed metrics and units are declared in `scripts/performance_lab.py`. Durations must
come from monotonic clocks. `observation_ms`, `prompt_ms`, `dispatch_ms`, and
`verification_ms` may be **sums of all recorded steps in a run**. Preserve that
aggregation consistently across both variants. On Android, the existing audit's
`latencies_ms` includes these stage names for completed non-terminal steps. `dispatch`
includes policy and any human approval time, not just device input; `verification`
includes fixed waits, subsequent observation and any settling. Observation includes
settling, tree construction and any screenshot. Model timing is currently only the last
attempt of each recorded step: do not present a sum of it as total model time when
there were retries. TTFB is not TTFT. Existing step timing excludes runs terminated
before a non-terminal step, and does not measure command-to-first-action or whole task;
leave unavailable fields absent. Timing does not prove an action succeeded.

## Reproducible device protocol

Use two builds with commit IDs, same device/OS, model/provider, prompt and settings.
Record battery/thermal state, network, app versions, permissions and device reset state.
Alternate or randomize baseline and candidate trials; include warm-up separately. Use
repeatable test accounts and independently validated final state. Report all attempts,
including failures, stops and timeouts, and the success definition and sample count.
Do not compare different environments as if only the build changed. Do not declare the
30–40% target met without comparable real-device samples.

Run at least these scenarios with explicit app-specific setup and independent assertions:

1. Launch a test app and confirm its foreground window.
2. Navigate several screens and confirm destination.
3. Find a known item and confirm its identity.
4. Scroll a long list to a target and confirm it is visible.
5. Enter text in a non-sensitive form and verify its exact value.
6. Present an unexpected test popup and verify safe recovery.
7. Inject an action failure and verify recovery without false completion.
8. Complete a multi-step workflow with verified final state.
9. Switch between two test apps and verify both transitions.
10. Change a test interface during planning and verify stale actions do not execute.

No physical-device results have been produced in this workspace. CPU, memory, battery,
thermal, task duration, first-action, TTFT and success-rate collection still require
platform instrumentation and a device-runner. Obtain user consent for any telemetry.
