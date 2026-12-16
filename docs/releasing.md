# Releasing

## What the release build is

`./gradlew assembleRelease` produces `app/build/outputs/apk/release/app-release.apk`: minified and resource-shrunk with R8, about 42 MB against about 93 MB for the debug build.

Most of what remains is the Anthropic SDK and Jackson, which [`app/proguard-rules.pro`](../app/proguard-rules.pro) keeps whole because they find classes and properties by reflection. Trimming those rules is possible but every mistake shows up only at run time, as a failed request, so test against the real API before narrowing them.

## Signing: read this before publishing anything

The `release` build type is signed with the **Android debug key**. That is deliberate, so the APK installs for testing without any secret in the repository, and it has consequences:

- The debug key is not secret and differs per machine. The key on a CI runner is generated fresh on every run.
- Android refuses to update an app with an APK signed by a different key, so two builds from different machines, or two CI releases, cannot update each other. Uninstall first.
- Do not publish a debug-signed build to an app store or hand it to people as a real release.

Before a real release, create a signing key, keep it out of the repository (`*.jks`, `*.keystore` and `keystore.properties` are already git-ignored), add a `signingConfigs` entry that reads it from a local properties file or CI secrets, and point the `release` build type at it.

## Cutting a GitHub Release

Pushing a tag that starts with `v` runs [`.github/workflows/release.yml`](../.github/workflows/release.yml): unit tests, `assembleRelease`, then a GitHub Release for the tag with `jetstream-<tag>.apk` attached.

```
git tag v0.1.0
git push origin v0.1.0
```

`versionName` and `versionCode` live in [`app/build.gradle.kts`](../app/build.gradle.kts); bump them before tagging. The workflow does not derive them from the tag.

## Checking a release build by hand

The debug-only adb hooks are not in a release build, so use the app:

1. Settings, Diagnostics, **Run device self-test**, then `adb logcat -s JetStream` and look for `SELFTEST RESULT PASS`.
2. Run the scripted demo from the home screen.
3. Save an API key and send a request. With a made-up key the transcript should say Anthropic rejected it, which proves the SDK's request building and response parsing survived minification.
