# HassBle private APK

This project uses a dedicated `private` Android build type for personal installation.

- It inherits the release build configuration.
- Android manifest `debuggable` is explicitly `false`.
- It uses Gradle's built-in `debug` signing configuration automatically.
- It does not require a permanent JKS keystore or any GitHub Actions signing secrets.
- It is not published as a GitHub Release; GitHub Actions stores the APK as a downloadable artifact for 30 days.

## Build from GitHub

1. Open **Actions → Private APK → Run workflow**.
2. Select the branch to build (normally `main`).
3. Start the workflow.
4. When it succeeds, open that workflow run, download the `HassBle-private-apk` artifact, and extract the APK.

The workflow runs unit tests and lint, builds the private variant, verifies that the APK is signed, and checks that its manifest reports `debuggable=false`.

## Signing and reinstall behavior

Gradle automatically creates/uses its debug keystore on the build machine. GitHub-hosted runners are temporary, so separate workflow runs may use different debug signing certificates. For this private workflow, uninstall the previous HassBle installation before installing an APK from a different run. Uninstalling removes the app's local data, so export or save any settings you need first.

For repeatable in-place updates without uninstalling, a persistent signing key would be needed. That is deliberately not required for this private-use setup.
