# CRADEL iOS Architecture

**Status:** implementation architecture for the iOS sibling · **Date:** 2026-12-03 ·
**Builds on:** `CRADEL_IOS_TECHNICAL_DISCOVERY.md` (research) · **Contracts:** `shared/contract/` ·
**Prototype:** `ios/` · **Android impact:** none (zero Android source files changed)

> Labels: **[FACT]** verified in this repo or Apple docs · **[DESIGN]** decided here and
> implemented in `ios/` · **[UNVALIDATED]** compiled or documented but not runtime-tested —
> see `CRADEL_IOS_API_CONTRACTS.md` for the validation matrix.

---

## 1. Purpose and scope

CRADEL is one product with two execution layers. Android keeps its current, shipping
implementation untouched. iOS is a **sibling**, built on a written, platform-neutral
contract, and it only claims capabilities the OS actually grants.

The prototype proves one complete loop end-to-end:

```
user asks → observation (supported API) → model proposes ONE action
→ policy decides → user approves (explicit) → adapter executes (permitted API)
→ re-observe → verified or not → audited
```

Six distinctions are structural, not cosmetic — a proposal is never rendered as an
execution anywhere in the system (§7.3).

## 2. Three layers

```
┌────────────────────────────────────────────────────────────────────────┐
│ SHARED CONTRACT  shared/contract/  (data + docs; single change ritual) │
│ action-schema · policy-vocabulary · audit-schema · run-taxonomy ·      │
│ prompt-contract                                                        │
└──────────────┬─────────────────────────────────────┬───────────────────┘
               │ conforms (tested)                   │ conforms (tested)
               ▼                                     ▼
┌──────────────────────────────┐      ┌──────────────────────────────────┐
│ CORE (shared intelligence)   │      │ CORE (Swift port)                │
│ Kotlin — UNCHANGED           │      │ ios/Packages/CRADELKit/          │
│ AgentLoop · PromptBuilder ·  │      │ Sources/CRADELCore               │
│ ActionParser · PolicyEngine ·│      │ AgentLoop · PromptBuilder ·      │
│ ApprovalLedger · StopStore · │      │ ActionParser · PolicyEngine ·    │
│ LlmBackend · ChatRouter ·    │      │ ApprovalCoordinator · StopSwitch │
│ AuditLog (pure parts)        │      │ · AuditLog · OpenAICompatBackend │
│                              │      │ · EndpointPolicy · ChatRouter ·  │
│                              │      │ LoopGuard                        │
└──────────────┬───────────────┘      └───────────┬──────────────────────┘
               │ injected seams                   │ injected seams
               ▼                                  ▼
┌──────────────────────────────┐      ┌──────────────────────────────────┐
│ ANDROID ADAPTER (existing)   │      │ PROTOCOL (Swift, in Kit)         │
│ AccessibilityService ·       │      │ AgentSurface · ModelBackend ·    │
│ gestures · tree · capture ·  │      │ ApprovalAuthorizing · StopSwitch │
│ FGS · orb · Shizuku ·        │      │ · AuditSink · PolicyEvaluating   │
│ notification approvals       │      │ PlatformCapabilities             │
└──────────────────────────────┘      └───────────┬──────────────────────┘
                                                  │ implemented by
                                                  ▼
                                      ┌──────────────────────────────────┐
                                      │ iOS ADAPTER (new)                │
                                      │ WKWebView DOM surface · URL open │
                                      │ · Shortcuts URL · notification   │
                                      │ approvals · (SCK capture, gated) │
                                      │ · Keychain · own-app UI (future) │
                                      └──────────────────────────────────┘
```

**Rule:** CORE never imports UIKit/WebKit/ScreenCaptureKit. ADAPTER never contains
policy decisions. PROTOCOL never assumes an Android-style accessibility service exists
(the discovery report's class-C capabilities are absent from the protocol entirely).

## 3. Directory structure (what exists after this work)

```
shared/contract/                  # platform-neutral specs (Checkpoint 3)
ios/
├─ README.md                      # setup + build + honest status
├─ project.yml                    # XcodeGen spec → CRADELApp.xcodeproj (generated, not committed)
├─ Packages/CRADELKit/
│  ├─ Package.swift               # tools 5.9; platforms iOS 16+, macOS 13+ (tests run on macOS CI)
│  ├─ Sources/
│  │  ├─ CRADELProtocol/          # value types + seam protocols (no dependencies)
│  │  ├─ CRADELCore/              # the ported intelligence layer
│  │  └─ CRADELAdapter/           # WKWebView, URL launch, shortcuts, notifications, capture gate
│  └─ Tests/CRADELKitTests/       # contract + loop + policy + approval + STOP + audit tests
├─ App/
│  ├─ CRADELApp.swift             # TabView: Chat · Run · Settings
│  ├─ SessionModel.swift          # @MainActor wiring: loop ↔ UI ↔ adapters
│  ├─ ChatView.swift  RunView.swift  SettingsView.swift  BrowserSheet.swift
│  ├─ KeychainStore.swift         # API keys (never in source control)
│  └─ Spikes/                     # Checkpoint 2 experiments (compiled, not auto-run)
└─ (CRADELApp.xcodeproj — generated by xcodegen in CI, git-ignored)
.github/workflows/ios.yml         # package tests + app compile on macOS runners
CRADEL_IOS_ARCHITECTURE.md        # this file
CRADEL_IOS_API_CONTRACTS.md       # protocol definitions + Apple API validation matrix
CRADEL_IOS_IMPLEMENTATION_ROADMAP.md
CRADEL_IOS_TEST_REPORT.md         # real CI results only
```

## 4. Responsibility matrix

| Concern | Shared contract | Kotlin CORE (unchanged) | Swift CORE | iOS adapter | iOS app shell |
|---|---|---|---|---|---|
| Reasoning loop, retries, loop guard, budgets | semantics | ✅ shipping | ✅ ported + tested | — | displays |
| Prompt construction | byte shapes | ✅ | ✅ conforms | — | — |
| Action JSON parsing/validation | schema + error kinds | ✅ | ✅ | — | — |
| Policy floors (denylist-of-surface, password, URL scheme, grounding) | vocabulary + floor list | ✅ full | ✅ floors that apply to iOS surfaces | enforces capability denials | — |
| Approvals (explicit, default-deny) | states + sources | ✅ ledger | ✅ coordinator + timeout | notification bridge (iOS) | sheet/dialog UI |
| STOP semantics | floor list | ✅ StopStore | ✅ StopSwitch | cancels adapter work | buttons |
| Model backends | wire shapes | ✅ OpenAI+Gemini | ✅ OpenAI-compatible (Gemini: roadmap) | — | settings |
| Endpoint local-only policy | — | ✅ | ✅ | ATS exception only for loopback | toggle |
| Observation | UIElement + observation shape | accessibility tree | structured types | DOM snapshot / (SCK future) | renders |
| Execution | action schema | gestures/global actions | — | DOM ops, URL open, shortcuts | — |
| Audit | schema + iOS event kinds | JSONL | JSONL + lifecycle events | emits raw results | viewer |
| Chat routing | — | ✅ | ✅ | — | UI |
| API key storage | — | Android Keystore | — | Keychain | settings |

## 5. Protocol seams (summary — full signatures in API_CONTRACTS.md)

```swift
protocol AgentSurface   { observe() → ScreenObservation ; execute(AgentAction) → ExecutionResult }
protocol ModelBackend   { complete(system:user:…) → ModelReply }
protocol ApprovalAuthorizing { request(risk:reason:action:) → Bool }   // default-deny
protocol StopSwitch     { isStopRequested ; requestStop() }
protocol AuditSink      { append(AuditEvent) }
protocol PolicyEvaluating { checkScreen(obs) ; checkAction(…) → PolicyDecision }
```

`PlatformCapabilities = Set<Capability>` is passed **into** the policy engine; an action
the platform cannot back is a policy `deny` *before* the model can blame an adapter
(fail-closed: capability absence looks like policy, never like a crash).

## 6. Data flows

### 6.1 Chat (no execution)

```
User text → ChatRouter.route
  ├─ .reply(text)            → transcript (kind=chat)
  ├─ .askClarification(q)    → transcript (kind=clarification)
  ├─ .profileSetup(msg)      → transcript (kind=notice)   [Android parity; local]
  └─ .startTask(task, ack)   → ack in transcript + AgentSession.start(task)
       (deterministic prefix: "task:" always routes to the loop — contract rule)
```

### 6.2 Agent run (one step)

```
phase: observing
  surface.observe() ──throws──► error → audit(error) → outcome failed (adapter honest)
            │
            ▼
  policy.checkScreen(obs) ──deny──► audit(observed + denied) → loop ends (model never sees it)
            │ allow
            ▼
  audit(.observed)  ── prompt = PromptBuilder(task, obs, history, lastError)
            ▼
phase: proposing
  backend.complete(...) ──throws──► mapped failure → audit(error) → failed/timedOut
            ▼
  ActionParser.parse ──error──► correction (attempt-tagged) → re-request (≤ maxRetries)
            ▼
  audit(.proposed, includes raw reply + parsed action)     ← NOT executed, never implied
            ▼
phase: awaitingApproval  (policy decision)
  .deny        → audit(.denied)  → result line fed back to model (no execution)
  .allow       → no user prompt (LOW tier; step-by-step mode can force approval)
  .requireApproval → ApprovalCoordinator.request
        ├─ granted → audit(.approved, source=user)
        ├─ denied  → audit(.denied)
        ├─ timeout / STOP → audit(.denied, reason=default-deny|stopped) → DENIED
        ▼
phase: executing
  stop.isStopRequested? → audit(.stopped) → outcome stoppedByUser
  surface.execute(action)
        ├─ .executed(detail, changed) → audit(.executed)
        ├─ .failed(reason)            → audit(.failed) → fed back to model
        ├─ .denied(reason)            → audit(.denied)  (adapter-level capability refusal)
        └─ .cancelled                 → audit(.stopped)
            ▼
phase: verifying
  surface.observe() again → compare observation.id (content hash)
        changed → audit(.verified, verified=true, changed=true)
        same    → audit(.verified… verified=false) + "NO CHANGE" history line
            ▼
  loop (step++, LoopGuard, unchanged-streak, budgets) or finish(outcome)
  audit(.session_end, outcome + stage contract fields)
```

### 6.3 Approval timing

Timeouts are measured by the coordinator with an injectable clock (tests use 0 ms);
production default mirrors Android's 120 s. **Default is always DENY** — dismissal,
cancellation, or death of the request yields denial (contract floor).

## 7. Security boundary analysis

### 7.1 Where the boundary sits

```
        ┌────────────── model (untrusted) ──────────────┐
        │  may PROPOSE any action; may never decide     │
        └───────────────────┬───────────────────────────┘
                            ▼
   ┌──────────── CODE boundary (policy — trusted) ────────────┐
   │ 1. capability gate (platform can't back it → deny)       │
   │ 2. screen gate (sensitive observation → deny, model out) │
   │ 3. action floors (URL scheme, password-like fields,      │
   │    destructive wording, capability set)                  │
   │ 4. risk tier → allow / requireApproval / deny            │
   │ 5. approval coordinator (explicit human; default-deny)   │
   │ 6. STOP check                                            │
   └───────────────────┬──────────────────────────────────────┘
                       ▼
   ┌──────────── adapter (permitted APIs only) ───────────────┐
   │ executes exactly one already-approved action;            │
   │ reports what actually happened — never optimistically    │
   └──────────────────────────────────────────────────────────┘
```

### 7.2 Explicit non-goals (architectural constraints, not backlog items)

No private APIs · no undocumented entitlements · no cross-app UI injection · no hidden
screen capture (SCK/ReplayKit require the system picker + visible indicators) · no
background-mode abuse (runs live in the foreground session) · no Autopilot equivalent ·
no feature-parity claims where the OS says no (discovery §15.1 remains the public list).

### 7.3 The six-state rule (prototype-enforced)

`AuditEventKind` sequences are asserted by tests: `executed` requires a prior `approved`
(or an `allow` decision recorded as approved-by-policy), `verified` requires a prior
`executed` **and** a fresh observation, `observed` always precedes `proposed` for the
same step. The Run UI renders each state as a distinct chip — a step that stops at
`proposed` is visibly incomplete. **No code path may synthesize `executed` from a
model reply.**

### 7.3b Secrets

API keys: Keychain only (`KeychainStore`), never UserDefaults, never logged, never in
request logs (`requestBodyRedacted` parity). No secrets exist in this repository;
`.gitignore` covers generated project files.

## 8. Android impact (Checkpoint 3 result)

| Change | Result |
|---|---|
| Kotlin source files modified | **0** |
| Gradle modules modified | **0** |
| New Kotlin tests | 0 (contract conformance tests for Kotlin are future work — see roadmap) |
| New directories | `shared/contract/` (data/docs), `ios/` (new platform), docs |

The intelligence layer was already exposed behind Android-free seams (`AgentLoop`,
`PolicyEngine`, `PromptBuilder`, `llm/*` pure parts — discovery §2.3). The minimum change
required to "expose reusable intelligence" was therefore **documentation of the existing
contract**, not refactoring. Backwards compatibility is trivially preserved.

## 9. Validation strategy (how we know what we know)

| Tier | What it proves | Where it runs |
|---|---|---|
| T1 contract tests | Swift CORE conforms to `shared/contract/` shapes | CI: `swift test` (macOS runner) |
| T2 behavior tests | loop/policy/approval/STOP/audit semantics with fakes | CI: `swift test` |
| T3 wire tests | OpenAI-compatible backend against mocked `URLProtocol` | CI: `swift test` |
| T4 compile validation | App target + spikes compile for iOS Simulator | CI: `xcodebuild` (macOS runner) |
| T5 simulator runtime | UI + WKWebView flow on a simulator | local Mac (not claimed by this repo's CI) |
| T6 device runtime | SCK picker, Shortcuts headless, notification background budget | **device — UNVALIDATED, roadmap** |

Nothing in this repository claims T5/T6 results. `CRADEL_IOS_TEST_REPORT.md` reports only
T1–T4 with real CI run ids.

---

## Modules added by the 2026-12 remediation pass

| Module | Layer | Responsibility |
|---|---|---|
| `CRADELCore/AuditStore.swift` | core | JSONL codec, redaction, tolerant reader, daily file destination, inspection helpers |
| `CRADELCore/SessionStore.swift` | core | chat + run-row persistence, fail-safe decode, interruption classification, resume-task construction |
| `CRADELCore/TransportPolicy.swift` | core | pre-bytes load validation, redirect decisions, URLSession redirect delegate |
| `CRADELCore/UntrustedContent.swift` | core | injection scanner (Android port, total function) |
| `CRADELCore/RiskGrounder.swift` | core | deterministic label/payload → risk class (makes confirmRiskyActions real) |
| `CRADELAdapter` → `ApprovalNotificationPolicy` (in `Notifications.swift`) | adapter | pure notification-approval decisions (id/STOP/expiry) |
| `App/AppDelegate.swift` | app | `UNUserNotificationCenter` delegate routing (id-bound) |
| `App/SessionModel` additions | app | persistence wiring, answer-and-resume, notification twin lifecycle, STOP cancel |

Data flow notes:
- Audit writes are fire-and-forget with counted failures — the UI surface
  (`Settings → Audit → Storage health`) reports them; nothing pretends a write landed.
- Session restore runs **classification only** at init; execution starts exclusively
  from explicit user actions and always begins with a fresh observation.
- `DOMSurface` binds refs → fingerprints at `observe()`; execute re-derives identity
  in-page and answers `ok|stale|fail`. Enforcement is live from the first observation
  (the loop always observes before proposing).
- The backend's session is owned by `OpenAICompatBackend` (redirect-guarded); tests
  inject URLProtocol sessions at the declared seam.
