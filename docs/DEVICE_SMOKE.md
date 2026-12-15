# P1-9 — phone-only smoke proof (scripted device run)

**Status: harness ready, device run pending.** Per rule R6, screenshots and the
pulled audit are the only acceptable evidence — this document stays "pending"
until `smoke-artifacts/<ts>/REPORT.md` from a real phone run exists in a
report. Nothing below is a claim that the task passed; it is the script that
would prove it.

## What the script does (no babysitting)

`scripts/device_smoke.sh` drives the whole loop over adb:

1. installs `dist/PhoneAgent-debug.apk` (or reuses the installed app),
2. grants runtime permissions (each grant logged, failures never hidden),
3. launches `dev.phoneagent/.MainActivity` and taps the **Task** tab
   (first launch defaults to Setup),
4. types the task into *"What should PhoneAgent do?"* and taps **Start task**
   (typed input substitutes for speech — the smoke target is the multi-step
   loop; voice input is not scriptable over adb),
5. captures `STEPS` screenshots at `STEP_DELAY` intervals,
6. taps **STOP**,
7. pulls `files/audit/*.jsonl` via `run-as` into `audit.tar`,
8. writes `REPORT.md` whose verdicts are derived only from that evidence:
   `COMPLETED (model emitted done)` / `not completed` / `UNKNOWN` — never an
   assumed success.

Exit code 0 means **evidence collected** (≥3 screenshots + non-empty audit),
not that the task succeeded; the task verdict lives in `REPORT.md`.

## Usage

```sh
# phone connected, unlocked, USB debugging on:
./scripts/device_smoke.sh                        # default task: Open the Settings app
./scripts/device_smoke.sh "Open Clock and set a timer" STEPS=14 STEP_DELAY=15
```

| env | default | meaning |
|---|---|---|
| `APK` | `dist/PhoneAgent-debug.apk` | APK to install |
| `STEPS` | `10` | screenshot count |
| `STEP_DELAY` | `12` | seconds between screenshots (a real device step is ~30–60 s; raise for slow models) |
| `SMOKE_OUT` | `smoke-artifacts/<utc>` | output directory |

Outputs: `screenshots/step-NN.png`, `audit.tar`, `REPORT.md`.

## Honest acceptance (proposal P1-9)

- [ ] one scripted run completes **without manual taps** (script drives
      everything; only precondition is an unlocked, adb-visible phone),
- [ ] ≥3 screenshots + non-empty `audit.tar` in `smoke-artifacts/…/`,
- [ ] `REPORT.md` states the task verdict derived from the audit
      (`done` seen / not seen / UNKNOWN) with device labels,
- [ ] screenshots + audit attached to the Phase-1 report (R6).

Harness tests (run in CI): `python3 scripts/smoke_ui.py self-test` —
node finding against `scripts/fixtures/uiautomator-sample.xml` and report
generation against a synthetic audit tarball, including the UNKNOWN branch
when the audit is missing.
