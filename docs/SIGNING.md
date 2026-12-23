# Signing keys

Android installs an update only when it has the same key as the installed app. Two keys are used:

- **Test key**: signs every APK from the *Build APK* workflow.
- **Release key**: signs the APK and AAB for `v*` tags.

## Create both keys (Windows, one command)

1. Install Git for Windows and GitHub CLI, then run `gh auth login`.
2. Open PowerShell in the project folder and run:

   ```powershell
   powershell -ExecutionPolicy Bypass -File scripts/create-keys.ps1
   ```

3. Back up the `OpenDashCam-keys` folder from your user folder to a private place. Never commit or share it.

The script adds four repository secrets: `TEST_KEYSTORE_BASE64`, `TEST_KEYSTORE_PASSWORD`, `RELEASE_KEYSTORE_BASE64` and
`RELEASE_KEYSTORE_PASSWORD`. See them (names only) in GitHub under Settings > Secrets and variables > Actions.

Before the test key exists, builds still work but use a temporary key. Uninstall that APK once after adding the key.

## Release

```powershell
git tag v0.1.0
git push origin v0.1.0
```
