# CRADEL

### An AI Agent That Works on Your Device

**Understand tasks. Navigate interfaces. Take action. Verify results.**

CRADEL is an AI agent designed to interact with digital environments and perform tasks on behalf of the user. Instead of simply answering questions or suggesting what someone should do, CRADEL can observe a device interface, understand its current state, decide what action to take, interact with supported applications, and verify the outcome.

The primary implementation is an Android agent that operates through the Android Accessibility API. It combines language-model reasoning, real-time interface observation, structured actions, and a continuous execution loop to perform multi-step tasks on a phone.

CRADEL is also being developed across desktop and iOS environments, with a shared agent architecture and platform-specific execution layers.

The system is designed around a simple idea:

**An AI agent should be able to understand what the user wants, interact with the environment, and complete useful tasks—not just explain how to complete them.**

[GitHub Repository](https://github.com/Panelv4/CRADEL) · [Android CI](https://github.com/Panelv4/CRADEL/actions/workflows/build.yml) · [Desktop CI](https://github.com/Panelv4/CRADEL/actions/workflows/desktop.yml) · [iOS CI](https://github.com/Panelv4/CRADEL/actions/workflows/ios.yml)

---

## 1. What Is CRADEL?

Most conversational AI systems operate primarily through text. They can explain a process, write instructions, generate code, or recommend an action, but they do not necessarily have the ability to carry that action out in the user's environment.

CRADEL explores the next step: **AI that can interact with the interfaces people already use.**

A user can provide an instruction in natural language, such as:

- Open a particular application.
- Navigate to a specific section.
- Find information on the current screen.
- Complete a sequence of interface interactions.
- Enter information into an appropriate field.
- Navigate through a website.
- Perform a task involving multiple screens.
- Report whether the requested task was completed.

CRADEL translates the instruction into an agent task. It observes the current environment, consults a configured AI model, receives a structured action, executes that action through the appropriate platform interface, and observes the result.

This process continues until the task is completed, additional user input is required, an error occurs, or the execution limits are reached.

CRADEL is not tied to one language model. Its architecture separates model reasoning from the platform-specific mechanisms used to interact with the environment.

### Core capabilities

| Capability | Description |
|---|---|
| Natural-language tasks | Understands user instructions and converts them into actionable goals. |
| Interface observation | Reads supported interface elements and their properties. |
| Visual observation | Supports screenshot-based observation on the Android implementation. |
| Action generation | Produces structured actions from the current task and observation. |
| Device interaction | Interacts with supported Android applications through accessibility capabilities. |
| Browser interaction | Supports experimental Chromium automation through the desktop implementation. |
| Multi-step execution | Repeats observation, reasoning, and action until the task reaches an outcome. |
| Result verification | Observes the environment after execution to evaluate whether it changed. |
| Human interaction | Requests clarification or authorization when required. |
| Execution history | Maintains records of agent actions, decisions, and outcomes. |

---

## 2. How the Agent Works

CRADEL uses an observe–reason–act–verify execution loop.

Rather than generating a complete sequence of blind actions and executing them without checking the environment, the agent works incrementally.

Each action is informed by the most recent observation.

### Agent execution lifecycle

```mermaid
flowchart TD
    A([User gives a task]) --> B[Understand task]
    B --> C[Observe current interface]
    C --> D[Build structured observation]
    D --> E[Send task and observation to model]
    E --> F[Receive structured action]
    F --> G[Validate action]
    G --> H[Evaluate execution policy]
    H --> I{Decision}
    I -->|Allow| J[Execute action]
    I -->|Approval required| K[Request user approval]
    K -->|Approved| J
    K -->|Denied| L[Record denial]
    I -->|Denied| L
    J --> M[Observe interface again]
    M --> N[Verify result]
    N --> O{Task completed?}
    O -->|No| C
    O -->|Yes| P[Report outcome]
    L --> Q[Continue, request input or stop]
    Q --> C
    P --> R([End])
```

### Step-by-step execution

**1. Task understanding**

The user describes the intended outcome in natural language. CRADEL routes an explicit device task into its agent execution system.

**2. Environment observation**

The platform adapter observes the current interface.

On Android, CRADEL can use the Accessibility API to construct a structured representation of visible interface elements, including their labels, types, bounds, and available interaction properties.

The Android implementation also supports a vision-based observation path using screenshots.

**3. Model reasoning**

The task and current observation are provided to the configured language model.

The model determines an appropriate next action and returns a structured response based on CRADEL's action schema.

**4. Action interpretation**

The response is parsed and validated. Invalid, incomplete, or unsupported actions are not treated as executable instructions.

**5. Action execution**

The validated action passes through the execution and policy layers before the platform adapter performs the operation.

**6. Result verification**

CRADEL observes the interface again. The new observation is compared with the previous state to determine whether a meaningful change occurred.

**7. Next step or completion**

The updated environment becomes the input for the next reasoning step. The agent continues until it completes the task, reaches a terminal result, needs user input, or encounters a condition that requires stopping.

This incremental approach allows CRADEL to react to changing interfaces rather than relying entirely on assumptions made before execution.

---

## 3. Android: Primary Device Agent

The Android implementation is CRADEL's primary and most developed device-interaction experience.

It is built using Kotlin, Jetpack Compose, and Android's Accessibility API.

Unlike a standalone chatbot, the Android application connects the conversational interface to an agent runtime capable of interacting with supported applications on the device.

### Android capabilities

**Interface observation**

- Accessibility-tree inspection.
- Structured representation of visible UI elements.
- Element labels, bounds, and interaction properties.
- Node-based element identification.
- Bounded interface-tree traversal.
- Optional screenshot-based visual observation.

**Device interaction**

- Tap an identified interface element.
- Perform coordinate-based taps where supported.
- Swipe and scroll.
- Enter text into permitted fields.
- Navigate using supported Android system actions.
- Open installed applications.
- Open supported URLs.
- Wait for interface transitions.
- Request a fresh screenshot observation.
- Perform supported read-only file inspection.

The actual available actions depend on the platform adapter and the permissions granted to CRADEL.

### Supported action vocabulary

The shared action contract defines a structured vocabulary that includes:

| Action | Purpose |
|---|---|
| `tap_node` | Interact with an identified interface element. |
| `tap` | Perform a coordinate-based tap. |
| `swipe` | Perform a directional gesture. |
| `scroll` | Scroll an interface or selected element. |
| `type_text` | Enter permitted text. |
| `press` | Perform a supported navigation or system action. |
| `open_app` | Launch an application on supported platforms. |
| `open_url` | Navigate to an HTTP or HTTPS URL. |
| `wait` | Wait for an interface transition. |
| `request_screenshot` | Request a fresh visual observation. |
| `read_file` | Perform supported read-only file inspection. |
| `ask_user` | Request additional information from the user. |
| `done` | Return a successful terminal result. |
| `fail` | Return a failed terminal result. |

Not every action is available on every platform. The adapter and capability checks determine what can actually be executed.

### Conversational agent interface

CRADEL's Android application includes a conversational assistant interface.

Users can communicate with the agent, ask ordinary questions, or provide device tasks within the same conversation experience.

Explicit task instructions can be routed into the agent loop rather than being treated as ordinary chat messages.

The application also includes:

- Persistent local conversation data.
- Active task visibility.
- Run-state information.
- A task stop control.
- Optional voice input.
- Voice responses using the system speech engine.
- Optional floating CRADEL interface.
- Task templates for common starting workflows.

Voice recognition uses the installed system recognizer. Depending on the recognizer, audio processing may involve a cloud service.

### Android application details

| Property | Value |
|---|---|
| Language | Kotlin |
| UI framework | Jetpack Compose |
| Device interaction | Android Accessibility API |
| Minimum SDK | 30 |
| Compile SDK | 34 |
| Target SDK | 34 |
| Java target | 17 |
| Application package | `dev.phoneagent` |
| Build system | Gradle |

---

## 4. Desktop: Experimental Browser Agent

CRADEL's desktop implementation extends the agent architecture beyond Android.

It is built using Kotlin/JVM and reuses the extracted Kotlin agent core.

The current desktop implementation provides a headless command-line interface rather than a complete graphical desktop application.

It supports two execution surfaces:

**Stub surface**

The stub surface is useful for development and testing. It records proposed actions without controlling a real browser.

**Chromium CDP surface**

The experimental Chromium surface connects to a Chromium page through the Chrome DevTools Protocol.

It can observe a page and perform supported browser interactions.

Current browser capabilities include:

- Inspecting visible interface labels and element bounds.
- Identifying interactive elements.
- Clicking identified elements.
- Entering text into an active editable field.
- Scrolling.
- Navigating back.
- Pressing Enter.
- Opening URLs.
- Producing structured agent execution logs.

The browser observation deliberately avoids collecting input values, full page text content, or screenshots through this surface.

### Desktop CLI

From the `PhoneAgent/` directory, display the available command-line options:

```bash
./gradlew :desktop:run --args="--help"
```

The CLI supports:

| Option | Purpose |
|---|---|
| `--task` | User task to execute. |
| `--endpoint` | Model API endpoint. |
| `--model` | Model name. |
| `--protocol` | `openai` or `gemini`. |
| `--api-key` | Optional model API key. |
| `--max-steps` | Maximum agent steps. |
| `--audit-dir` | Output directory for audit logs. |
| `--surface` | `stub` or `cdp`. |
| `--cdp-url` | Chromium DevTools endpoint. |
| `--dry-run` | Execute without performing actions. |
| `--approve-all` | Automatic policy approvals for scripted or CI use only. |

### Example desktop invocation

After starting Chromium with remote debugging enabled on a local interface, run:

```bash
./gradlew :desktop:run --args='--task "Summarise the open page" --endpoint "http://127.0.0.1:11434/v1" --model "your-model" --surface cdp --cdp-url "http://127.0.0.1:9222"'
```

For a hosted provider, configure the appropriate endpoint and credentials:

```bash
export CRADEL_API_KEY="your-api-key"
```

On Windows PowerShell:

```powershell
$env:CRADEL_API_KEY = "your-api-key"
```

The CLI requests approval through standard input by default when an action requires authorization.

`--approve-all` should be reserved for controlled automated testing, not ordinary interactive use.

**Important:** Use a separate browser profile for CDP experiments. Keep the remote debugging endpoint restricted to loopback and avoid attaching CRADEL to a browser profile containing personal sessions or sensitive data.

The desktop implementation is experimental. Its current scope is browser automation through Chromium, not unrestricted control of every desktop application.

---

## 5. iOS: CRADELKit and Native Application

CRADEL also includes an iOS implementation built around Swift, SwiftUI, and a separate package called CRADELKit.

The goal is to bring the same broad agent execution architecture to iOS while using the capabilities that Apple's platform actually provides.

CRADELKit contains the Swift implementation of the agent's core logic, including:

- Agent execution loop.
- Prompt construction.
- Structured action parsing.
- Policy evaluation.
- Approval coordination.
- STOP and cancellation handling.
- Model backend integration.
- Loop detection.
- Audit logging.
- Session management.

The iOS application includes a SwiftUI interface with Chat, Run, Settings, and an in-app browser surface.

### Current iOS interaction scope

The iOS implementation currently operates within CRADEL's own in-app browser using WKWebView.

It supports an agent workflow that can observe the browser's DOM-based interface, reason about the page, interact with supported elements, and verify the resulting state.

It does **not** provide unrestricted cross-application iPhone control.

### Platform constraints

CRADEL's iOS implementation deliberately uses supported Apple frameworks.

It does not rely on:

- Private APIs.
- Cross-application UI injection.
- Hidden screen capture.
- Unapproved background execution.
- Unrestricted system-wide accessibility control.

The iOS implementation is a prototype and should not be interpreted as having the same interaction capabilities as Android.

Physical-device validation remains outstanding.

---

## 6. Model Provider Architecture

CRADEL separates its agent execution system from the language model that provides reasoning.

This architecture allows the project to experiment with different models and model providers without tying device interaction to a single provider.

The Android implementation supports:

- OpenAI-compatible APIs.
- Google Gemini integration.
- Compatible local model endpoints.
- llama.cpp through Termux.

The desktop implementation includes OpenAI-compatible and Gemini protocol selection.

The iOS implementation currently includes an OpenAI-compatible backend, with additional providers remaining part of the development roadmap.

### Local model integration on Android

CRADEL can connect to a local inference server running on the same Android device through Termux and llama.cpp.

This allows users to experiment with local language models without requiring every model request to go to an external provider.

Example Termux setup:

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

Verify the local model endpoint:

```bash
curl -s http://127.0.0.1:8080/v1/models
```

Then configure the endpoint in CRADEL's settings and test the connection.

For visual models, llama.cpp may also require a compatible multimodal projector:

```bash
llama-server \
  -m model.gguf \
  --mmproj mmproj.gguf \
  --host 127.0.0.1 \
  --port 8080 \
  -c 4096 \
  -t 4
```

The exact model, context size, and runtime configuration depend on the device's available memory and processing capacity.

### Local versus hosted inference

CRADEL does not require a CRADEL-operated cloud service to run its agent loop.

However, the model endpoint is configurable and can be local or remote.

When a hosted model is used, prompts and observations sent to that provider may contain information from the interface being operated.

Local model connectivity is supported, but a native inference engine bundled directly inside CRADEL is not yet implemented.

---

## 7. Built-In Execution Controls

CRADEL is designed to carry out real actions in device environments. Consequently, its execution architecture includes controls that govern how model-generated actions reach the platform.

These controls are integrated into the agent runtime and action execution path.

### Policy decisions

The policy engine can return three fundamental decisions:

| Decision | Behaviour |
|---|---|
| Allow | The action can proceed under the applicable rules. |
| Require Approval | The action needs explicit authorization. |
| Deny | The action is refused. |

### Risk classification

CRADEL classifies actions into risk categories, including:

- Benign operations.
- Sensitive operations.
- Financial operations.
- Destructive operations.
- Install and uninstall operations.
- Security-setting changes.
- Authentication-related operations.

The policy engine evaluates the action, the current interface, available permissions, and relevant task context.

### Human approval

Actions involving sensitive or consequential operations can require user approval before execution.

On Android, approval requests are presented through the application's approval interface and supported notifications.

A pending approval expires after the configured timeout. On Android, the default approval timeout is 120 seconds, and timeout or dismissal results in denial.

### Additional execution controls

| Control | Purpose |
|---|---|
| Emergency STOP | Allows the user to interrupt an active Android task. |
| Password-field protection | Prevents password-like field contents from entering observations and blocks typing into detected password fields. |
| Application restrictions | Applies restrictions to designated sensitive application categories. |
| Untrusted content handling | Treats interface content as untrusted data rather than trusted agent instructions. |
| Loop detection | Detects repeated actions without meaningful progress. |
| Runtime limits | Bounds task execution by step and time limits. |
| Endpoint restrictions | Supports loopback-only model endpoints when local-only mode is enabled. |
| Audit logging | Records execution decisions and outcomes. |

### Execution boundaries

CRADEL does not attempt to bypass operating-system security protections.

Its current deliberate restrictions include:

- No lock-screen PIN entry.
- No OTP reading.
- No CAPTCHA solving or anti-bot evasion.
- No typing into detected password fields.
- No bypassing secure-window protections.
- No unrestricted iOS cross-application automation.

These boundaries are enforced at the applicable platform and policy layers.

---

## 8. Auditability and Execution History

An agent performing actions needs more than a final success message. Its execution history should make it possible to understand what happened during a task.

CRADEL includes audit logging for relevant execution events.

On Android, the audit system supports locally stored JSONL records, an in-app audit viewer, and export through the Android sharing interface.

The cross-platform contract also defines a common audit-event structure.

The execution history can capture relevant details such as:

- Run identifiers.
- Step numbers.
- Proposed actions.
- Policy decisions.
- Risk classifications.
- Approval outcomes.
- Execution results.
- Screen-change and verification information.
- Model-provider information.
- Terminal run outcomes.

The objective is to make agent behaviour inspectable and to support debugging, testing, and future cross-platform analysis.

Audit records may contain sensitive operational information. They should be treated as private user data.

---

## 9. Cross-Platform Architecture

CRADEL is being developed as a multi-platform agent project rather than three unrelated applications.

Its architecture separates the agent's reusable reasoning and execution logic from the interfaces that interact with individual operating systems.

### Kotlin agent core

The Android and desktop implementations use the extracted Kotlin/JVM agent module:

```text
PhoneAgent/core/agent/
```

This module contains reusable components such as:

- AgentLoop.
- Policy and action-execution logic.
- Action parsing.
- Model backend abstractions.
- Prompt construction.
- Observation interfaces.
- Loop detection.
- Run-state management.
- Audit-related logic.

The Android application and desktop CLI depend on this core.

### Swift agent core

The iOS implementation contains a separate Swift package:

```text
ios/Packages/CRADELKit/
```

CRADELKit implements the corresponding agent functionality using Swift and supported Apple frameworks.

### Shared contracts

The `shared/contract/` directory defines platform-neutral specifications that help keep the implementations aligned.

| Contract | Purpose |
|---|---|
| `action-schema.json` | Defines the structured action vocabulary. |
| `policy-vocabulary.json` | Preserves the original policy contract. |
| `policy-vocabulary.v2.json` | Defines the corrected current policy vocabulary. |
| `policy-parity-vectors.json` | Provides shared policy test cases. |
| `audit-schema.json` | Defines audit-event fields. |
| `run-taxonomy.json` | Defines task execution states and outcomes. |
| `prompt-contract.md` | Documents the agent prompt interface. |

Android and iOS both run tests against shared policy-parity vectors.

This helps detect inconsistent policy decisions and makes platform-specific differences explicit rather than assuming that every operating system supports identical actions.

---

## 10. Repository Structure

```text
CRADEL/
│
├── PhoneAgent/
│   │
│   ├── app/
│   │   └── Android application
│   │       ├── UI and Jetpack Compose
│   │       ├── Accessibility integration
│   │       ├── Agent execution wiring
│   │       ├── Device action adapters
│   │       ├── Model configuration
│   │       ├── Policy integration
│   │       └── Local persistence and audit
│   │
│   ├── core/
│   │   ├── agent/
│   │   │   └── Portable Kotlin agent runtime
│   │   │
│   │   └── geometry/
│   │       └── Shared geometry primitives
│   │
│   ├── desktop/
│   │   └── Headless desktop CLI
│   │       └── Chromium CDP integration
│   │
│   ├── build.gradle.kts
│   ├── settings.gradle.kts
│   └── gradlew
│
├── ios/
│   │
│   ├── App/
│   │   └── SwiftUI application
│   │
│   ├── Packages/
│   │   └── CRADELKit/
│   │       ├── Sources/
│   │       │   ├── CRADELProtocol/
│   │       │   ├── CRADELCore/
│   │       │   └── CRADELAdapter/
│   │       │
│   │       └── Tests/
│   │
│   └── project.yml
│
├── shared/
│   └── contract/
│       ├── action-schema.json
│       ├── policy-vocabulary.json
│       ├── policy-vocabulary.v2.json
│       ├── policy-parity-vectors.json
│       ├── audit-schema.json
│       ├── run-taxonomy.json
│       └── prompt-contract.md
│
├── scripts/
├── benchmarks/
├── ci/
│
├── CRADEL_IOS_ARCHITECTURE.md
├── CRADEL_IOS_API_CONTRACTS.md
├── CRADEl_IOS_RELEASE_READINESS.md
├── PROACTIVE_INTELLIGENCE_PLAN.md
│
└── README.md
```

---

## 11. Getting Started

### Android development

The Android project is located inside `PhoneAgent/`.

#### Requirements

- Android Studio or an equivalent Android development environment.
- JDK 17.
- Android SDK Platform 34.
- A compatible Android device for testing device interaction.

#### Clone the repository

```bash
git clone https://github.com/Panelv4/CRADEL.git

cd CRADEL/PhoneAgent
```

#### Build the debug APK

On macOS or Linux:

```bash
chmod +x ./gradlew

./gradlew assembleDebug
```

On Windows PowerShell:

```powershell
.\gradlew.bat assembleDebug
```

The generated APK is located under:

```text
app/build/outputs/apk/debug/
```

#### Run unit tests

```bash
./gradlew testDebugUnitTest
```

#### Install and configure

Install the generated APK on a compatible Android device.

On first launch, follow the setup instructions shown by the application.

The Android agent requires the relevant Android permissions and accessibility service to be enabled before it can interact with other applications.

Depending on the capabilities being used, this may include:

- Accessibility service.
- Notifications.
- Display over other apps for the floating control.
- Other explicitly requested permissions.

Grant permissions only after reviewing the explanation shown by the application.

### iOS development

#### Requirements

- macOS.
- Xcode 15 or newer.
- XcodeGen.

Run the Swift package tests:

```bash
swift test --package-path ios/Packages/CRADELKit
```

Generate the Xcode project:

```bash
cd ios

xcodegen
```

Build the application for the iOS Simulator:

```bash
xcodebuild \
  -project CRADELApp.xcodeproj \
  -scheme CRADELApp \
  -destination 'generic/platform=iOS Simulator' \
  CODE_SIGNING_ALLOWED=NO \
  build
```

Physical-device testing and broader application walkthroughs remain part of the validation work.

### Desktop development

From the `PhoneAgent/` directory:

```bash
./gradlew :desktop:run --args="--help"
```

Run the desktop unit tests:

```bash
./gradlew :core:agent:test :desktop:test
```

For a real Chromium interaction test, start a separate Chromium instance with remote debugging enabled and use the `cdp` surface.

---

## 12. Testing and Engineering Validation

CRADEL separates the agent logic from platform-specific operations wherever possible. This allows core behaviour to be tested without requiring every test to run on a physical device.

The repository includes tests covering:

- Agent execution and state transitions.
- Structured action parsing.
- Policy decisions.
- Approval workflows.
- Model backend behaviour.
- Endpoint restrictions.
- Untrusted interface content.
- Loop detection.
- Observation formatting.
- Geometry and coordinate mapping.
- Audit persistence.
- Session continuity.
- Shared policy contracts.
- Desktop browser interaction.

### Current CI validation snapshot

**Last reviewed: 9 December 2026**

The following table reflects the latest main-branch workflow evidence reviewed for this README.

| Platform | Evidence | Status |
|---|---|---|
| Android | Debug build succeeded; 618 tests, 0 failures, 0 errors, 61 suites | Passing |
| iOS | Swift package tests and app compilation succeeded; latest simulator launch-smoke build failed | Partially validated |
| Desktop | Latest core and desktop test workflow failed | Investigation required |

Validation links:

- [Android workflow run](https://github.com/Panelv4/CRADEL/actions/runs/48306888736)
- [Android test summary](ci/test-results.txt)
- [iOS workflow run](https://github.com/Panelv4/CRADEL/actions/runs/48306888676)
- [Desktop workflow run](https://github.com/Panelv4/CRADEL/actions/runs/48306888725)

A successful build or unit-test run does not establish complete runtime reliability.

In particular, iOS compilation is not equivalent to physical-device validation, and desktop test failures should be resolved before describing that implementation as stable.

---

## 13. Privacy and Data Handling

CRADEL is designed to operate using a model endpoint configured by the user.

The endpoint may be a local model server or a hosted provider.

This distinction matters because interface observations can contain information from the user's device.

Important considerations:

- Hosted model providers may receive prompts and interface observations.
- Local inference requires a correctly configured local model server.
- Android provider credentials use Android Keystore-backed storage.
- The iOS application uses Keychain for credential storage.
- Audit logs are stored locally and may contain sensitive operational details.
- Voice input uses the installed system speech recognizer, which may process audio through a cloud service.
- Optional permissions should be granted only when required by the functionality being used.

Local application execution does not automatically mean that all model processing or voice recognition happens locally.

CRADEL is an open-source engineering project, not a security certification. Users should understand the permissions, model endpoints, and data flows involved in their configuration.

---

## 14. Current Limitations

CRADEL is an actively evolving project. Its implementations have different levels of maturity and different operating-system capabilities.

Current limitations include:

1. **Android:** Device interaction depends on accessibility capabilities, granted permissions, and the structure of the target interface.
2. **Secure interfaces:** Some secure windows cannot be observed. CRADEL must stop rather than assume what is displayed.
3. **iOS:** Agent interaction is currently restricted to CRADEL's own in-app browser surface. It does not provide unrestricted cross-app control.
4. **Desktop:** The current implementation is a headless CLI with an experimental Chromium surface, not a full graphical desktop agent.
5. **Native inference:** A native model inference engine bundled directly inside CRADEL is not yet implemented.
6. **Model dependence:** Task quality and execution speed depend on the selected model, device hardware, memory, interface complexity, and network conditions.
7. **Platform differences:** Android, iOS, and desktop do not currently expose identical action capabilities.
8. **Validation:** Physical-device testing and broader end-to-end validation remain important development priorities.

CRADEL does not claim universal compatibility, unrestricted autonomy, or production readiness across all platforms.

---

## 15. Development Direction

The long-term direction of CRADEL is to become a capable agent that can perform increasingly useful tasks across the digital environments people interact with every day.

The project is focused on the following areas:

### More capable device interaction

Expand supported workflows and improve how the agent interprets interfaces, navigates applications, and handles changing screen states.

### Better task execution

Improve planning, action selection, observation quality, retries, verification, and recovery from unexpected interface behaviour.

### Stronger model flexibility

Continue developing the model-provider architecture so that users can configure different hosted and local models.

### Cross-platform expansion

Develop the Android, desktop, and iOS implementations while respecting their respective platform capabilities.

### More reliable execution

Improve testing, policy consistency, auditability, and reproducible validation across all agent implementations.

### Proactive intelligence

Explore ways for CRADEL to become more useful beyond responding to a single instruction, while keeping user intent and authorization central to its operation.

The broader objective is to move toward AI systems that can meaningfully interact with software environments and complete tasks rather than remaining limited to conversational responses.

---

## 16. Contributing

Contributions, issue reports, and technical discussions are welcome.

When contributing to CRADEL, keep the following architectural boundaries in mind:

- Model reasoning should remain separate from platform execution.
- Model-generated actions must be parsed and validated.
- Policy decisions should be enforced in code.
- Platform adapters should only execute supported operations.
- Verification should reflect what actually happened in the environment.
- Shared contract changes should include corresponding tests.
- Platform-specific limitations should be documented rather than hidden.

### Reporting an issue

When opening an issue, include:

- The affected platform.
- The relevant application or browser surface.
- The model provider and model configuration, where applicable.
- Steps to reproduce the issue.
- Expected behaviour.
- Actual behaviour.
- Relevant logs, with API keys and personal information removed.

### Development workflow

1. Fork the repository.
2. Create a dedicated feature branch.
3. Make the required changes.
4. Add or update regression tests.
5. Run the relevant test suites.
6. Submit a pull request with a clear description.

---

## 17. Documentation

Additional technical documentation is available in the repository:

| Document | Description |
|---|---|
| [Android README](PhoneAgent/README.md) | Android installation, setup, and device-specific details. |
| [iOS README](ios/README.md) | iOS prototype setup, build instructions, and constraints. |
| [iOS Architecture](CRADEL_IOS_ARCHITECTURE.md) | iOS architecture and implementation boundaries. |
| [iOS API Contracts](CRADEL_IOS_API_CONTRACTS.md) | Platform API and capability contracts. |
| [iOS Release Readiness](CRADEl_IOS_RELEASE_READINESS.md) | iOS validation evidence and remaining work. |
| [Shared Agent Contract](shared/contract/README.md) | Shared action, policy, audit, and run specifications. |
| [Policy Contract v2 Specification](DEF2_CONTRACT_V2_SPEC.md) | Current policy contract specification. |
| [Policy Contract Migration Report](DEF2_MIGRATION_REPORT.md) | Policy contract migration details. |
| [Proactive Intelligence Plan](PROACTIVE_INTELLIGENCE_PLAN.md) | Future development direction. |

---

## 18. License

CRADEL is distributed under the **Apache License 2.0**.

See [PhoneAgent/LICENSE](PhoneAgent/LICENSE) for the license text.

---

## CRADEL

**An AI agent that doesn't stop at answering. It interacts, acts, and works toward completing the task.**
