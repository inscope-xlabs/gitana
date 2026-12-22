# R8 / ProGuard rules for the release build

Release builds of `:app` run R8 (shrink, optimize, obfuscate) and shrink resources. The rules live in
`app/proguard-rules.pro`. They started as a small skeleton and are meant to grow one rule at a time,
each with a reason, as releases show what needs them.

## What is set up

- `app/build.gradle.kts`: `isMinifyEnabled` and `isShrinkResources` follow the environment variable
  `GITANA_MINIFY` (default `true`). Set it to `false` to build without R8.
- `app/proguard-rules.pro`: sectioned skeleton (stack traces, attributes, kotlinx.serialization, Room,
  Ktor, OkHttp, own code, JGit placeholder).
- `.github/workflows/android-r8-check.yml` ("R8 Check"): runs `:app:minifyReleaseWithR8` on pull
  requests that touch build files or rules, and on demand. It uploads the R8 output as `r8-output`.
- `.github/workflows/android-release-apk.yml` ("Build Release APK"): has a `minify` input (default on)
  and uploads `app-release-mapping` (`mapping.txt`, `configuration.txt`). The `.aab` also carries the
  mapping, so Google Play can de-obfuscate crashes and ANRs by itself.

## Two kinds of failure

1. **R8 fails at build time** (`Missing class ...`). Open `missing_rules.txt` in the `r8-output`
   artifact. R8 writes the rules it suggests there. Add the one you need, usually a `-dontwarn` for an
   optional library, to the matching section.
2. **The build passes and the app misbehaves** (crash, a feature silently does nothing). R8 cannot
   catch this. Typical causes: reflection, serialization, or a library that looks classes up by name.
   Find the class in the stack trace, de-obfuscate it (below), and add a `-keep` rule for it.

## Reading the outputs

| File | What it tells you |
| --- | --- |
| `mapping.txt` | Original name to obfuscated name. Use it to read stack traces. |
| `missing_rules.txt` | Rules R8 suggests when it hits a missing class. |
| `configuration.txt` | The full merged rule set, including rules shipped by libraries. |
| `usage.txt` | Everything R8 removed. Look here if something you expect is gone. |

De-obfuscate a stack trace with `retrace` from the Android command-line tools:

```
retrace mapping.txt stacktrace.txt
```

Keep the `mapping.txt` that belongs to each released build. The `app-release-mapping` artifact is the
copy from the workflow run; the `.aab` holds the one Google Play uses.

## Adding a rule

1. Reproduce the problem, or read it from `missing_rules.txt` or a de-obfuscated stack trace.
2. Add one rule, in the section for the library involved, with a comment saying why.
3. Keep rules narrow. Prefer `-keep class com.example.Thing` over `-keep class com.example.**`.
4. Run the **R8 Check** workflow, then a release build, then the smoke test below.
5. If the problem is unclear, build once with `minify` unticked in "Build Release APK". If the problem
   goes away, R8 is the cause; if not, it is the app.

## Smoke test of a minified build

R8 passing does not prove the app works. Before uploading a build to Play, install the signed APK on
a real device and go through:

- [ ] App starts and the Workspace screen opens.
- [ ] Start bridge, then Stop bridge (the foreground service and its notification).
- [ ] Save a GitHub token and read repository data with it.
- [ ] Create a session and approve and reject a request.
- [ ] Open Build Branch, create a draft, discard it.
- [ ] Open the audit history; clear it.
- [ ] With a relay URL set: connect through the relay. Without: confirm the app works.
- [ ] Rotate the screen and background the app with the bridge running, then return to it.

If a step fails, get the stack trace (`adb logcat`), de-obfuscate it, and add a rule.

## Known cosmetic effect

Error messages that print `javaClass.simpleName` show obfuscated class names (for example `a.b`). This
is not a bug. If one becomes user-visible and matters, replace it with an explicit string.

## JGit

`:gitclient` (JGit) is not a dependency of `:app`. If it is added, expect new rules and add them in
the JGit section of `app/proguard-rules.pro`.
