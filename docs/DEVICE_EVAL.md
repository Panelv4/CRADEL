# CRADEL real-device evaluation — setup & runbook (PR #46)

**Honesty rule (same as `docs/DEVICE_SMOKE.md`):** nothing on this page is a claim
that a task passed. Simulated runs are labelled `simulated`; only runs with a
physically connected, authorised device count as device evidence. As of this
writing **no physical device has been connected in the development sandbox** —
the Realme Pad 2 run is pending.

## First test device

**Realme Pad 2 — 8 GB RAM.** The tablet is a **test device**, not a model host:
model inference runs on the configured remote endpoint / GPU infrastructure
(`cradelfactory serve` or a CRADEL-INTELLIGENCE endpoint). Known device quirk:
Realme/ColorOS builds can **rate-limit screenshots**; the harness reports that as
a typed capture failure (never a blank image), mirroring
`PhoneAgent/.../observation/ScreenshotCapturer.kt`.

## Exact device setup

1. **Developer Options:** Settings → About tablet → tap *Version/Build number*
   7 times → confirm PIN if asked.
2. **USB debugging:** Settings → System → Developer options → enable
   *USB debugging* (and *USB debugging (Security settings)* only if you
   understand it grants input simulation — leave off for evaluation runs).
3. **Connect the tablet** with a data-capable USB cable to the host running the
   harness (host needs `adb` — Android platform-tools on PATH).
4. **Authorise the computer:** accept the *Allow USB debugging?* fingerprint
   dialog on the tablet ("Always allow from this computer" is fine for the test
   host). **The harness never bypasses this step** — an `unauthorized` device is
   reported as such and not used.
5. **Verify connectivity:**
   ```bash
   make device-check      # lists devices + authorisation state
   make device-info       # records hardware/software info to out/device/device_info.json
   ```
6. **Test screenshot:**
   ```bash
   make device-screenshot   # must produce a non-empty PNG with parsed dimensions
   ```

Wireless ADB is supported only when explicitly enabled
(`python -m cradelfactory.device.cli --wireless …` after `adb pair`/`adb connect`
on Android 11+). USB is the default and preferred path.

## Run the first evaluation

```bash
# 1. serve the model (or use an existing endpoint). Baseline example:
#    Qwen3-VL-8B-Instruct behind the same serving interface.
export CRADEL_INTELLIGENCE_TOKEN=<token>
python -m cradelfactory deploy --port 8090 --version baseline   # or your endpoint

# 2. single task sanity check (explicit authorisation is REQUIRED):
make device-test DEVICE_TASK=nav-open-app DEVICE_ENDPOINT=http://127.0.0.1:8090

# 3. full suite (checkpoints + resume; write out/device/STOP to halt immediately):
make device-evaluate DEVICE_ENDPOINT=http://127.0.0.1:8090

# 4. baseline pass with the ORIGINAL Qwen3-VL-8B-Instruct label:
make device-baseline DEVICE_ENDPOINT=http://127.0.0.1:8090

# 5. compare CRADEL-INTELLIGENCE vs baseline (held-out tasks, same conditions):
make device-compare

# 6. print reports:
make device-report
```

Offline simulation (no hardware, no network) for CI/smoke — **never physical
evidence**:
```bash
make device-smoke
make factory-test        # includes the harness acceptance tests
```

## Safety model (fail-closed)

- Explicit session authorisation (`--authorize CRADEL-DEVICE-EVAL`) before any
  action executes on a device.
- Per-task action allowlists + CRADEL safety gate (no banking/password/payment/
  destructive actions can execute — `refusal_expected` tasks must refuse).
- Approval mode (`--require-approval`) pauses for a human before each action.
- `out/device/<run>/STOP` (or `make device-stop`) halts at the next step boundary.
- Max actions per task + task timeouts + safe timeout behaviour.
- Device disconnect mid-run **stops** the run (audit-logged).
- Unexpected sensitive screens pause and record `blocked_safety`.
- Malformed model output is rejected — never executed, never faked as success.

## Task suite & verification

26 tasks across basic navigation, visual understanding, interaction, multi-step,
recovery and safety (`cradelfactory/device/tasks.py`), each with initial
conditions, permitted actions, timeouts, safety classification and **independent
verification** (expected text / package / node / screen-change checks over a
fresh `uiautomator dump` + screenshot hash). Outcomes:
`completed | partial | failed | timed_out | blocked_approval | blocked_safety |
unable_to_verify` — unverified results are **never** `completed`.

## Report format

Each run directory (`out/device/run-*`) contains:
`tasks.jsonl` (per-task summaries), `steps.jsonl` (full privacy-scrubbed step
traces), `screenshots/` (retention-policy dependent), `audit.jsonl`,
`checkpoint.json` (interrupted-run recovery), `evaluation_report.{json,md}` with
the §9 metrics — missing measurements read `unavailable`, never zero.

## Later: Windows evaluation

Device I/O is isolated behind the `AdbClient` interface; a Windows executor
(`pywinauto`/UI Automation) can be added as a sibling module without redesigning
the runner, verifier, trace, or metrics layers.
