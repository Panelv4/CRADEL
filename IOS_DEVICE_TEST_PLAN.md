# CRADEL iOS — Physical-Device Validation Plan (Checkpoint 5)

**Status: PREPARED — Phase C is UNVERIFIED.** No physical device, UDID, or
provisioning profile has ever been available in this project's lifecycle; no device
evidence exists and none is claimed. This plan is the ready-to-run procedure.

**Target configuration:** iPhone (USB-tethered for first install, then standalone),
iOS ≥ 17.0 (deployment target 13.0; simulator CI runs iOS 18). Requires Xcode 16+ on
a Mac with a development team for signing.

---

## C0. Requirements

| Item | Detail |
|---|---|
| Device | iPhone with a passcode, Face/Touch ID working, notifications allowed |
| Xcode | 16+ (iOS 18 SDK), Apple development certificate (personal team is enough) |
| Network | Two networks for the interruption tests: normal Wi-Fi + a second SSID/hotspot; a controllable OpenAI-compatible server (localhost via USB/LAN, e.g. `ollama serve` / llama.cpp at `http://<mac-ip>:8080/v1`) |
| App build | `cd ios && xcodegen` → `xcodebuild -project CRADELApp.xcodeproj -scheme CRADELApp -destination 'platform=iOS,name=<device>' build` |
| Accounts | **No real accounts, no real payments, no irreversible actions.** Use only (a) a local model endpoint, (b) a disposable public webpage under your own control, (c) iOS Settings toggles — never banking, shopping, or credential-entry flows. The password-floor test uses a **local HTML page** containing a fake password field, not a real login. |
| Evidence | Screenshots + Console.app filtered to `process == "CRADELApp"` + Settings→Export audit JSONL, one file per test ID (e.g. `C-4-notifications.png`, `C-4.audit.jsonl`) |

## C1. Installation and first launch

1. Build & install (above). **Expected:** app appears on the home screen; first launch
   shows the welcome notice on Chat; no crash/hang (compare with simulator smoke).
2. Check Settings → *Storage health* shows last session; no permissions requested yet
   beyond what first-run asks.
   **Known:** the CI smoke only proves an *unlocked simulator* launch — first
   *device* launch is unproven territory (keychain, notification register path).

## C2. Notifications

1. Settings → CRADEL → Notifications → **Allow**. **Expected:** no crash at the
   `requestAuthorization` prompt; denial path also safe (prompt shows once).
2. Foreground run → approval sheet appears (notifications do **not** display while
   foreground — OBS-1; sheet is the intended channel).
3. Background the app mid-approval → the approval **notification** must appear with
   the 4 actions (Approve / Approve once / Deny / STOP, category
   `CRADEL_APPROVAL_<id>`).
   **Expected:** banner on lock screen + Notification Center; actions listed.
4. Tap each action variant in separate runs (see C4/C5/C6 for outcomes).

## C3. Background behavior and relaunch recovery

1. Start a task run → home-button/swipe away during generation.
   **Expected:** notification approval still arrives (time-sensitive interruption
   level) — this is the Apple-pushes-while-backgrounded mechanism; generation itself
   is network-bound so it continues while suspended (iOS suspends CPU, not sockets).
2. Force-quit (swipe up + kill) mid-run → relaunch.
   **Expected:** Chat shows "Session restored" + run row `INTERRUPTED` +
   "Nothing was replayed"; no auto-execution on open.
3. Overnight check: leave app backgrounded 8 h → relaunch → no notification storm,
   no orphaned prompts (120 s deadline already expired → prompt dead, recorded
   `approval_result_expired` in audit).
4. Verify no `0x8badf00d` watchdog in Console during any of the above.

## C4. Approvals (foreground + background)

1. Task tapping a financial/auth/securitySettings-labeled element with Confirmations
   **on** → sheet appears; **Approve** → audit carries `approved` with
   `observationId`+`action`; **Deny** → `NOT APPROVED` step, no execution.
2. With Confirmations **off** (current build): benign/sensitive taps allowed;
   **note DEF-1** — auth/financial/securitySettings taps are currently allowed in
   this mode on iOS (see `IOS_CONTRACT_RECONCILIATION.md`); record the observed
   behavior as evidence for the remediation decision, do not "fix" it on device.
3. Expired approval: background the app, wait 121 s, tap Approve on the stale
   notification → **Expected:** ignored (stale UUID) + no execution; app-side prompt
   already recorded `approval_result_expired` (deny).
4. Password floor: local page with `<input type="password">` → attempt task typing
   into it with Confirmations off → **Expected:** `BLOCKED by policy:
   auth.password-field`, nothing typed.

## C5. STOP

1. STOP while idle → instant (≤100 ms UX), row `stoppedByUser`.
2. STOP during a long generation (point the endpoint at a slow local model or
   `/dev/null`-style stall) → **Expected:** request cancelled, outcome
   `stoppedByUser` **not** `unreachable`, audit `stopped` at the cancel site,
   latency visibly < 1 s (audit `lastLatencyMs` ≈ time-to-STOP).
3. STOP from the notification while backgrounded → run stops; late Approve on the
   same prompt is ignored.

## C6. Network interruption

1. Wi-Fi → airplane mode mid-request → **Expected:** retries 0/500/2000 ms then
   honest chat message (not a silent hang), status `unreachable`.
2. Server killed mid-request → same taxonomy; no `TIMED_OUT` misclassification.
3. Wi-Fi → cellular (or SSID swap) mid-run → run fails cleanly; next run works.
4. ATS check: point endpoint at plain-`http` LAN IP → refused before any bytes
   (no cleartext outside the loopback exception).

## C7. Timing / performance (real hardware)

1. STOP latency during generation (C5.2): record `lastLatencyMs` — acceptance
   < 1 s typical, < 2 s worst.
2. Cold launch → Chat usable < 2 s; audit export of a 500-event log < 1 s.
3. Keychain/session restore after device reboot (not just app relaunch): reboot
   phone → open app → session restored from Keychain-backed secrets.

## C8. Known limitations to record (do not attempt to work around)

| Limitation | Impact |
|---|---|
| No cross-app control on iOS | Tasks are in-app WebView only; the *automation* part of the product concept is not deliverable on iOS (App Store + platform constraint) |
| Background execution limits | Long generation depends on socket keep-alive while suspended; force-quit kills generation (recoverable-as-INTERRUPTED by design) |
| No accessibility service | Cannot see native UI outside the WKWebView |
| DEF-1 (confirm-off) | Current build allows grounded auth/financial/securitySettings taps with Confirmations off — record, don't patch on device |
| Notifications while foreground | No `willPresent` (OBS-1): sheet instead of banner — by design, verify it feels correct |
| Local-only loopback | Default endpoint 127.0.0.1 only reachable from the device itself (on-device model) or via localhost tunneling — LAN use needs local-only OFF + HTTPS |

## Sign-off template (fill during Phase C)

| Test ID | Date | iOS version | Device | Result | Evidence file |
|---|---|---|---|---|---|
| C1 | — | — | — | NOT RUN | — |
| C2 | — | — | — | NOT RUN | — |
| C3 | — | — | — | NOT RUN | — |
| C4 | — | — | — | NOT RUN | — |
| C5 | — | — | — | NOT RUN | — |
| C6 | — | — | — | NOT RUN | — |
| C7 | — | — | — | NOT RUN | — |
