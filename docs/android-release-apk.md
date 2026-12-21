# Release APK and bundle workflow

`.github/workflows/android-release-apk.yml` (`Build Release APK`) builds the signed release APK and the signed
Android App Bundle (`.aab`) of the `:app` module. It is manual only: nothing runs on a push or a pull request, and
it runs only for `main`.

- The **APK** is for sideloading and GitHub releases.
- The **AAB** is what Google Play requires for a new app. Play does not accept an APK for it.

## One-time setup

1. Have the upload keystore (alias `upload`, the alias fixed in `app/build.gradle.kts`). To create one, see
   [Creating the upload keystore](#creating-the-upload-keystore-termux).
2. Add three secrets, in the GitHub environment `android-release` (recommended) or as repository secrets:

   | Secret | Value |
   |---|---|
   | `RELEASE_KEYSTORE_BASE64` | `base64 -w0 my-upload-key.jks` |
   | `RELEASE_STORE_PASSWORD` | the keystore password |
   | `RELEASE_KEY_PASSWORD` | the password of the `upload` key |

   `keytool` creates a PKCS12 keystore by default, and PKCS12 uses one password for both the store and the key.
   For such a keystore, put the same password in both `RELEASE_STORE_PASSWORD` and `RELEASE_KEY_PASSWORD`.

3. Optional but recommended: in Settings, Environments, `android-release`, add yourself as a required
   reviewer, so every release run waits for approval (the same pattern as `relay-production`).

The workflow never signs with a fallback key. A missing secret, a wrong password or a missing `upload`
alias fails the run before the build starts.

## Running it

Actions, Build Release APK, Run workflow on `main`, type `release`. Tick `publish` to also create a GitHub
pre-release.

| Artifact | Contents | Where it goes |
|---|---|---|
| `app-release` | `gitana-<versionName>-vc<versionCode>-release.apk` and its `.sha256` | sideloading, GitHub release |
| `app-release-bundle` | `gitana-<versionName>-vc<versionCode>-release.aab` and its `.sha256` | Google Play Console only |

- With `publish`, a pre-release `v<versionName>-build.<run number>` is created with the APK files only. The
  bundle is never attached to it, and the `publish-release` job holds no signing secret.
- Workflow artifacts are kept for GitHub's default retention period; download what you need from the run page.

## What the run checks

- The APK's package is `com.inscopexlabs.gitana.gitbridge` and its version code equals the one the run set.
- `apksigner verify` passes for the APK, and its signing certificate's SHA-256 equals the certificate of the
  keystore secret. A debug or throwaway key fails the run.
- The bundle verifies with `jarsigner` and is signed by the same certificate. (An `.aab` is jar-signed, so
  `apksigner` and `aapt2` do not apply to it.)

## Google Play

- Enrol the app in **Play App Signing** (the default for new apps). You upload the `.aab` signed with the upload
  key; Google re-signs what it distributes with its own app signing key. You never give Google the keystore file.
- Play records the upload key's certificate from the first upload. To register it explicitly, export it:
  `keytool -export -rfc -keystore my-upload-key.jks -alias upload -file upload_certificate.pem`.
- Every later upload must be signed with the same upload key. Keep the keystore and both passwords backed up
  outside GitHub; if the key is lost, Google can reset it only through a support request.
- A Play-installed app carries Google's key and a sideloaded APK carries the upload key, so Android will not
  install one over the other. Use one channel per device, or uninstall in between.

## Creating the upload keystore (Termux)

Install Termux from F-Droid or its GitHub releases (the Play Store build is outdated).

```
pkg update && pkg upgrade
pkg install openjdk-17
mkdir -p ~/keys && cd ~/keys
keytool -genkeypair -v -keystore my-upload-key.jks -alias upload \
  -keyalg RSA -keysize 2048 -validity 10000
```

`keytool` asks for a keystore password (twice), then name, organisation, city, state and a two-letter country
code, then `yes` to confirm. If it asks for a key password, press Return to reuse the keystore password. Then:

```
keytool -list -v -keystore my-upload-key.jks -alias upload     # check: alias upload, validity to 2054 or later
base64 -w0 my-upload-key.jks > my-upload-key.jks.b64.txt       # the value of RELEASE_KEYSTORE_BASE64
```

Back up `my-upload-key.jks` and both passwords outside GitHub before anything else. Never commit the keystore
and never paste it or the passwords into a chat or an issue.

## Versions and updates

The version code is minutes since 2025-01-01 UTC, the same rule as the debug build, so each release installs
over the previous one as long as the same upload key signs it. The version name is the one in
`app/build.gradle.kts` (`0.1.0`); change it there for a new version. A release build cannot be installed over a
debug build, because the two are signed with different keys.

## Not covered

The workflow does not run the unit tests; `Build Debug APK` does that on every pull request, so release from a
commit where it is green. Release lint is Gradle's `lintVitalRelease`, which runs as part of `assembleRelease`
and `bundleRelease`. It does not upload to Google Play; the `.aab` is uploaded by hand in the Play Console.
