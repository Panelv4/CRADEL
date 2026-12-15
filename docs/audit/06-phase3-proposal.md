# Phase 3 proposal — run-state persistence & resume (G5 / G6 / R5)

**Status: approved for immediate build** (user: "Start phase 3. Auto approved for this turn.
Just start build." — 2026-12-03). Standing rules apply unchanged: R7 small reversible
interface-guarded changes, R3 no policy/validation/test weakening, R4 = code + test + pasted
CI output per task, R5 honest labels, coverage gate ≥ 80 % never lowered.

## Why (from `00-audit.md`)

| Ref | Gap | Evidence |
|---|---|---|
| **R5** | Interruption: no persistence; task state lost if the service dies — only audit JSONL survives | [VERIFIED absent] |
| **G5** | State machine §6: `RunStatus` exists (12 values incl. `INTERRUPTED`) but nothing ever *enters* INTERRUPTED via persistence, and there is no RESUME transition | [VERIFIED] |
| **G6** | Task/state persistence: absent (JSONL audit only) | [VERIFIED] |

Today `AgentService` is `START_STICKY`: if the process dies mid-run the service restarts with a
null intent, `startRun` sees a blank task, shows "Idle", and the task text/step/status are gone.

## Design decisions (recorded before code)

- **D19 — storage: SharedPreferences JSON, not Room.** One active run record; Room would add
  schema/KSP surface for a single row (R7). The audit's "no Room" names the *absence of any
  persistence*, not a Room mandate. Fail-safe: malformed record → treated as absent.
- **D20 — resume = re-issue the persisted task, not a mid-step snapshot.** Loop state
  (screenshots, model context) is not serializable mid-flight; RESUME restarts the task from
  step 0 with the same text and increments `resumeCount`. The audit trail keeps byte-for-byte
  model output per run (R11); no fake continuation is claimed (R5).
- **D21 — stale detection:** a record whose status is in the active set
  (`RUNNING/AWAITING_MODEL/ACTING/PAUSED/RECOVERING`) but which is loaded when no loop is live
  is transitioned to `INTERRUPTED` (the enum value that exists for exactly this: "cancelled
  without a user STOP"). Terminal records are never resurrected.
- **D22 — resume eligibility:** only `INTERRUPTED` records are resumable; `DONE/FAILED/…` stay
  terminal. Resume is a user affordance (notification action + explicit intent), never automatic
  (a dead run must not restart actions by itself — safety).

## Tasks (independently mergeable, CI per task)

| # | Task | Acceptance |
|---|---|---|
| **P3-1** | `data/RunStateStore.kt`: `PersistedRun` + codec + `RunTransitions` pure logic (active-set, `interruptIfActive`, `canResume`, safe status parse) | `RunStateStoreTest`: round-trip, malformed→null, interrupt matrix over all 12 statuses, resume only from INTERRUPTED, unknown status name → null |
| **P3-2** | `AgentService` wiring: save on run start, update on status/step change (equality-guarded), persist terminal, stale-load → INTERRUPTED + "interrupted — resume" notification action (`ACTION_RESUME` re-issues persisted task) | service compiles; resume path reuses `startRun(task)`; STOP persists `STOPPED`; no write per recomposition frame |
| **P3-3** | Surface + state-machine coverage: resume count visible in run notification/overlay text; exhaustive transition tests (every status × interrupt/resume decision) | new transition tests green; existing RunStatus taxonomy tests untouched |
| **P3-4** | Audit retention (Phase-0 open item): prune `audit/*.jsonl` older than N days / over total-size cap on startup, pure helper + JVM test on temp dir | retention helper tested; delete-all/export behavior unchanged |

Estimates: P3-1 4 h, P3-2 8 h, P3-3 4 h, P3-4 4 h (20 h total).

## Out of scope (honest edges)

- True mid-step continuation (D20) — would need serializable loop snapshots; separate decision.
- Room/DB migration (D19) — revisit only if run history (not just the active run) is requested.
- Automatic resume on boot (D22 keeps resume user-driven for safety).
