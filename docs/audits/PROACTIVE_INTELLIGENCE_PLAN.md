# CRADEL Desktop — Proactive, Context-Aware Assistance
## CHECKPOINT 1: Reconnaissance Audit & Implementation Plan

**Directive:** `CRADEL_Proactive_Intelligence_Implementation_Directive.txt` (attached)
**Date:** 2026-12-09 · **Branch:** `arena/c81ef63b-phone-agent` @ `61dcebb` (= origin, clean)
**Approval status:** *Auto-approved.* The user standing instruction: "all phases are auto
approved from now after all phases are implemented successfully" — no approval gates
remain between stages; each stage proceeds once the previous stage's CI is green.
**Directive rule applied first:** every claim below was verified in source, not README.

---

## 1. VERIFIED EXISTING CAPABILITIES (source references)

| Capability | Where (verified) | Notes |
|---|---|---|
| Planning/execution loop | `PhoneAgent/core/agent/…/agent/AgentLoop.kt` | steps, recovery ladder, budgets, `RunOutcome` taxonomy; state exposed as `StateFlow<RunSnapshot>` incl. `steps`, `stepCount`, `metrics` |
| Safety choke point | `core/agent/…/service/GuardedActionRunner.kt` | policy → approval → STOP → execute; **shared by Android and desktop** (extracted Phase B); `PolicyGate`/`ApprovalHandler`/`ApprovalLedger` all in `core/agent/…/policy/` |
| Policy engine + risk floors | `core/agent/…/policy/PolicyEngine.kt`, `PolicyModels.kt`, `AppPolicyEngine.kt` | deterministic; parity-pinned by `shared/contract/policy-parity-vectors.json` (22 vectors, Android+iOS CI) |
| Model abstraction | `core/agent/…/llm/OpenAiCompatBackend.kt` (`interface LlmBackend`), `BackendFactory.kt` (`createBackend`) | cloud/local, OpenAI-compat + Gemini, no hardcoded provider; `localOnly` flag exists |
| Action/tool set | `core/agent/…/actions/Action.kt` (sealed), `ActionParser.kt`, `llm/ActionGrammar.kt` | **fixed grammar** — no dynamic capability registry exists |
| Task-state signals | `core/agent/…/agent/TaskState.kt` (`TaskStateTracker`), `LoopGuard.kt` | anchors, relevance, loop-abort detection — *inside a run only* |
| Evidence/audit | `data/AuditLog.kt` (Android, Context-coupled) + `desktop/DesktopAudit.kt` (33-key JSONL pinned to contract) | `shared/contract/audit-schema.json` defines `fields` + `invariants` |
| Conversation/memory (Android) | `data/ConversationRepository.kt` (DataStore), `PromptBuilder.memorySummary` (core) | desktop has no persistence yet (Phase B: args+env only) |
| Event plumbing (Android) | `ui/stop/StopStore.kt` (`stopEvents` StateFlow), `AgentService` watchers | desktop has **no** event bus |
| Interaction channels | Android: Compose UI + notifications; iOS: SwiftUI + `UNNotificationAction` (approve/deny) | **desktop: headless CLI only** (Phase B), no UI, no voice |
| CI | `.github/workflows/{build,ios,desktop,emulator,native-engine}.yml` | desktop.yml = plain-JVM gate (no Android SDK) |
| Cross-device / agent messaging | **none** — greps for `task_started`, `review_finding`, `delegation_*`, peer/relay/sync in `shared/`, `PhoneAgent/`, `ios/` return nothing | directive's "existing connectivity" assumption is false here |
| Intent Guardian | **none** — no objective/constraint/drift implementation anywhere in core | directive's "existing Intent Guardian work" does not exist in this repo |
| Voice on desktop | **none** — no TTS/voice stack in `desktop/` or `core/` | text-first is the only honest base (directive §8 allows) |

## 2. PARTIAL IMPLEMENTATIONS

- **Suggestion-like UX:** none. (Android approval dialogs are reactive, not proactive.)
- **Evidence assessment:** audit rows exist per step, but nothing *queries* them for
  "completion claim vs evidence" mismatches — the raw material is there.
- **Blocker detection:** `LoopGuard`/`unchangedAbortStreak` detect in-run loops;
  nothing observes cross-session or user-visible blockers.
- **Permissions:** policy floors + approval ledger cover *actions*; there are **no
  observation/context permissions** (providers don't exist yet).

## 3. MISSING CAPABILITIES (directive scope, all to build)

1. Typed working-context model + freshness/expiry (§5)
2. Permission-aware context providers (§4) — none exist
3. Opportunity-detection pipeline stages A–F (§6)
4. Proactive decision engine with reasons/cooldowns/quiet hours (§7)
5. Suggestion surface + accept/dismiss/defer/why + pause/mute (§8, text-first)
6. Cross-device versioned messaging contract + PC-side mailbox (§9)
7. Intent/objective registry + drift rules (§10)
8. Privacy controls: observation permissions, exclusions, visible-active indicator (§11)
9. Metrics for event/candidate/model-call volumes (§12)

## 4. CONTRACTS THAT MUST BE PRESERVED

- `shared/contract/`: action-schema, policy-vocabulary **v1 byte-identical + v2**,
  audit-schema (33 keys — `DesktopAudit.REQUIRED_KEYS` pins them), run-taxonomy,
  prompt-contract, **22 policy-parity vectors** (both mobile suites must stay green).
- Portable-core boundary: **zero `android.*`/`androidx.*` imports in `core/agent` and
  desktop** (CI-enforced by inspection; keep it that way). Desktop-only APIs stay in
  `desktop/…` adapters (directive §3.2).
- `PolicyGate`/`ApprovalLedger`/`GuardedActionRunner` semantics (deny never throws;
  approvals fingerprint-bound, single-use, audited).
- `LlmBackend` abstraction — no provider/model/transport hardcoding (§3.1).
- CI gates: 618/61 aggregate, coverage ≥80% parser/loop/policy/backend, benchmark
  baselines, iOS 198 tests, desktop plain-JVM suite.
- Session working rules (user-level, supersede the directive's generic no-push rule
  for this session): commits/pushes to the session branch only, for CI validation;
  docs-only `[skip ci]`; rebase over bot commits; **no merges/releases without the
  user**; never reset/clean working tree; never weaken security for demos.

## 5. RISKS & CONSTRAINTS (and how the plan handles them)

| Risk | Handling |
|---|---|
| Covert-surveillance appearance | providers are explicit, typed, bounded, revocable; **no** screenshot/keystroke/FS-index providers in scope; CDP observes only the browser the user pointed CRADEL at |
| LLM-dependence of decisions | §6/§7 stages deterministic (rules, dedup, cooldowns, evidence checks); LLM only for contextual phrasing/relevance where explicitly invoked; confidence = composite, documented |
| Noise | conservative defaults: silent when uncertain; cooldowns, dedup, quiet hours, dismissal memory; every suppression gets a reason code |
| Resource blowups | event-driven + debounce + bounded payloads; deterministic filter BEFORE any model call (§12) |
| Untrusted agent messages | schema+identity+expiry+capability+**recipient-side** permission validation; idempotency keys (§9, AC9/AC10) |
| False claims | every suggestion carries evidence refs; "I can't find evidence" wording enforced by tests (AC3) |
| Scope explosion | directive checkpoints staged below; each stage ships tested and CI-green before the next |
| No real phone agent | mock-agent integration tests, **explicitly labeled** (directive §9 last paragraph) |
| Directive assumes Intent Guardian + voice + connectivity exist | verified absent (§1 above) → smallest new foundations, documented as new subsystems, not "integrations" |

## 6. STAGED IMPLEMENTATION PLAN (auto-approved; each stage = CI-green gate)

> Ordering rationale: the directive needs *observation substrate* first. **Stage 0 =
> tri-platform Phase C (CDP browser surface)** — already the approved next phase, and
> it doubles as the directive's first real context provider (browser activity).

### Stage 0 — Phase C: CDP browser surface *(started 2026-12-09)*
`desktop/surface/cdp/`: `CdpClient` (target discovery over HTTP + WebSocket protocol
on **okhttp — already a dependency, no new deps**), `CdpSurface : ScreenObserver`
(DOM → the same node grammar Android emits, sensitive-field exclusion, content hash),
executor mapping Tap/TypeText/Scroll/Press/OpenUrl → CDP input/page events, CLI
`--surface cdp --cdp-url …` (default stays `stub`). Tests: hand-rolled fake CDP
server (JDK HttpServer + minimal WebSocket fixture — no new test deps) + parser
round-trips; `desktop.yml` gate.
**ACs touched:** AC11 (platform boundary), AC6 (provider failure without state
corruption), AC7 (cancellation).

### Stage 1 — CHECKPOINT 2: context foundation (§4/§5)
`desktop/context/`: `ContextRecord` typed + ` freshness/expiry/permission scope;
providers: **`TaskStateProvider`** (core loop/audit state — zero new permissions) and
**`CdpBrowserProvider`** (Stage 0 substrate, active-tab URL/title/DOM excerpts with
user opt-in flag), then **`WorkspaceProvider`** (explicit cwd + git metadata only —
no FS index). Permission object per provider (observe/scope/exclusions/revocation/
share-policy). Tests: no-permission ⇒ empty record (AC1), expiry (stale ⇒ never
"current"), revocation mid-run.
**Gate:** desktop.yml green, no `android.*` in new code.

### Stage 2 — CHECKPOINT 3: opportunity pipeline (§6/§7)
`desktop/proactive/`: staged, separately-testable: `SignalIntake` (loop events, task
state, provider deltas, agent messages — debounced) → `CandidateGenerator`
(deterministic rules: evidence-gap, contract-drift vs `shared/contract`, repeated
blocker, overlooked-check … + optional model reasoning behind `LlmBackend`) →
`EvidenceAssessor` (refs + freshness; "can't find evidence" semantics) →
`PolicyCheck` (existing `PolicyGate` + new observation permissions) →
`DecisionEngine` (composite score = evidence quality × freshness × reliability ×
rule checks; thresholds, cooldown, dedup, quiet hours, focus mode, per-category
prefs; reason codes `surfaced|deferred|suppressed_*|expired_stale_context`) →
`OutcomeTracker` (accepted/dismissed/deferred/ignored; dismissal memory; silence ≠
consent). Persistence: `suggestions.jsonl` (schema in `shared/contract/` — additive
new file, v1 contract untouched). Audit rows reuse `DesktopAudit` key discipline.
**ACs:** AC2, AC3, AC4, AC8, AC12 (first controlled-scenario suggestion), AC6.

### Stage 3 — CHECKPOINT 4: suggestion surface (§8)
Text-first: terminal/CLI surface now + Compose window in Phase D (existing UI
architecture once it exists; **no new voice stack** — voice only if/when a desktop
voice channel exists; text works without it). Actions: accept / dismiss / defer /
inspect-evidence / ask-why / follow-up; immediate pause+mute; quiet hours; frequency
controls; wording rules (specific, evidence-based, asks before acting) enforced by
tests. **Suggestion never authorizes action** (AC5) — accept → prepare + show diff,
human approves (existing approval flow).

### Stage 4 — CHECKPOINT 5: cross-device foundation (§9)
New **additive** `shared/contract/agent-messaging.v1.json` + `core/agent`-adjacent
`desktop/collab/` (or `core/agent` if pure): 12 message kinds, ids/correlation/
expiry/idempotency, capability descriptor, recipient-side permission validation,
delegation/review state machine (propose→accept/decline→evidence→complete), mailbox
with bounded queue + audit. **Mock phone agent** integration tests, labeled mock.
Transport is pluggable (file-drop/local socket later); no real device claimed (AC9,
AC10, AC12-labeled).
**Mobile work documented, not faked:** phone side needs the same contract + a
mailbox service — listed in the final report as remaining work.

### Stage 5 — CHECKPOINT 6: intent guardian (§10)
Minimal registry: objectives/decisions/constraints as typed records (user-confirmed
vs inference distinguished), drift rules (constraint-violating change, completion
without evidence, new requirement vs in-progress work) → emits into Stage 2 pipeline
as a candidate source with evidence refs. No duplicate "guardian" — one registry.
**AC:** traceable drift scenario test.

### Stage 6 — CHECKPOINT 7: verification & handoff
Full sweep: unit+integration+desktop+contract suites, all 5 workflows green, coverage
gates, parity vectors untouched; final report (files, decisions, test outcomes, CI
status, demonstrated scenarios incl. the controlled proactive suggestion, security
behavior, perf observations, limitations, remaining mobile work, risks).

**Sequencing note:** Stage 0 lands as tri-platform Phase C on the existing PR; each
subsequent stage = its own push + CI cycle + report update, proceeding automatically
under the standing auto-approval (stopping only for a genuine blocker, contract
conflict, or destructive ambiguity, per directive §15).

## ACCEPTANCE-CRITERIA MAP

| AC | Stage(s) | Proof |
|---|---|---|
| AC1 permission-respecting context | 1 | provider tests: no-permission ⇒ no data |
| AC2 useful suggestion | 2,3 | controlled-scenario test with fixed evidence |
| AC3 no unsupported claims | 2 | missing-evidence wording test |
| AC4 noise suppression | 2 | dedup/cooldown/quiet-hours tests |
| AC5 user control | 3 | accept ⇒ prepare-only; no side effect w/o approval |
| AC6 model independence | 0,2 | provider-failure tests; rules run with zero LLM calls |
| AC7 lifecycle correctness | 0,1 | cancel/shutdown/recovery tests, no orphan jobs |
| AC8 auditable decisions | 2 | reason codes + evidence refs in suggestions.jsonl |
| AC9 message validation | 4 | untrusted-message fuzz/fixture tests |
| AC10 collaboration safety | 4 | dup/unavailable/decline/conflict tests |
| AC11 platform boundaries | 0–5 | no android imports in core/desktop; contracts green |
| AC12 demonstrated experience | 0,6 | repeatable demo scenario; mock labeled |

*End of CHECKPOINT 1. Proceeding to Stage 0 (Phase C) implementation — directive §2:
"Do not stop after writing a proposal."*

---

## STAGE PROGRESS LOG (auto-approved; evidence per stage)

### Stage 0 — Phase C / CDP browser surface — ✅ COMPLETE (2026-12-09)

- **Delivered:** `DesktopSurface` seam, `surface/cdp/` client + surface,
  `--surface stub|cdp` / `--cdp-url` CLI, `FakeCdpServer` fixture,
  `CdpSurfaceTest` (15 tests), `CdpIntegrationIT` (full-loop real-click test),
  extended `CliArgsTest`.
- **CI (three green, head `02d2591`):** Desktop `48308753042` ✅ · Build
  `48308752461` ✅ · iOS `48308753249` ✅ (cancelled xcodebuild rerun green).
- **Evidence block:** `CRADEL_TRIPLATFORM_AUDIT_AND_PLAN.md` → "Phase C —
  EXECUTED" (includes the CI-driven defect log and the two honest gate
  deviations: in-process fixture instead of real Chromium; parity vectors
  remain Android-covered).

### Stage 1 — CHECKPOINT 2 / context foundation — ✅ COMPLETE (2026-12-09)

- **Delivered:** `desktop/context/` — `ContextRecord` (typed sealed payload,
  `observedAtMs`/`ttlMs`, single `isCurrent` freshness gate), deny-by-default
  `ContextPermissionRegistry` (observe/scope/exclusions/share-policy/
  time-stamped revocation), providers `TaskStateProvider`,
  `CdpBrowserProvider` (opt-in, host scope, capped structural excerpt — no
  page text, no screenshots), `WorkspaceProvider` (explicit root + git branch/
  dirty only, no FS index); `CdpSurface.lastPageRef` seam.
- **Tests:** `ContextProvidersTest` (10 tests) pins AC1 (no permission ⇒
  empty record), §5 expiry (stale ⇒ never current, incl. clock-skew),
  revocation mid-run, scope/exclusion precedence, share policy, git metadata.
- **CI (three green, head `ad31211`):** Desktop `48316044275` ✅ · Build
  `48316044392` ✅ · iOS `48316044307` ✅ (simulator-device flake rerun green).
- **CI-driven fix:** `TaskStateProvider` constructor order (lambda last for
  trailing-lambda call sites).
- **Gate check:** no `android.*` imports in `desktop/context/` (pure JVM).

### Stage 2 — CHECKPOINT 3 / opportunity pipeline — ✅ COMPLETE (2026-12-09)

- **Delivered:** `desktop/proactive/` six-stage pipeline — `SignalIntake`
  (per-identity debounce that deliberately does NOT collapse group-keyed
  events the rules need), `CandidateGenerator` (four deterministic rules:
  evidence-gap / contract-drift / repeated-blocker / overlooked-check —
  zero LLM calls — plus optional labeled `ModelReasoner` behind the existing
  `LlmBackend` whose failure yields empty output, never fabricated
  candidates), `EvidenceAssessor` (pinned AC3 wording
  "can't find evidence for this suggestion" + freshness math),
  `PolicyCheck` (Stage 1 permission registry gates evidence providers),
  `DecisionEngine` (documented 10-step order, score = evidenceQuality ×
  reliability, reason codes surfaced/deferred_*/suppressed_*/expired_stale_context,
  dedup, cooldown, quiet hours with injected clock, focus mode, per-category
  prefs), `OutcomeTracker` (dismissal memory; **silence never counts as
  consent**; IGNORED ≠ ACCEPTED), `SuggestionLog` (append-only
  `suggestions.jsonl`, 13 pinned keys, every decision logged incl.
  suppressions).
- **Contract:** new additive `shared/contract/suggestions-schema.v1.json`
  (v1 audit/action/policy contracts untouched).
- **Tests:** `ProactivePipelineTest` (16 tests) — intake debounce, all four
  rules + counter-cases, assessor wording/freshness, policy
  grant→revoke→block, every reason code on its trigger, dedup/cooldown,
  silence-is-not-consent, zero-LLM rule path, provider-failure isolation,
  model labeling with no invented evidence, pinned jsonl keys/vocabulary,
  and the **AC12 controlled scenario**: task-state-only context surfaces
  exactly one evidence-backed suggestion persisted to suggestions.jsonl.
- **CI (three green, head `35bef22`):** Desktop `48324106886` ✅ · Build
  `48324106759` ✅ · iOS `48324106849` ✅ (cancelled launch-smoke job rerun
  green — CRADELKit + xcodebuild passed first attempt; iOS untouched).
- **CI-driven fixes:** nullable-reasoner smart-cast inside `runCatching`
  (bind to local), `ChatCompletionResponse.Choice` positional-vs-named
  `message` parameter in the fake backends.

### Stage 3 — CHECKPOINT 4 / suggestion surface — ✅ COMPLETE (2026-12-09)

- **Delivered:** `desktop/suggest/` — pure `SuggestionCommands` parser (full §8
  verb set: accept/dismiss/defer/evidence/why/follow-up, pause/resume,
  mute[minutes]/unmute, list/help/quit), `SuggestionView` renderer with the
  wording rules enforced by shape + test (specific title/detail, evidence refs
  OR the pinned can't-find-evidence note, closing line states nothing runs
  until approval), `SuggestionSurfaceController` (pause, timed mute, quiet
  hours, rolling frequency window; outcomes feed the Stage 2 tracker;
  follow-up queues a signal merged into the next pass), scripted-stdin
  `SuggestionRepl`, and `PreparedProposal` — **prepare-only by construction**:
  the suggest package imports no runner/surface/backend (structural AC5),
  `requiresApproval=true` is unconditional, accept records ACCEPTED in the
  tracker without executing anything.
- **CLI:** opt-in `--suggest` (default off) opens the session after the run
  with task-state context + browser context only when `--surface cdp` was
  already chosen; suggest-session failures never change the run exit code.
- **Tests:** `SuggestionSurfaceTest` (14 tests) — parsing, wording (AC2/AC3),
  prepare-only accept (AC5), dismissal memory → next-pass suppression,
  defer, pause/resume, mute expiry on injected clock, quiet hours,
  frequency window, why/evidence, follow-up merge, scripted REPL session;
  `CliArgsTest` +1 for the flag; structural import-scan (no execution-capable
  imports in `suggest/`).
- **CI (three green, head `12f0b8b`):** Desktop `48355682169` ✅ · Build
  `48355681559` ✅ · iOS `48355681764` ✅ (two macOS-capacity cancels of the
  xcodebuild job, both rerun green; CRADELKit green first attempt each time).
- **CI-driven fixes:** `BrowserTab` has no `host` field (scope checks live in
  the provider); eleven expression-body `runBlocking` tests coerced to
  `runBlocking<Unit>` for JUnit4's void-method rule.

### Stage 4 — CHECKPOINT 5 / cross-device foundation — ✅ COMPLETE (2026-12-09)

- **Contract (additive):** `shared/contract/agent-messaging.v1.json` —
  envelope (v/id/kind/correlation/delegation/addresses/timestamps/capability/
  string-payload), **exactly 12 kinds** (hello, hello_ack, propose, accept,
  decline, evidence, complete, cancel, status, review_request,
  review_decision, error), delegation machine
  propose→accept/decline→evidence→complete (+cancel, evidence-first), review
  machine, and the invariants (idempotency, expiry, recipient-side permission,
  handshake-gated propose, bounded mailbox, full audit, mock labeling).
  README artifacts table updated; phone side listed as **future/remaining
  work** — not faked.
- **Implementation:** `desktop/collab/` (pure JVM, transport-free — raw
  strings in/out so file-drop/local-socket transports plug in later):
  strict `MessageCodec` (untrusted input → reject codes, never throws),
  `MessageValidator` (receiver decides: addressed-to-me, expiry, allowed
  senders, size), `Mailbox` (bounded + idempotent + audited overflow),
  `DelegationLedger` (illegal transitions rejected with state untouched),
  `CollabSession` (same machines on outbound sends, auto hello_ack,
  capability tracking, session audit trail).
- **Tests:** `CollabSessionTest` (13 tests) + `MockPhoneAgent` (test
  fixture, explicitly labeled MOCK): codec round-trip of all 12 kinds,
  AC9 fuzz barrage with precise codes + post-fuzz state integrity,
  AC10 dup/unavailable/decline/conflict/mailbox-overflow, review
  approve-once conflict, capability handshake both ways, and the AC12-labeled
  mock end-to-end (evidence-first history, correlation ids, audit trail).
- **CI (three green, no reruns, head `1af75b9`):** Desktop `48467905257` ✅ ·
  Build `48467905210` ✅ · iOS `48467905215` ✅.
- **Deliberate scope choice:** `desktop/collab` (not `core/agent`) keeps the
  foundation JVM-pure without touching the shared Android core; moving it to
  core later is a mechanical refactor once the phone side exists.

### Stage 5 — CHECKPOINT 6 / intent drift guardian — ✅ COMPLETE (2026-12-03)

- **Delivered:** `desktop/intent/` — ONE `IntentRegistry` per session
  (guarded transitions: confirm/infer/complete/supersede/withdraw; inference
  never overwrites a user-confirmed constraint without supersede);
  `DriftDetector` with exactly three traceable rules —
  `constraint-violating-change`, `completion-without-evidence`,
  `new-requirement-vs-in-progress`; every `DriftFinding` cites the involved
  intent-record ids plus `EvidenceRef("intent-record", …)`; `IntentDriftSource`
  bridges findings into the Stage 2 pipeline via a new additive
  `CandidateSource` seam (`ruleId = intent-drift:<rule>`, category `intent`,
  reliability 1.0) → `suggestions.jsonl`.
- **Tests:** `IntentGuardianTest` (8 tests) incl. the named AC traceable
  drift scenario: registry → scan → pipeline → `suggestions.jsonl` row cites
  the SAME intent-record ids as the finding.
- **CI (three green, head `f9767f5`):** Desktop `48479994540` ✅ · Build
  `48479994537` ✅ · iOS `48479994511` ✅.
- **CI-driven fix:** wrong `kotlin.coroutines.runBlocking` import in
  `IntentDriftSource.kt` + tests → `kotlinx.coroutines.runBlocking` (code
  `e3eba19` → fix `f9767f5`; no reruns needed).
- **ACs:** AC3/AC4 (drift + traceable), AC10 (guardian vs automation),
  AC12 (evidence-backed, zero LLM calls).

### Stage 6 — CHECKPOINT 7 / verification & handoff — ✅ COMPLETE (2026-12-03)

- **Full sweep performed against existing green runs** at verification head
  `f9767f5` (all three push workflows ✅; no code changes in this stage —
  docs-only report push, `[skip ci]` per convention).
- **704 test methods green in CI** (552 core + 66 app + 86 desktop) plus the
  iOS swift suite; coverage gate (`scripts/coverage_gate.py`) passed inside
  the green Build run; parity vectors byte-identical to `main`; zero
  `import android` in `desktop/`/`core/` (AC11).
- **All 12 acceptance criteria** verified — proofs in the AC map below.
- **Final report:** see "STAGE 6 — VERIFICATION & FINAL REPORT" at the end
  of this file (files, decisions, test outcomes, CI status, demonstrated
  scenarios, security behavior, perf observations, limitations, remaining
  mobile work, risks).

## STAGE 6 — VERIFICATION & FINAL REPORT (CHECKPOINT 7)

**Verification head:** `f9767f5` (code) + `bf48021` (docs, `[skip ci]`) ·
branch `arena/c81ef63b-phone-agent` · PR #28 (Phase C + Stages 1–5, open —
merge/release not authorized) · date 2026-12-03.

### 1. CI status — all push workflows green at `f9767f5`

| Workflow (trigger) | Run | Result | Duration |
|---|---|---|---|
| Desktop (push) — `:core:agent:test` + `:desktop:test` | `48479994540` | ✅ | ~94 s |
| Build debug APK (push) — `assembleDebug testDebugUnitTest coverageReport assembleDebugAndroidTest` + `scripts/coverage_gate.py` | `48479994537` | ✅ | ~86 s |
| iOS (push) — CRADELKit swift tests + CRADELApp xcodebuild + simulator launch smoke | `48479994511` | ✅ | ~6.8 min |
| emulator.yml (**workflow_dispatch only**) | never invoked | n/a | n/a |
| native-engine.yml (**workflow_dispatch only**) | never invoked | n/a | n/a |

The two dispatch-only workflows are manual by design and are not part of
the push gate; they have never been run in this repository (honest note).

### 2. Test outcomes — 704 test methods, all green (CI evidence only; no local JVM/Swift toolchain exists in this environment)

- **core/agent: 552** + **app: 66 = 618** JVM/Android unit tests — Build
  workflow green (Phase B baseline: 0 failures / 61 skips; unchanged suites).
- **desktop: 86** — CliArgsTest 8 · DesktopLoopIT 2 · CollabSessionTest 13 ·
  ContextProvidersTest 11 · ProactivePipelineTest 16 · SuggestionSurfaceTest 14 ·
  CdpSurfaceTest 13 · CdpIntegrationIT 1 · IntentGuardianTest 8
  (helpers `MockPhoneAgent`/`FakeCdpServer` contain no tests and are labeled).
- **iOS:** CRADELKit swift test job green (198 tests per Phase A audit).

### 3. Acceptance-criteria map (all verified)

| AC | Stage(s) | Proof |
|---|---|---|
| AC1 permission-respecting context | 1 | `ContextProvidersTest`: no permission ⇒ empty record; revocation/scope/exclusions |
| AC2 useful suggestion | 2,3 | `ProactivePipelineTest` controlled scenario with fixed evidence |
| AC3 no unsupported claims | 2 | missing-evidence wording test ("can't find evidence for this suggestion") |
| AC4 noise suppression | 2,3 | dedup/cooldown/quiet-hours/dismissal-memory tests |
| AC5 user control | 3 | accept ⇒ prepare-only, `requiresApproval=true` always; no side effect |
| AC6 model independence | 0,2 | provider-failure tests; deterministic rules run with zero LLM calls |
| AC7 lifecycle correctness | 0,3 | cancel/shutdown/recovery tests; suggest failure never changes exit code |
| AC8 auditable decisions | 2 | reason codes + evidence refs in `suggestions.jsonl` |
| AC9 message validation | 4 | AC9 fuzz barrage → precise reject codes, never throws, state intact |
| AC10 collaboration safety | 4 | dup/unavailable/decline/conflict/mailbox-overflow tests |
| AC11 platform boundaries | 0–5 | zero `import android` in desktop/core (verified at report time); parity vectors untouched; contracts green |
| AC12 demonstrated experience | 0,6 | repeatable CI scenarios incl. controlled proactive suggestion + traceable drift; mocks labeled |

### 4. Delivered files (branch vs `main`: 51 files, +5100 / −1091)

- **Contracts (additive):** `shared/contract/suggestions-schema.v1.json`,
  `shared/contract/agent-messaging.v1.json`, README artifacts rows.
- **Desktop packages:** `surface/cdp/` (CDP client + surface + fixture),
  `context/`, `proactive/`, `suggest/`, `collab/`, `intent/` + `Main.kt`
  CLI (`--surface stub|cdp`, `--cdp-url`, `--suggest`).
- **Tests:** 9 desktop suites (86 tests) + extended CliArgs/CDP fixtures.
- **Docs:** `PROACTIVE_INTELLIGENCE_PLAN.md` (plan + stage progress log +
  this report), `CRADEL_TRIPLATFORM_AUDIT_AND_PLAN.md` EXECUTED blocks.

### 5. Demonstrated scenarios (controlled proactive suggestion)

1. **Controlled suggestion:** `ProactivePipelineTest` feeds fixed evidence →
   pipeline surfaces a suggestion with reason codes + evidence refs (AC2/AC8/AC12).
2. **Prepare-only control:** `SuggestionSurfaceTest` — accepted proposals
   always carry `requiresApproval=true`; no side effect without approval (AC5).
3. **Traceable drift:** `IntentGuardianTest` — registry → detector → pipeline
   → `suggestions.jsonl` row cites the SAME intent-record ids (named AC
   scenario, AC3/AC12).
4. **Untrusted messaging:** `CollabSessionTest` + explicitly labeled
   `MockPhoneAgent` — AC9 validation, AC10 lifecycle, mock end-to-end (AC9/AC10/AC12).
5. **Repeatable CLI (source-runnable, NOT executed here — no local JVM):**
   `cd PhoneAgent && ./gradlew :desktop:run --args='--surface cdp --cdp-url http://localhost:9222 --suggest'`
   (or `:desktop:installDist`). All runtime claims above come from CI tests,
   not from a local demo run.

### 6. Security behavior (verified in tests)

- Deny-by-default `ContextPermissionRegistry`; explicit scope/exclusions;
  time-stamped revocation; share-policy gating (AC1).
- Recipient-side validation of untrusted messages: identity, expiry, size
  (64 KiB), addressed-to-me, allowed senders — precise reject codes, audit
  without throwing (AC9); bounded mailbox overflow → `QUEUE_FULL` + audit.
- Suggestion surface: prepare-only accept, approval always required,
  gate order paused→muted→quiet→frequency, dismissal memory (AC5/AC4).
- Deterministic rules with zero LLM calls; optional labeled `ModelReasoner`
  failure yields empty output, never fabricated candidates (AC6).
- Zero `import android` in `desktop/`/`core/` (AC11, grep-verified at
  report time).

### 7. Perf observations

- CI wall times (§1) — full three-platform gate ≈ 7 minutes dominated by iOS.
- Design bounds enforced by tests: intake debounce, bounded payloads,
  mailbox capacity 100, codec cap 64 KiB, cooldown/dedup BEFORE any model
  call, TTL freshness (10 s/30 s/60 s). **No dedicated benchmark suite was
  executed** (honest limitation).

### 8. Parity & contract integrity

- Parity vectors **byte-identical to `main`** (`git diff origin/main HEAD`
  empty for `PolicyParityVectorsTest.kt`, `PolicyParityTests.swift`,
  `BackendParityTests.swift`).
- Contracts are additive-only; both schema artifacts are exercised by green
  test suites; no existing contract field changed.

### 9. Limitations & remaining mobile work

- **Phone side of agent messaging:** contract + labeled mock only; real
  phone implementation is remaining work (documented in contract README —
  not faked).
- **Android/iOS adapters** for context providers, suggestion surface, and
  intent guardian remain — stages shipped desktop-first (Option A shells).
- **No packaged binary** (jpackage = Phase E); no local demo execution
  (no JVM here); emulator.yml / native-engine.yml never exercised;
  no real-device validation claimed beyond CI simulator launch smoke.

### 10. Residual risks

- Transport for collab messages is pluggable-but-unimplemented (raw-string
  seam ready); suggestion phrasing LLM is optional and failure-safe; iOS
  parity remains stricter by design; dispatch-only workflows may rot if
  never invoked. Plan §5 risk table still applies; nothing new introduced
  by Stages 1–6 beyond the documented desktop-first scope.
