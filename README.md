# CRADEL
### A Human-Supervised Action Runtime for AI Agents

**Models propose. Policy decides. People stay in control.**

CRADEL is an open-source AI agent runtime that enables language models to interact with supported digital interfaces through a controlled, observable, and policy-enforced execution system.

Instead of allowing an AI model to directly control a device, CRADEL introduces a deterministic safety layer between model reasoning and real-world actions. Every proposed action is parsed, evaluated against application-level policies, and either allowed, submitted for human approval, or denied.

What began as an Android phone agent is evolving into a cross-platform architecture spanning Android, iOS, and desktop environments.

**The core idea: an intelligent agent should not just know what to do. It should have a reliable, verifiable, and accountable way to do it.**

[GitHub Repository](https://github.com/Panelv4/CRADEL) · [Android CI](https://github.com/Panelv4/CRADEL/actions/workflows/build.yml) · [iOS CI](https://github.com/Panelv4/CRADEL/actions/workflows/ios.yml) · [Desktop CI](https://github.com/Panelv4/CRADEL/actions/workflows/desktop.yml)

---

## 1. The Problem

AI models are becoming increasingly capable of understanding instructions, reasoning through tasks, and generating structured actions.

However, connecting an AI model to an operating system introduces a different set of challenges.

An agent that interacts with real interfaces must deal with:

- Dynamic interfaces and incomplete observations.
- Incorrect or ambiguous model-generated actions.
- Prompt injection through untrusted interface content.
- Sensitive operations involving credentials, payments, permissions, and personal information.
- Actions that execute successfully but fail to produce the intended result.
- The absence of transparent, inspectable execution histories.

Most importantly, a model's ability to propose an action does not mean it should have the authority to execute it.

CRADEL explores a different architecture: **separate intelligence from authority.**

The language model handles reasoning. The application controls permissions, evaluates risk, manages approvals, executes actions, and verifies outcomes.

This separation is the foundation of CRADEL.

## 2. How CRADEL Works

Every agent task follows a controlled execution cycle:

1. **Observe:** Capture a structured representation of the supported interface.
2. **Reason:** Send the task and observation to the configured language model.
3. **Parse:** Convert the model's response into a validated, predefined action.
4. **Evaluate:** Pass the proposed action through the deterministic policy engine.
5. **Authorize:** Allow the action, request human approval, or reject it.
6. **Execute:** Perform the authorized operation through the platform-specific adapter.
7. **Verify:** Observe the interface again and check whether the expected state change occurred.
8. **Audit:** Record the relevant decisions, approvals, execution events, and outcomes.

The architecture can be summarized as:

**User Intent → Model Reasoning → Structured Action → Policy Evaluation → Human Approval → Execution → Verification → Audit**

The model never becomes the authority responsible for deciding whether an action is safe.

## 3. Platform Architecture

CRADEL is being developed around a shared agent architecture with platform-specific execution layers.

| Platform | Implementation | Scope | Status |
|---|---|---|---|
| Android | Kotlin, Jetpack Compose, Android Accessibility API | Native phone observation and interaction | Primary implementation |
| iOS | Swift, SwiftUI, WKWebView, CRADELKit | Agent interaction within CRADEL's in-app browser | Prototype |
| Desktop | Kotlin/JVM, Gradle, Chrome DevTools Protocol | Headless agent interaction with a Chromium page | Experimental |

### Android

The Android application is the most complete implementation.

It uses Android's Accessibility API to observe and interact with supported interfaces.

Implemented capabilities include:

- Accessibility-tree observation.
- Structured UI representation and node identification.
- Optional screenshot-based vision observation.
- Model-driven action generation.
- Tap, swipe, scroll, text-input, and app-launch actions.
- Policy-based action authorization.
- Human approval dialogs and notifications.
- Floating emergency STOP control.
- Run-state tracking and verification.
- Local audit logging.
- Configurable model providers.
- Optional voice interaction and local model connectivity.

The Android implementation is designed to work with both hosted model endpoints and compatible local model servers.

### iOS

CRADEL's iOS implementation introduces a native Swift application and a separate Swift agent package called CRADELKit.

It includes:

- Agent execution loop.
- Structured action parsing.
- Policy evaluation.
- Human approval coordination.
- STOP and cancellation handling.
- Session persistence.
- Audit storage.
- OpenAI-compatible model integration.
- A WKWebView-based observation and execution adapter.

**Important platform boundary:** iOS CRADEL currently interacts with its own in-app browser. It does not provide unrestricted cross-application iPhone automation or use private APIs.

### Desktop

The desktop implementation reuses CRADEL's extracted Kotlin/JVM agent core.

Its current architecture includes:

- Headless command-line execution.
- Configurable model endpoints.
- Interactive approval handling.
- Structured audit output.
- Chrome DevTools Protocol integration.
- Chromium page observation and interaction.

The current desktop implementation is experimental. It is not yet a graphical desktop application and does not provide arbitrary native-application automation.

---

## 4. The Safety Architecture

The central engineering decision in CRADEL is that **safety must be enforced by code, not merely requested through prompts.**

The model can propose an action, but it cannot override the application’s policy engine.

### Policy evaluation

Every proposed action is evaluated by the policy layer.

The system can return three fundamental decisions:

| Decision | Meaning |
|---|---|
| Allow | The operation satisfies the applicable policy. |
| Require Approval | Human authorization is needed before execution. |
| Deny | The operation violates a safety restriction or capability boundary. |

### Security and safety controls

| Protection | Implementation |
|---|---|
| Risk classification | Actions are evaluated against predefined risk categories. |
| Human authorization | Sensitive operations require explicit approval. |
| Default-deny behaviour | Restricted application categories and sensitive operations receive protective treatment. |
| Password protection | Password-like fields are excluded from observation, and typing into detected password fields is refused. |
| Prompt injection resistance | Interface content is treated as untrusted input rather than trusted instructions. |
| Emergency STOP | Users can interrupt an active task through available stop controls. |
| Loop detection | Repeated actions without meaningful progress trigger an abort. |
| Runtime limits | Tasks have bounded execution steps and runtime. |
| Auditability | Decisions and execution outcomes are recorded locally. |
| Endpoint restrictions | Local-only mode restricts model connections to loopback endpoints. |

### Deliberate restrictions

CRADEL is not designed to bypass operating-system protections.

The project deliberately excludes:

- PIN and lock-screen entry.
- OTP reading.
- CAPTCHA solving and anti-bot evasion.
- Typing into detected password fields.
- Bypassing secure-window protections.
- Unattended execution of restricted high-impact actions.

These limitations are intentional safety boundaries, not claims of unrestricted automation.

---

## 5. Model Provider Architecture

CRADEL separates the agent runtime from the model provider.

This allows the execution architecture to work with different compatible language models without making the policy engine dependent on one particular AI provider.

The Android implementation supports:

- OpenAI-compatible APIs.
- Gemini integration.
- Local OpenAI-compatible endpoints.
- llama.cpp through Termux.

The desktop implementation also includes OpenAI-compatible and Gemini protocol selection.

### Local model execution

Android can connect to a model server running locally through Termux.

Example:

```bash
pkg update && pkg install llama-cpp termux-api -y

termux-wake-lock

llama-server \
  -m /sdcard/Download/model.gguf \
  --host 127.0.0.1 \
  --port 8080 \
  -c 4096 \
  -t 4 \
  --jinja
```

The loopback binding keeps the local model server from listening on the device's external network interfaces.

Local model execution is an available integration, not a claim that CRADEL already bundles its own native inference engine.

---

## 6. Cross-Platform Agent Core

A major architectural direction is the separation of reusable agent intelligence from platform-specific functionality.

The Kotlin implementation has an extracted JVM module:

`PhoneAgent/core/agent/`

It contains portable components such as:

- Agent execution loop.
- Policy engine.
- Action parser.
- LLM backends.
- Observation abstractions.
- Prompt construction.
- Loop detection.
- Task-state management.
- Shared execution logic.

Android and desktop reuse this Kotlin/JVM core.

The iOS implementation uses CRADELKit, a separate Swift implementation aligned with the shared contracts.

### Shared contracts

The `shared/contract/` directory contains platform-neutral specifications:

| Contract | Purpose |
|---|---|
| Action schema | Defines the supported structured action vocabulary. |
| Policy vocabulary | Defines policy decisions, risk classes, and rules. |
| Audit schema | Provides a consistent audit-event structure. |
| Run taxonomy | Defines execution states and outcomes. |
| Prompt contract | Documents the agent prompting interface. |
| Policy parity vectors | Provides shared test cases for cross-platform policy behaviour. |

The shared policy-parity tests help identify differences between Kotlin and Swift implementations instead of assuming that similar-looking implementations behave identically.

---

## 7. Engineering and Testing

CRADEL places considerable emphasis on testing the logic independently from the operating system.

The agent core uses interfaces for observation and action execution. This makes it possible to test important execution behaviour using simulated surfaces and controlled test doubles.

The repository includes tests for:

- Agent-loop behaviour.
- Structured action parsing.
- Policy decisions.
- Human approval workflows.
- Model-provider integrations.
- Endpoint restrictions.
- Prompt injection handling.
- Task-state management.
- Loop detection.
- Audit persistence.
- Session continuity.
- Cross-platform policy consistency.
- Chromium DevTools Protocol behaviour.

### Current validation snapshot

**Last reviewed: 9 December 2026**

The following status reflects the latest `main` branch CI evidence reviewed for this README.

| Platform | Latest validation evidence | Result |
|---|---|---|
| Android | 618 tests, 0 failures, 0 errors, 61 suites; latest build workflow succeeded | Passing |
| iOS | Swift package tests and app compile succeeded; separate simulator launch-smoke build failed | Partially validated |
| Desktop | Latest shared-core and desktop test workflow failed | Needs investigation |

Evidence:

- [Android CI run](https://github.com/Panelv4/CRADEL/actions/runs/48306888736)
- [Android test summary](ci/test-results.txt)
- [iOS CI run](https://github.com/Panelv4/CRADEL/actions/runs/48306888676)
- [Desktop CI run](https://github.com/Panelv4/CRADEL/actions/runs/48306888725)

These validation categories are deliberately distinguished. A successful unit-test run does not establish physical-device reliability, and a successful compilation does not establish complete runtime functionality.

---

## 8. Getting Started

### Android development

**Requirements:**

- JDK 17.
- Android SDK Platform 34.
- Android Studio or another compatible development environment.

Clone the repository:

```bash
git clone https://github.com/Panelv4/CRADEL.git

cd CRADEL/PhoneAgent
```

Build the debug APK:

**macOS/Linux**

```bash
chmod +x ./gradlew
./gradlew assembleDebug
```

**Windows PowerShell**

```powershell
.\gradlew.bat assembleDebug
```

The APK is generated at:

```text
app/build/outputs/apk/debug/
```

Run the JVM unit tests:

```bash
./gradlew testDebugUnitTest
```

### iOS development

**Requirements:**

- macOS.
- Xcode.
- XcodeGen.

Run the Swift package tests:

```bash
swift test --package-path ios/Packages/CRADELKit
```

Generate the Xcode project and build for the simulator:

```bash
cd ios

xcodegen

xcodebuild \
  -project CRADELApp.xcodeproj \
  -scheme CRADELApp \
  -destination 'generic/platform=iOS Simulator' \
  CODE_SIGNING_ALLOWED=NO \
  build
```

### Desktop development

From the `PhoneAgent/` directory:

```bash
./gradlew :desktop:run --args="--help"
```

The current desktop module is a headless CLI.

To use its Chromium surface, configure a Chromium instance with remote debugging enabled and keep its DevTools endpoint restricted to loopback.

The CLI supports task, model endpoint, model name, and surface configuration.

For the current implementation and validation status, see the desktop module and its CI workflow.

---

## 9. Privacy and Data Handling

CRADEL is designed around user-controlled model configuration and locally stored application data.

However, local application execution does not automatically mean that every interaction stays on the device.

Important considerations:

- Remote model providers may receive prompts and observations containing interface information.
- Local inference requires a correctly configured local model server.
- Android provider credentials use Android Keystore-backed storage.
- The iOS application uses Keychain for credential storage.
- Audit logs are stored locally and should be treated as potentially sensitive.
- Voice input uses the installed system speech recognizer, which may process audio through a cloud service.
- Optional permissions should be granted only after reviewing their purpose.

CRADEL is an open-source engineering project, not a security certification. Its policy layer reduces specific risks but cannot guarantee that an agent will always interpret instructions or interfaces correctly.

Human supervision remains important, especially when evaluating experimental capabilities.

---

## 10. Current Limitations

The project is under active development.

The following limitations should be understood before using or evaluating it:

1. Android interaction depends on the accessibility and other capabilities granted by the operating system.
2. Secure windows may be unreadable, and the agent must stop rather than guess.
3. iOS interaction is restricted to the application's own browser surface.
4. The desktop implementation is currently a headless CLI rather than a complete graphical desktop application.
5. A native bundled on-device inference engine is not yet implemented.
6. Model performance depends on the selected model, hardware, available memory, and interface complexity.
7. Platform-specific capabilities are not yet identical.
8. Physical-device validation and broader runtime testing remain important next steps.

The project does not claim universal agent reliability, unrestricted device control, or production readiness across all three platforms.

---

## 11. Project Direction

CRADEL is being developed around five engineering priorities:

**1. Reliable agent execution**

Improve how the system observes interfaces, interprets model responses, performs actions, and verifies state changes.

**2. Policy-enforced autonomy**

Strengthen the boundary between model-generated decisions and authorized execution.

**3. Cross-platform consistency**

Maintain common action, policy, and audit semantics while respecting each operating system's capabilities.

**4. Reproducible engineering**

Expand regression testing, security testing, parity validation, and CI coverage.

**5. More useful agent capabilities**

Gradually expand supported workflows without weakening the existing safety and authorization model.

The longer-term objective is to make CRADEL's execution and policy architecture reusable across different agent interfaces and operating environments.

---

## 12. Repository Structure

```text
CRADEL/
│
├── PhoneAgent/
│   ├── app/
│   │   └── Android application and platform integration
│   │
│   ├── core/
│   │   ├── agent/
│   │   │   └── Portable Kotlin agent runtime
│   │   │
│   │   └── geometry/
│   │       └── Shared geometry primitives
│   │
│   └── desktop/
│       └── Desktop CLI and Chromium CDP integration
│
├── ios/
│   ├── App/
│   │   └── SwiftUI application
│   │
│   └── Packages/
│       └── CRADELKit/
│           ├── CRADELProtocol/
│           ├── CRADELCore/
│           ├── CRADELAdapter/
│           └── Tests/
│
├── shared/
│   └── contract/
│       ├── action-schema.json
│       ├── policy-vocabulary.json
│       ├── policy-vocabulary.v2.json
│       ├── policy-parity-vectors.json
│       ├── audit-schema.json
│       └── run-taxonomy.json
│
├── scripts/
├── benchmarks/
├── ci/
├── docs/
│
├── CRADEL_IOS_ARCHITECTURE.md
├── CRADEL_IOS_API_CONTRACTS.md
├── CRADEl_IOS_RELEASE_READINESS.md
├── PROACTIVE_INTELLIGENCE_PLAN.md
│
└── README.md
```

---

## 13. Documentation

Further technical details and validation evidence are available in:

- [Android README](PhoneAgent/README.md)
- [iOS README](ios/README.md)
- [iOS Architecture](CRADEL_IOS_ARCHITECTURE.md)
- [iOS API Contracts](CRADEL_IOS_API_CONTRACTS.md)
- [iOS Release Readiness](CRADEl_IOS_RELEASE_READINESS.md)
- [Shared Agent Contract](shared/contract/README.md)
- [Policy Contract v2 Specification](DEF2_CONTRACT_V2_SPEC.md)
- [Policy Contract Migration Report](DEF2_MIGRATION_REPORT.md)
- [Proactive Intelligence Plan](PROACTIVE_INTELLIGENCE_PLAN.md)

---

## 14. Contributing

Contributions are welcome.

When contributing, preserve the fundamental separation between:

- Model reasoning.
- Action parsing.
- Policy evaluation.
- Human authorization.
- Platform execution.
- Verification and auditing.

Changes affecting shared behaviour should include relevant regression tests and contract updates.

Bug reports should include the affected platform, model configuration, reproduction steps, expected behaviour, and actual results.

---

## License

Licensed under the **Apache License 2.0**. See [LICENSE](LICENSE).

---

**CRADEL — Building a safer execution layer for intelligent agents.**
