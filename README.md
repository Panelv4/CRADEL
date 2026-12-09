<p align="center">
  <img src="assets/cradel-demo.gif" alt="20-second animated preview of the CRADEL assistant interface; task actions are simulated and no phone is controlled" width="320">
</p>

<h1 align="center">CRADEL</h1>
<p align="center"><strong>Give your Android phone a goal. Stay in control while it works.</strong></p>

CRADEL pairs a model endpoint you choose with Android screen observation and a guarded task runner. Describe a task, follow the run, approve sensitive actions, and stop it when you want. There is no CRADEL-hosted backend or account: connect a compatible remote endpoint or run a local model such as llama.cpp in Termux.

> **Demo preview:** The GIF is an illustrative UI animation, not a real-device recording. The interactive browser demo in [`demo/`](demo/) also simulates task actions and does not control a phone.

## What you can do

| Capability | In the app |
|---|---|
| **Chat and task in one place** | Talk with CRADEL, or give it a clear phone task in plain language. |
| **See the screen** | Use the Android accessibility tree, screenshot-based vision, or adaptive observation. |
| **Act with guardrails** | Supported UI actions pass through the local policy gate; risky actions can ask for approval, and a STOP control is available during runs. |
| **Keep a local record** | Follow run status and review the on-device audit history. |
| **Choose your model** | Configure an OpenAI-compatible endpoint, including a local Termux/llama.cpp server. |

The model proposes one structured action at a time. CRADEL observes the result before continuing; a screen change is an observed effect, **not proof that any requested goal was achieved**.

## Safety at a glance

| Guard | How it works |
|---|---|
| **Approval and refusal** | Policy evaluates actions before execution. Sensitive actions can require your approval; hard-blocked risk classes are refused even if confirmations are turned off. |
| **STOP and run limits** | Stop is available from the run UI, notification, and optional floating control. Step/runtime limits and repeated-action detection constrain a run. |
| **Sensitive screens** | Secure screens and known credential/financial cases receive extra protection. Android and app metadata do not identify every sensitive screen. |
| **Endpoint choice** | Task and screen context go to the model endpoint you configure. Local-only mode can block non-loopback endpoints. |

The app has no CRADEL-operated server or account and includes no analytics SDK. App settings, chat/run state, and audit records are stored on-device. If you use a hosted model, that provider receives the information sent in model requests; check its privacy terms.

## Get started

### Requirements

- Android **10 / API 30 or newer** (`minSdk` 30).
- A compatible model endpoint. A local model is optional; a hosted endpoint may require an API key.
- Accessibility permission for screen observation and gestures. Notifications and display-over-other-apps are optional permissions used by related controls.

### Install and enable Accessibility

There is **no signed release APK published yet**. The repository and CI provide a debug APK for testing; it is not a production release. Download the `CRADEL-debug-apk` artifact from the [debug build workflow](.github/workflows/build.yml) if you want to try the current CI build.

For a sideloaded install on Android 13 or newer—including Android 14—Android may block Accessibility until you allow restricted settings:

1. Open **Settings → Apps → CRADEL** (or **App info** for CRADEL).
2. Tap the **⋮** menu and choose **Allow restricted settings**, then confirm.
3. Return to **CRADEL → Setup → Accessibility service** and enable it.
4. Grant notifications and display-over-other-apps if you want the notification and floating controls.

Then open **Settings** in CRADEL, enter your model endpoint and model name, add an API key if required, and tap **Test connection**. Start with a low-risk task and keep the run visible.

### Local model sizing: a practical 8 GB starting point

The app’s Settings screen gives these rough model-size suggestions for an 8 GB phone:

| Model | Approx. weights | Guidance shown in the app |
|---|---:|---|
| Qwen2.5-3B-Instruct Q4_K_M | ~2.0 GB | Best balance for this task loop |
| Llama-3.2-3B-Instruct Q4_K_M | ~2.0 GB | Alternative |
| Qwen2.5-1.5B-Instruct Q4_K_M | ~1.0 GB | Faster, but weaker at multi-step plans |
| Qwen2.5-7B-Instruct Q4_K_M | ~4.5 GB | Often too slow on an 8 GB phone |

As a rule of thumb, leave room for Android, context, and runtime overhead. These are memory estimates, not speed guarantees; CRADEL measures throughput on the device because performance depends on the phone, quantization, and thermal state. See the [Termux/llama.cpp guide](docs/LLAMA_CPP_GUIDE.md) for setup and model profiles.

## Build, tests, and project layout

The **repository-root `README.md` is the canonical project guide**. `PhoneAgent/` contains the Android Gradle project; `PhoneAgent/README.md` points back here rather than maintaining a second set of instructions. The obsolete `PhoneAgent-complete.zip` source bundle has been removed.

With JDK 17 and the Android SDK installed:

```bash
cd PhoneAgent
./gradlew assembleDebug testDebugUnitTest assembleDebugAndroidTest
```

The last passing saved CI snapshot recorded **454 tests passed (0 failures)** and **91.1% combined core line coverage** ([test report](https://github.com/Panelv4/CRADEL/blob/dfb676390257d37a6e78117417e53d2f622a6dd4/docs/reports/ci/test-results.txt) · [coverage report](https://github.com/Panelv4/CRADEL/blob/dfb676390257d37a6e78117417e53d2f622a6dd4/docs/reports/ci/coverage.txt)). Check the [current Actions runs](https://github.com/Panelv4/CRADEL/actions/workflows/build.yml?query=branch%3Aarena%2Ff6a969b1-phone-agent) for fresh status. The main workflow builds the debug APK, runs JVM tests, and compiles the instrumentation APK; a separate dispatch-only workflow can execute instrumentation tests on an API 30 emulator.

## Limitations

- Determining whether a task truly succeeded is not reliable for every task. A visible change does not prove the requested goal; verify the outcome yourself.
- CRADEL cannot read or act inside many `FLAG_SECURE` screens. Detection of banking, credential, and other sensitive apps relies on Android metadata and is not comprehensive.
- Do not use CRADEL for PINs, passwords, OTPs, payments, or other high-impact actions. Captchas and anti-bot checks are out of scope.
- Voice input uses Android’s installed speech recognizer; its audio handling depends on that service.
- OEM background restrictions and thermal throttling can interrupt or slow long runs.
- No signed release is available yet. See [the maintainer release guide](docs/RELEASING.md) for the owner-controlled signing setup; signing credentials must never be committed or shared in chat.

## More

- [Interactive UI preview (simulated)](demo/index.html)
- [Benchmark overview](docs/BENCHMARKS.md) · [saved CI and benchmark reports](docs/reports/)
- [Device smoke-test procedure](docs/DEVICE_SMOKE.md) · [On-device gate](docs/ON_DEVICE_GATE.md)
- [Optimization report](docs/OPTIMIZATION_REPORT.md)
- [Apache License 2.0](PhoneAgent/LICENSE)

The public product name is **CRADEL**. `dev.phoneagent` remains the Android package/application identifier for compatibility.
