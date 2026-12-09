# Signing and publishing a CRADEL release

The release workflow is `.github/workflows/release.yml`. It runs only for a pushed `v*` tag, runs JVM unit tests, builds the Android `release` variant, verifies the APK signature with Android `apksigner`, calculates a SHA-256 checksum, and creates a GitHub Release containing the APK and checksum.

## One-time signing setup (repository owner)

Use a long-lived upload key that the project owner controls. Back up the keystore and its credentials securely; losing or replacing the key changes the signing identity and can prevent upgrades over existing installs. **Never commit the keystore, put it in the repository, or paste its contents/passwords into an issue, chat, or source file.**

1. Generate the keystore on a trusted machine using `keytool` (choose a protected location and a strong password):

   ```bash
   keytool -genkeypair -v -keystore cradel-release.jks -alias cradel \
     -keyalg RSA -keysize 3072 -validity 10000
   ```

   Record the alias, keystore password, and key password in the owner's password manager. Keep a separately protected backup.
2. Encode the keystore as one base64 line locally. For example, on macOS/Linux:

   ```bash
   base64 < cradel-release.jks | tr -d '\n' > cradel-release.jks.base64
   ```

3. In the GitHub repository's **Settings → Secrets and variables → Actions**, add these repository secrets:
   - `CRADEL_KEYSTORE_BASE64` — contents of the base64 file
   - `CRADEL_KEYSTORE_PASSWORD` — keystore password
   - `CRADEL_KEY_ALIAS` — `cradel` (or the alias selected above)
   - `CRADEL_KEY_PASSWORD` — private-key password
4. Delete the temporary base64 text file securely when it is no longer needed; retain the encrypted keystore backup and password-manager record. The workflow decodes the secret into the runner's temporary directory, restricts its permissions, and does not add the key to the checkout or artifact.
5. Create and push a version tag only after reviewing the tagged source, for example `git tag v0.1.0 && git push origin v0.1.0`. The tag push triggers the signed build and publication. Check the Actions run and release page; the workflow must report a successful signature verification before claiming a release is available.

The Gradle release signing configuration reads only the `CRADEL_*` environment variables supplied by this workflow. If those variables are missing or incomplete, the release workflow stops before building. Local builds do not need signing secrets. The signing workflow has been added, but **this repository currently has no verified signed release until valid owner-controlled signing secrets are configured and a tag run completes successfully**.
