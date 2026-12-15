# CRADEL 0.1.0 — try builds

Desktop GUI + Android debug APK from branch `arena/c81ef63b-phone-agent` (binaries from commit `917d53c`).

## Downloads

| File | What |
|---|---|
| **CRADEL-desktop-0.1.0.exe** | Windows per-user installer (jpackage, Temurin 17 bundled) |
| **CRADEL-android-debug-0.1.0.apk** | Android debug APK |

## Windows

1. Download `CRADEL-desktop-0.1.0.exe` and run it (per-user, no admin).
2. **This installer is not code-signed.** Windows SmartScreen will likely show *Windows protected your PC* / Unknown publisher. That is expected. Use *More info → Run anyway* only if you trust this build.
3. Launch **CRADEL** from the Start menu, or run with no arguments / `--gui`.
4. CLI still works: `CRADEL --task "…" --endpoint "…" --model "…"`.
5. Uninstall: Settings → Apps → CRADEL.

## Android

1. Download the `.apk`.
2. Allow *Install unknown apps* for your browser/files app.
3. This is a **debug** APK (not Play-signed). Installing over an older debug build may require uninstalling first.

## Not included

- No iOS IPA in this release.
- No production code signing.
- Not published as a Play / Microsoft Store app.

Source: https://github.com/Panelv4/CRADEL/tree/arena/c81ef63b-phone-agent
