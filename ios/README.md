# CRADEL iOS

Native iOS sibling of CRADEL: the same agent intelligence (observe → reason → propose →
approve → execute → verify → audit) running on **supported Apple APIs only**. No private
APIs, no cross-app UI injection, no hidden capture, no background execution abuse.

**Honest status:** Swift core + app compile and pass **89 unit tests in CI**
(run `48020717860`); the app has **not** been run on a simulator or device from this
repository yet — see `CRADEL_IOS_TEST_REPORT.md` for exactly what is and is not proven.

## Layout

```
ios/
├─ project.yml                 # XcodeGen spec → CRADELApp.xcodeproj (generated, git-ignored)
├─ Packages/CRADELKit/
│  ├─ Sources/CRADELProtocol/  # seam types: observation, actions, policy, audit, run taxonomy
│  ├─ Sources/CRADELCore/      # AgentLoop, PromptBuilder, ActionParser, PolicyEngine,
│  │                           # ApprovalCoordinator (default-deny), StopStore, AuditLog,
│  │                           # OpenAICompatBackend (+ local-only floor), ChatRouter, LoopGuard
│  ├─ Sources/CRADELAdapter/   # DOM/WKWebView surface, URL launcher, Shortcuts runner,
│  │                           # notification approval categories, ScreenCaptureKit stub
│  └─ Tests/CRADELKitTests/    # 89 tests: contract, loop, policy, approvals, STOP, audit, wire
├─ App/                        # SwiftUI shell: Chat / Run / Settings, browser sheet,
│  │                           # KeychainStore, SessionModel wiring
│  └─ Spikes/                  # Checkpoint-2 experiments (compiled, never auto-run)
└─ (CRADELApp.xcodeproj — generated)
```

## Build & test (needs a Mac with Xcode 15+; CI uses macos-15)

```bash
# unit tests (the CI gate)
swift test --package-path ios/Packages/CRADELKit

# app for the simulator
cd ios
xcodegen                                  # brew install xcodegen if missing
xcodebuild -project CRADELApp.xcodeproj -scheme CRADELApp \
  -destination 'generic/platform=iOS Simulator' \
  CODE_SIGNING_ALLOWED=NO build
```

CI runs both automatically via `.github/workflows/ios.yml`.

## Using the prototype

1. Settings → model endpoint (default `http://127.0.0.1:8080/v1`, local-only ON) and
   API key (stored in Keychain only).
2. Chat tab → **Browser toolbar** → load a page (this is the observation surface).
3. Chat tab → type `task: …` → the loop starts.
4. Run tab → watch each step's state chips (`observed / proposed / approved / executed /
   verified` are distinct), approve or deny in the sheet, **STOP** any time.
5. Settings → Audit → export the JSONL event log.

## Hard limits (by design, not TODOs)

- **No cross-app control.** iOS has no accessibility service for third parties; the
  agent acts only on the in-app browser and (roadmap) its own UI.
- **No raw-coordinate taps** — element ids only (the parser rejects x/y taps).
- **Never types into password-like fields** (policy floor, both platforms).
- **open_url and run_shortcut always require explicit approval**; non-http(s) URLs are
  denied; approvals default-DENY on timeout/dismissal/STOP (120 s).
- **ScreenCaptureKit (iOS 27) is documented, not implemented** — the spike in
  `App/Spikes/` explains the experiment; capture ≠ control regardless.
- **Nothing here is device-tested yet.** Simulator/device runs are roadmap M3.

The full contract lives in `../shared/contract/`; architecture in
`../CRADEL_IOS_ARCHITECTURE.md`.
