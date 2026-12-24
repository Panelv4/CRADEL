# CRADEL 0.3.1

This release contains the Android debug APK and the Windows desktop installer,
built and tested from the same source revision.

## What's new

- The desktop app has a redesigned Control Studio, a new angular gateway mark,
  clearer navigation, and an optional floating status mark that is off by default.
- Desktop wake-word listening is off by default. Non-secret desktop settings are
  stored locally; API keys remain in memory and must be re-entered after restart.
- The shared agent preserves provider retry headers and can retry certain
  temporary provider and network failures before any action is dispatched.

## Important limitations

- Persistent agent recovery is **not complete**. After an action, a provider
  failure stops the run for inspection; recovery after process death is not
  automatic. Inspect the current state before starting again.
- The Android APK is a sideloaded **debug build**, not a Play Store release.
  Accessibility and other permissions require the user's approval.
- The Windows installer is **unsigned** and may trigger SmartScreen. Desktop
  capabilities depend on the selected UI Automation or browser surface and do
  not provide complete Android feature parity.
- No iOS build is included in this release.
