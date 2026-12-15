# Cross-device collaboration — Phase 0 map

Status: recon complete. This file records what exists vs what this
assignment must add. **No second messaging system.** Transport is the
missing piece; the v1 envelope already exists.

## 1. What is genuinely implemented (source, not README)

| Piece | State | Where |
|---|---|---|
| AgentLoop + GuardedActionRunner + ApprovalHandler | **Operational** on Android and desktop | `:core:agent`, desktop `AgentRunController`, Android `AgentRuntime` |
| STOP | **Operational** locally | Android `StopStore`; desktop `AgentRunController.stop` |
| agent-messaging.v1 | **Operational protocol, no transport** | `desktop/collab/*` + `shared/contract/agent-messaging.v1.json` |
| CollabSession / ledger / mailbox / codec | **Unit-tested** (in-process strings only) | `CollabSessionTest`, `MockPhoneAgent` (**MOCK-labeled**) |
| Phone-side collab | **Missing** (contract says "future") | no `collab` under `app/` |
| Pairing / device identity / encryption | **Missing** | — |
| Network transport | **Missing** (codec comment: file-drop/local-socket "later") | CDP WebSocket is browser-only, not agent-to-agent |
| Persistent cross-device tasks | **Missing** (ledger is in-memory, per session) | — |
| Delegation → real AgentLoop | **Missing** (mock auto-completes) | — |
| UI: paired devices / remote tasks | **Missing** | desktop tabs have no Devices; Android 4 tabs, none collab |
| Relay server | **Absent** (do not add a mandatory one) | — |
| New Gradle coordinates | **Forbidden** unless justified | version catalog unchanged |

## 2. Decisions

1. **Move the v1 protocol into `:core:agent` (`dev.phoneagent.collab`)** so
   Android and desktop share one session/ledger/codec. This is a package
   move of working code, not a rewrite. Desktop tests move with it.
2. **No second envelope.** Wire kinds stay the 12 in agent-messaging.v1.
   Richer local states (RUNNING, NEEDS_APPROVAL, BLOCKED, FAILED, REVIEW)
   live on `CoordinatedTask` and travel as `status` payloads, not new kinds.
3. **Transport: TLS-not-required first hop = ECDH + AES-GCM frames** over
   TCP, JDK only (no new deps). Pairing PIN binds the first ECDH. After
   pairing, identity keys pin the peer (impersonation of a trusted id
   fails). Length-prefixed frames, 64 KiB cap (same as codec).
4. **Discovery:** UDP beacon on the LAN (optional) + **manual host:port**
   so devices need not share Wi-Fi (Tailscale / port-forward / hotspot).
   No mandatory relay. Optional user-configured TCP relay can wait.
5. **Execution authority stays local.** Accepting a `propose` starts a
   *local* AgentLoop through GuardedActionRunner. Remote messages cannot
   skip policy, approvals, or STOP. Unpair mid-task → CANCEL.
6. **Persistence:** JSON files under an app-owned directory (desktop
   `~/.craedel/collab`, Android `filesDir/collab`). Identity private key
   never appears in logs, UI, or shared context.
7. **Proactivity:** off by default. A Devices panel can suggest
   delegation; it uses the existing suggestion/approval rules.
8. **UI:** additive. Desktop: new "Devices" tab. Android: a Devices
   section on Settings (no new bottom-tab redesign). Incoming proposes
   reuse the deny-default approval pattern.

## 3. Phase mapping

- **1** Identity, pairing store, PIN handshake, revoke.
- **2** Bidirectional encrypted link + in-memory duplex (tests) + TCP.
- **3** Persistent `CoordinatedTask` store + ack/reconnect replay.
- **4** Wire accept → local AgentLoop; evidence/complete from real outcome.
- **5** Review request/decision using existing kinds.
- **6** Awareness snapshot + optional (off) delegation suggestion.
- **7** Desktop Devices tab + Android Settings section; disconnect/cancel.
- **8** Tests for the 14 acceptance items (in-process + loopback TCP).
  Two-real-device validation is documented; this environment has no
  phone+PC pair.

## 4. Risks

- No extra Gradle deps → no libp2p/WebRTC/Noise libraries. Custom
  ECDH+AES-GCM must be small and tested.
- NAT without a relay: manual host:port is the honest path.
- Android background listen: start only when "Accept collaborations"
  is on; do not hold an unrestricted server by default.
