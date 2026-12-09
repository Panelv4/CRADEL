<p align="center">
  <img src="assets/cradel-demo.gif" alt="20-second animated preview of the CRADEL assistant interface; the task shown is simulated and controls no phone" width="320">
</p>

<h1 align="center">CRADEL</h1>
<p align="center"><strong>A user-directed Android assistant with a guarded, observable task runner.</strong></p>

> **Demo notice:** The animation above is an illustrative 20-second preview based on the browser UI in [`demo/`](demo/). The browser demo simulates task actions; it does not control an Android device. In the Android app, task execution uses Accessibility and requires you to start the task.

CRADEL is an Android app that connects to a model endpoint you configure, observes the foreground screen, and can perform supported UI actions through Android Accessibility. A local policy layer evaluates actions before execution. The project is in active development; features and safety detection have limits, and CI tests are not a substitute for real-device testing.

## What CRADEL does

For a device task, the app sends the configured model a task and a screen observation, then processes one structured action at a time. Depending on observation settings, screen context can include accessibility-tree text, a screenshot for vision-capable endpoints, or adaptive observation. Supported action types are defined by the app's action parser and include taps, typing, swipes, scrolling, key presses, app/URL opening, waits, asking the user, and task completion/failure.

The guarded runner checks policy before device actions, requests approval for configured risky actions, and observes again after actions. The UI exposes run status and a STOP control. A screen change is evidence of an observed effect, **not proof the requested goal succeeded**. Deterministic goal verification is currently limited to supported app-launch goals; other task outcomes may remain unverified.

Other implemented app surfaces include conversational chat, optional voice input/replies using Android speech services, configurable model connections, an optional floating orb, local run/audit history, and setup/settings screens. Voice recognition can be provided by an installed Android recognizer; its handling of audio depends on that recognizer. The optional Shizuku integration is not required for core operation.

## Safety and privacy

- **User-started runs:** CRADEL does not start a task on its own. Accessibility access is used while the user runs the assistant/task.
- **Policy gate:** Actions pass through the policy layer. Some high-risk classes are refused outright, including when confirmations are disabled; other risky actions can require approval. Approval and classification behavior is described in the source and can change as the project evolves.
- **Sensitive screens:** Known credential, financial/secrets, and secure-screen cases receive extra handling. Recognition depends on Android accessibility and app metadata and is not comprehensive. Do not assume every banking or credential screen will be detected.
- **STOP and limits:** A stop signal is checked around action execution; task step/time limits and repeated-action/screen loop detection constrain runs.
- **Model connections:** Settings support configurable OpenAI-compatible endpoints, including loopback endpoints for local services such as llama.cpp in Termux. Enable local-only mode to block non-loopback endpoints. A remote endpoint receives the prompt and screen data sent to it; configure only a service you trust.
- **Local data:** The app stores settings, run state, chat and audit information on-device. Review Android permissions and the app's privacy/security implementation before use with sensitive data.

CRADEL is automation software, not a security boundary or a guarantee of safe action. Keep the device visible, review approvals, and use STOP if anything unexpected happens. Do not use it for credentials, payments, or other high-impact actions.

## Requirements and setup

- Android **10 / API 30 or newer** (the app's `minSdk` is 30).
- A model endpoint compatible with the app's configured API format. A local model is optional; hosted endpoints may require an API key.
- Android Accessibility permission for screen observation and gestures. The app also requests other permissions when their features need them, such as notifications and display-over-other-apps for overlays.

### Install

There is **no verified signed release APK published yet**. CI builds a debug APK; do not treat it as a production release. To try a CI build, use the workflow's `CRADEL-debug-apk` artifact and install it at your own discretion. Android may require enabling installation from that source. Maintainers can configure the owner-controlled signing process described in [the release guide](docs/RELEASING.md); publication is complete only after a tagged workflow succeeds and verifies the APK signature.

### Configure a model

1. Install and open CRADEL, then follow **Setup** for the Accessibility service and optional permissions.
2. In **Settings**, configure the endpoint URL, model name, and (if needed) API key; use **Test connection** before starting a task.
3. For a local llama.cpp server, see [the Termux/llama.cpp guide](docs/LLAMA_CPP_GUIDE.md). Keep local services bound to loopback unless you intentionally choose otherwise.
4. Start with a low-risk task, keep the run visible, and verify the result yourself.

## Build and test

The Android project lives in [`PhoneAgent/`](PhoneAgent/). With JDK 17 and the Android SDK installed:

```bash
cd PhoneAgent
./gradlew assembleDebug testDebugUnitTest assembleDebugAndroidTest
```

The main CI workflow runs the debug build, JVM unit tests, coverage reporting, and compilation of the Android instrumentation test APK; it does not execute instrumentation tests. A separate dispatch-only workflow can run `connectedDebugAndroidTest` on an API 30 emulator. CI publishes a debug artifact and collects diagnostic reports; a green JVM build is not a claim of real-device validation.

## Demo

Open [`demo/index.html`](demo/index.html) in a browser. It is an interactive interface preview, not an emulator or a connection to an Android phone. Task actions in the demo are simulated and its disclosure is shown in the page.

## Documentation and reports

- [Benchmark overview](docs/BENCHMARKS.md)
- [Device smoke-test procedure](docs/DEVICE_SMOKE.md)
- [Latency measurements and methodology](docs/LATENCY_BENCHMARK.md)
- [Local llama.cpp setup](docs/LLAMA_CPP_GUIDE.md)
- [On-device gate](docs/ON_DEVICE_GATE.md)
- [Optimization report](docs/OPTIMIZATION_REPORT.md)
- [Collected CI and benchmark reports](docs/reports/)

Reports may describe earlier runs and are not guarantees for your device, model, or current build. Check their dates and methodology before relying on measured values.

## Project identity

The public product name is **CRADEL**. `dev.phoneagent` remains the Android application/package identifier for compatibility; it is an implementation identifier, not a second product name.

## License

Licensed under Apache License 2.0. See [`PhoneAgent/LICENSE`](PhoneAgent/LICENSE).
