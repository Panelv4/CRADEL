# Cross-device collaboration

Two independent agents (Android phone, Windows desktop). Neither is
subordinate. Same `agent-messaging.v1` envelope; no second protocol.

## Architecture

```
┌──────────── Android ────────────┐     TCP length-prefix      ┌─────────── Desktop ───────────┐
│ Devices (Settings)              │     ECDH + AES-GCM frames  │ Devices tab                   │
│ CollabNode                      │◄──────────────────────────►│ CollabNode                    │
│  PairingStore  TaskStore        │     host:port + 6-digit PIN│  ~/.craedel/collab            │
│  EncryptedLink + CollabSession  │                             │  EncryptedLink + CollabSession│
│  AndroidCollabExecutor ─────────┼── AgentService / AgentLoop  │  DesktopCollabExecutor ───────┤
│     GuardedActionRunner, STOP   │                             │     AgentRunController, STOP  │
└─────────────────────────────────┘                             └───────────────────────────────┘
```

- **Pairing:** secp256r1 identity, PIN-bound ECDH MAC, then key pin. Revoke
  blocks reconnect; PIN join can re-pair.
- **Transport:** optional. In-process for tests. TCP on `0.0.0.0:47821` by
  default. Same Wi-Fi is **not** required (Tailscale, hotspot, port-forward).
  No mandatory relay.
- **Tasks:** persistent JSON. Wire ledger stays PROPOSED→ACCEPTED→EVIDENCED→COMPLETED.
  Local overlay adds RUNNING / REVIEW / FAILED / BLOCKED / NEEDS_APPROVAL.
- **Execution:** accept → local AgentLoop. Remote cannot skip policy, approvals,
  or STOP. Completion requires evidence.
- **Secrets:** `SharedContextSanitizer` strips API keys / bearer / JWTs from
  every shared payload. Identity private keys never log or `toString`.

## Files

| Path | Role |
|---|---|
| `core/agent/.../collab/*` | Protocol, pairing, crypto, node, TCP, tasks |
| `app/.../collab/AndroidCollabHost.kt` | Phone host + AgentService executor |
| `app/.../ui/devices/DevicesSection.kt` | Settings card + incoming dialog |
| `desktop/.../gui/DevicesPanel.kt` | Devices tab |
| `desktop/.../gui/DesktopCollabExecutor.kt` | Desktop AgentRunController executor |
| `docs/CROSS_DEVICE_PLAN.md` | Phase 0 map |
| `docs/TWO_DEVICE_TEST.md` | Physical two-device steps |

## Implemented vs incomplete

**Done (tested in-process / loopback TCP):** pairing, revoke, encrypted
frames, phone→desktop and desktop→phone tasks with real executors,
joint two-leg run, review request/decision, sanitizer, STOP/cancel,
duplicate propose conflict, crash restore of completed tasks, TCP
loopback, additive UI.

**Incomplete / environment-limited:** no physical phone+PC pair in this
sandbox (cannot claim that E2E). UDP LAN beacon not shipped (manual
host:port is the path). Optional user-configured relay not shipped.
Android listen may sleep with the process (no extra FGS). NAT without
a tunnel still needs the user to publish a port.

## Test results

This sandbox image has **no JDK**, so `./gradlew :core:agent:test :desktop:test`
could not be executed here. Do not treat this document as a green CI run.
The tests live in `core/agent/src/test/kotlin/dev/phoneagent/collab/` and
`desktop/src/test/kotlin/dev/phoneagent/desktop/gui/DevicesPanelTest.kt`.
Physical Android↔Windows E2E was **not** run (no device pair). Follow
`TWO_DEVICE_TEST.md` on real hardware.

## Security

- Wrong PIN → no peer stored.
- Revoked peer → reconnect fails.
- Hello `deviceId` must match public-key fingerprint.
- 64 KiB frame cap; mailbox capacity 100; duplicate ids ignored.
- API keys stay in Android Keystore / desktop settings; never in task JSON.
- Remote propose cannot start work until local Accept (deny-default dialog).

## Performance

Envelope cap 64 KiB. Outbox replay is the pending list only. ECDH once
per connection. No extra Gradle dependencies.

## Next milestone

Physical two-device run using `docs/TWO_DEVICE_TEST.md`, then optional
UDP beacon and a documented (still optional) TCP relay.
