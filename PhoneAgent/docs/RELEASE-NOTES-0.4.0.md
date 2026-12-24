# CRADEL 0.4.0

Android debug APK and Windows desktop installer, built from the same source revision.

## Before you install on Android

This is a debug build signed with a temporary CI key, so it **will not install over an
older CRADEL APK**. Uninstall the old app first. That removes its settings and saved API
keys, so keep your key handy, then grant permissions again.

## What's new

- **New home screen:** minimal dark design with quick-action chips, a model pill, and a
  footer that shows any missing permission or API key. The User / Jent persona switch is
  now in Settings.
- **Miniature hands:** small animated hands show real taps, typing and scrolls on the
  screen CRADEL is controlling.
- **Orb voice in place:** tapping the floating orb listens without opening the app.
- **Fewer wasted steps:** plain "open <app>" needs no model call, repeated identical taps
  are stopped, and CRADEL's own orb and banner are no longer tap targets in other apps.
- **Rate limits:** HTTP 429 errors name the limit that was hit. You can choose an optional
  fallback provider (Settings → Providers → 429 fallback; off by default).
- **Faster and smaller prompts:** quicker screen reading and trimmed YouTube screens.
- **Fixes:** false login/security prompts, WhatsApp handoff completion, message parsing,
  contacts permission wording.

## Desktop

Keeps the 0.3.1 desktop app: the Control Studio design, the floating status mark (off by
default), wake-word listening **off by default**, and API keys held in memory only.

## Approval prompts changed

Opening apps, setting alarms and pre-filling a WhatsApp message no longer ask first.
The optional **Auto-approve mode** (off by default) also runs requested actions such as
sending an SMS, deleting or installing without asking. Money, login and security actions
still prompt.

## Limitations

- The APK is a sideloaded debug build, not a Play Store release.
- The Windows installer is unsigned and may trigger SmartScreen.
- After an action, a provider failure stops the run for you to inspect; recovery after
  process death is not automatic.
- No iOS build is included.
