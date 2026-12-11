# Two-device test (physical Android + Windows)

This sandbox cannot run this. On real hardware:

1. Install the desktop exe and the Android debug APK from the same build.
2. Each device needs a reachable `host:port`. Same Wi-Fi works; it is **not**
   required. Tailscale IPs, USB tethering, or a port-forward all work. There
   is no CRADEL cloud relay.
3. On desktop: **Devices** tab → **Show PIN & listen**. Note the PIN and
   `LAN-IP:47821`.
4. On phone: **Settings → Devices** → enter `host:port` + PIN → **Join peer**.
5. Phone → PC: type a task on the phone, **Send to peer**. On desktop, Accept.
   The desktop agent runs it through the existing Run/STOP/approval path.
   Evidence must appear on both Devices lists; status COMPLETED.
6. PC → phone: reverse. Phone must have Accessibility enabled or the task
   fails locally (not a silent success).
7. Joint: desktop **Send task to peer** plus a local Run for the other leg,
   or use a joint propose from a debug build. Both legs need evidence.
8. Mid-task: STOP on the assignee; both sides should show CANCELLED, never
   COMPLETED without evidence.
9. Revoke on either side, then reconnect without a new PIN — must fail.
10. Turn the assignee radio off, propose, then back on and reconnect — task
    stays BLOCKED/open until cancel or retry; no double completion.

Never paste API keys into the shared task field.
