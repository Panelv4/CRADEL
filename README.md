# CRADEL

<p align="center"><img src="docs/media/cradel-home.gif" alt="CRADEL home screen" width="360"></p>

**An open-source AI agent for your Android phone and desktop.** Choose your model, give it a task, and watch it navigate supported interfaces—with an accessibility-first design and a policy layer between the model and your device.

[Download Android APK](https://github.com/Panelv4/CRADEL/releases/download/v0.5.0/CRADEL-android-debug-0.5.0.apk) · [Download Windows installer](https://github.com/Panelv4/CRADEL/releases/download/v0.5.0/CRADEL-desktop-0.5.0-e9b3d4c.exe) · [All releases](https://github.com/Panelv4/CRADEL/releases) · [Setup guide](PhoneAgent/README.md) · [How it works](#how-it-works)

> **Early software.** The v0.5.0 APK is a debug build signed with a temporary key, so it will not install over older CRADEL builds; uninstall first. The Windows installer is unsigned; your device may warn before installation. Sign-in is not yet active in this build (see the release notes). Test with non-sensitive accounts and tasks, and keep the stop control within reach.

## Try it on Android

1. **Install and enable Accessibility.** Download the [APK](https://github.com/Panelv4/CRADEL/releases/download/v0.5.0/CRADEL-android-debug-0.5.0.apk), allow installation from your chosen source, then enable CRADEL’s accessibility service in **Setup**. Some Android versions require **App info → Allow restricted settings** first. Enable the overlay if you want the floating orb and STOP control.
2. **Connect a model.** In Settings, configure a supported OpenAI-compatible or Gemini provider and API key; remote providers require turning off local-only mode and acknowledging the privacy warning. Alternatively run a compatible local model with Termux + llama.cpp. [Local setup →](PhoneAgent/README.md#running-the-model-locally-termux--llamacpp)
3. **Start small.** Type a device task or tap the orb and say **“CRADEL do open Settings.”** Watch the run and use STOP if needed. Availability and latency depend on the device, model, app and permissions.

**Windows:** install the [unsigned v0.5.0 build](https://github.com/Panelv4/CRADEL/releases/download/v0.5.0/CRADEL-desktop-0.5.0-e9b3d4c.exe). SmartScreen may warn. See the [desktop guide](PhoneAgent/docs/DESKTOP.md) for surfaces, configuration and build instructions.

## Why CRADEL?

- **Android-native control:** reads an accessibility tree and can tap, scroll, type and navigate supported apps—not just chat about the screen.
- **Choose your model:** use a configured cloud provider or a local OpenAI-compatible endpoint. After local components and model weights are installed, text-only tasks can run without sending requests to a cloud model; voice recognition and other integrations may have separate network behavior.
- **Guardrails in code:** policy checks, user approvals and STOP sit between a proposed action and execution. Screens and apps identified as sensitive can be blocked; password-field text is withheld and password typing is refused.
- **Shared agent core:** Android and the Kotlin/JVM desktop shell share planning and policy components. Windows UI Automation, macOS Accessibility and browser surfaces have different capabilities and maturity.

### Safety is a design goal, not a guarantee

Banking/UPI app detection uses package and activity heuristics and can miss apps. Protected screens and platform behavior vary; never assume every sensitive screen will be detected. Configure a denylist, review approvals, and do not rely on CRADEL to handle banking, passwords or payments. See the [safety model and limitations](PhoneAgent/README.md#safety-model).

## How it works

```text
Your task → Observe UI → Model proposes an action → Policy / approval → Execute → Observe again
```

The agent uses the accessibility tree first; optional screenshots are subject to provider consent and screen restrictions. It checks for visible changes after actions, but a changed screen alone is **not proof** that the requested task succeeded. [Architecture and performance audit →](docs/REALTIME_ENGINEERING_AUDIT.md)

## Platform status

| Platform | Status |
|---|---|
| **Android** | Primary implementation; Accessibility-based device control, optional screenshots, local or configured remote model. Requires Android 11+ and user-granted permissions. |
| **Windows** | Kotlin/JVM desktop app with Windows UI Automation; installer is unsigned. |
| **macOS** | Desktop Accessibility adapter; build and permissions required. |
| **iOS** | Separate prototype with an in-app browser and native integrations. It **cannot** arbitrarily control other iOS apps like Android Accessibility. [iOS details →](ios/README.md) |

## Build and contribute

```bash
cd PhoneAgent
./gradlew :core:agent:test :desktop:test  # JDK 17
./gradlew assembleDebug                   # Android SDK required
```

The latest branch APK is also available from the [Android Actions workflow](https://github.com/Panelv4/CRADEL/actions/workflows/build.yml) as a build artifact. [Performance lab](benchmarks/performance_lab/README.md) · [Device test plan](docs/DEVICE_SMOKE.md) · [Previous detailed README](docs/legacy-root-readme.md)

Have a reproducible task or device issue? Open an issue with your device, Android version and redacted logs. Never include screenshots of private data, API keys or full audit logs without reviewing them.

**License:** [Apache 2.0](PhoneAgent/LICENSE).
