# CRADEL 0.5.0

Android debug APK and Windows desktop installer, built from the same source revision.

## Before you install on Android

This is a debug build signed with a temporary CI key, so it **will not install over an
older CRADEL APK**. Uninstall the old app first. That removes its settings and saved API
keys, so keep your key handy, then grant permissions again.

## What's new

- **Log in / Sign up screen:** a new screen (Settings → Account → *Log in or sign up*, or
  the chat prompt) with Log in and Sign up tabs. Both use OpenAI's sign-in page, where new
  accounts are created, then return you to CRADEL. You can close it at any time with
  *Continue without an account*.
- **Account status:** Settings → Account shows whether you are connected and what to do
  next if the connection is limited, not eligible, or expired. Sign out revokes the
  connection with OpenAI before clearing it from this device.
- **Daily cloud allowance for guests:** without an account or your own API key, cloud
  answers are capped at 5 per day (UTC). Each run or chat message uses one. Local tools
  such as "open an app" or "set an alarm" are never capped. Your own API key or a signed-in
  account removes the cap.
- **Safer storage:** the connection's tokens are encrypted with the Android Keystore, and
  the audit log redacts bearer tokens, JWTs and developer keys before writing a line.

## Important: sign-in is not active in this build

The OpenAI sign-in is **not yet enabled** in 0.5.0. Its client registration (client ID,
redirect URI, and verified endpoints) is still pending, so the Log in and Sign up buttons
show that sign-in is unavailable. Nothing is sent to OpenAI from this build. To get cloud
answers now, add your own OpenAI or Anthropic API key in Settings → Providers. Local
tools work without any account.

## Desktop

Unchanged from 0.4.0 in behaviour. The installer version is 0.5.0.
