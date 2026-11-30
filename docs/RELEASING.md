# Preparing a HassBle production release

The production workflow builds and publishes the APK from `main`. It refuses to continue unless all signing secrets are configured and verifies the APK signature before creating the GitHub Release.

## 1. Create the release signing key (one time)

Run this in a trusted environment with JDK 17 or newer:

```powershell
keytool -genkeypair -v -keystore hassble-release.jks -alias hassble-release -keyalg RSA -keysize 4096 -validity 10000
```

Choose and record a strong keystore password and key password. The alias is `hassble-release` if you use the command above.

**Keep the JKS file and passwords private.** Do not commit the keystore, upload it to an issue/PR, or send it in chat. Keep at least one secure offline backup. This key must be reused for every future update of this app.

## 2. Add GitHub Actions repository secrets

In the repository, open **Settings → Secrets and variables → Actions → New repository secret**.

Create these four secrets:

| Secret name | Value |
| --- | --- |
| `KEYSTORE_BASE64` | Base64 encoding of the entire `hassble-release.jks` file |
| `KEYSTORE_PASS` | Keystore password |
| `KEY_ALIAS` | `hassble-release` |
| `KEY_PASS` | Password for the key alias |

To copy the Base64 value to the clipboard in Windows PowerShell, run this from the directory containing the JKS file:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("$PWD\hassble-release.jks")) | Set-Clipboard
```

Paste the clipboard contents as the `KEYSTORE_BASE64` secret. Never paste the Base64 value into a repository file.

## 3. Publish the release

After the secrets are saved:

1. Open **Actions → Production Release → Run workflow**.
2. Select the `main` branch and run it.
3. The workflow reads the version from `app/build.gradle.kts`, builds the release APK, verifies its signature, and creates the matching `v<versionName>` tag and GitHub Release.
4. Download `HassBle-v1.8.11-release.apk` from the GitHub Release. The checksum and signing-certificate verification output are published alongside it.

The workflow intentionally fails if it is run from a branch other than `main`, if a tag/release for that version already exists, or if any signing secret is missing.

## Important

The debug APK and production APK have different signing identities. Uninstall the debug build before installing the production APK, as planned for this clean installation. Once the production APK is installed, keep the same release keystore for all later updates; losing it prevents a normal in-place update signed with the same identity.
