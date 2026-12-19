# Releasing

## What the release build is

`./gradlew assembleRelease` produces `app/build/outputs/apk/release/app-release.apk`: minified and resource-shrunk with R8, about 42 MB against about 93 MB for the debug build.

Most of what remains is the Anthropic SDK and Jackson, which [`app/proguard-rules.pro`](../app/proguard-rules.pro) keeps whole because they find classes and properties by reflection. Trimming those rules is possible but every mistake shows up only at run time, as a failed request, so test against the real API before narrowing them.

## Signing

A published release is signed with the project's release key. The keystore and its passwords never go in the repository (`*.jks`, `*.keystore` and `keystore.properties` are git-ignored). To sign, put a `keystore.properties` in the repository root:

```
storeFile=C:/path/outside/the/repo/jetstream-release.jks
storePassword=...
keyAlias=jetstream
keyPassword=...
```

With that file present, `assembleRelease` signs with the release key. Without it the release build falls back to the Android debug key, which is fine for testing but must not be published: the debug key differs per machine, and Android refuses to update an app with an APK signed by a different key. Every published release must use the same release key, or users have to uninstall to update. Losing the keystore means future releases cannot update existing installs, so keep a backup.

## Cutting a GitHub Release

1. Bump `versionCode` and `versionName` in [`app/build.gradle.kts`](../app/build.gradle.kts) and merge that to `main`.
2. From a clean checkout of `main` with `keystore.properties` in place, run `./gradlew test assembleRelease`.
3. Check `app/build/outputs/apk/release/app-release.apk` is signed with the release key (`apksigner verify --print-certs`) and contains no API key.
4. `gh release create v<version> jetstream-v<version>.apk --target main` with install notes.

API keys are entered by each user in the app's settings; no key is built into the APK. The debug-only adb hooks (including the key import) live in `app/src/debug` and are not in a release build.

The **Test build** workflow builds a debug-signed APK on demand from the Actions tab, for testing only.

## Checking a release build by hand

The debug-only adb hooks are not in a release build, so use the app:

1. Settings, Diagnostics, **Run device self-test**, then `adb logcat -s JetStream` and look for `SELFTEST RESULT PASS`.
2. Run the scripted demo from the home screen.
3. Save an API key and send a request. With a made-up key the transcript should say Anthropic rejected it, which proves the SDK's request building and response parsing survived minification.
