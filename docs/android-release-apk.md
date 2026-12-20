# Release APK workflow

`.github/workflows/android-release-apk.yml` (`Build Release APK`) builds the signed release APK of the
`:app` module. It is manual only: nothing runs on a push or a pull request, and it runs only for `main`.

## One-time setup

1. Have the upload keystore (alias `upload`, the alias fixed in `app/build.gradle.kts`).
2. Add three secrets, in the GitHub environment `android-release` (recommended) or as repository secrets:

   | Secret | Value |
   |---|---|
   | `RELEASE_KEYSTORE_BASE64` | `base64 -w0 my-upload-key.jks` |
   | `RELEASE_STORE_PASSWORD` | the keystore password |
   | `RELEASE_KEY_PASSWORD` | the password of the `upload` key |

3. Optional but recommended: in Settings, Environments, `android-release`, add yourself as a required
   reviewer, so every release run waits for approval (the same pattern as `relay-production`).

The workflow never signs with a fallback key. A missing secret, a wrong password or a missing `upload`
alias fails the run before the build starts.

## Running it

Actions, Build Release APK, Run workflow on `main`, type `release`. Tick `publish` to also create a GitHub
pre-release.

- The APK and its `.sha256` file are always kept as the workflow artifact `app-release`.
- With `publish`, a pre-release `v<versionName>-build.<run number>` is created with the same two files. The
  `publish-release` job holds no signing secret.
- The file name is `gitana-<versionName>-vc<versionCode>-release.apk`.

## What the run checks

- The package is `com.inscopexlabs.gitana.gitbridge` and the version code equals the one the run set.
- `apksigner verify` passes, and the signing certificate's SHA-256 equals the certificate of the keystore
  secret. A debug or throwaway key fails the run.

## Versions and updates

The version code is minutes since 2025-01-01 UTC, the same rule as the debug build, so each release installs
over the previous one as long as the same upload key signs it. The version name is the one in
`app/build.gradle.kts` (`0.1.0`); change it there for a new version. A release build cannot be installed over a
debug build, because the two are signed with different keys.

## Not covered

The workflow does not run the unit tests; `Build Debug APK` does that on every pull request, so release from a
commit where it is green. Release lint is Gradle's `lintVitalRelease`, which runs as part of `assembleRelease`.
