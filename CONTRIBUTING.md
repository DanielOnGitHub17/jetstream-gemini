# Contributing to JetStream

Thanks for looking. JetStream is small on purpose, and most of the interesting logic lives in a plain Kotlin module you can work on without a phone.

## Layout

| Module | What it is | How to test it |
| --- | --- | --- |
| `agent-core` | Pure Kotlin/JVM: tools, gestures, coordinate scaling, safety gate, agent loop, Claude client. No Android imports. | `./gradlew :agent-core:test` |
| `app` | Android: accessibility service, overlay, voice, Compose UI. Implements `DeviceController` from the core. | `./gradlew :app:assembleDebug`, then the self-test below |

If a change can live in `agent-core`, put it there. It is the part that has tests.

## Setup

- JDK 17 or newer (the JDK bundled with Android Studio works).
- Android SDK with platform `android-37.0`. Point `local.properties` at it: `sdk.dir=/path/to/Android/Sdk`.

```
./gradlew test            # unit tests, no device needed
./gradlew assembleDebug   # app/build/outputs/apk/debug/app-debug.apk
```

## Checking device control without an API key

Debug builds include a scripted self-test. It drives the same agent loop, tool executor and accessibility service as a real task, with the model replaced by a fixed script (open Settings, screenshot, swipe, pinch, back, home).

```
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell settings put secure enabled_accessibility_services dev.jetstream.app/dev.jetstream.app.service.JetStreamAccessibilityService
adb shell settings put secure accessibility_enabled 1
adb logcat -c
adb shell am broadcast -n dev.jetstream.app/.debug.SelfTestReceiver -a dev.jetstream.app.SELF_TEST
adb logcat -s JetStream
```

Look for `SELFTEST RESULT PASS`. Run it on an emulator or a spare device: it opens Settings and performs touches there.

More debug hooks on the same receiver:

- `--ez custom true` runs your own list of tool calls from `selftest-script.json` in the app's external files directory (`/sdcard/Android/data/dev.jetstream.app/files/`). The file is a JSON array such as `[{"name": "tap", "input": {"x": 500, "y": 72}}]`; coordinates are in screenshot pixels.
- `--es say "open settings"` sends a request to the selected engine, as if you had typed it. With the Claude engine it needs a saved API key.
- `--es forget "open settings"` drops the learned shortcut for that request. `--ez shortcuts false` next to `--es say` switches learned shortcuts off first.
- `--ez demo true` runs the plan demo (`PlanDemoSession` in `agent-core`), whichever engine is selected. Add `--es scenario search` for the search demo (`DemoModelSession`), or `--ez voice false` to leave out the plan demo's own simulated interruption.
- `--es speak "don't change that one"` plays a sentence through the speech path while a task is running, as if the microphone had heard it: speech began, a partial result, then the final text. `--ei speak_ms 3000` sets how long the "speaking" lasts. This is how to exercise holding, cancel-and-resend, skipping and the stop, wait and go on words on an emulator, which has no microphone.
- `--ez dump true` logs the element list the agent would be given for the current screen.
- `--ez import_key true` saves an API key from `api-key.txt` in the same directory as `selftest-script.json`, deletes the file and selects the Claude engine, so a key never has to be typed on an emulator or passed on a command line. The key is not logged. For local testing, the repository ignores `.env`; see `.env.example`.

Debug builds also keep the most recent screenshot the model was sent at `last-screenshot.jpg` in that directory, which is the quickest way to see what the model sees.

## Pull requests

- Keep them focused. One behaviour change per PR is easiest to review.
- Add or update tests in `agent-core` for anything that touches the loop, tools, gestures, scaling or safety.
- Say in the PR what you ran and on what (emulator, device model, Android version). "Compiles" and "ran on a Pixel 8" are different claims; please keep them apart.
- Never commit API keys, keystores or `local.properties`.

## Safety changes

Changes to `SystemPrompt`, `SafetyPolicy`, `ToolExecutor` or the confirmation flow get extra scrutiny. Loosening a guard needs a reason in the PR description and a test showing what is still refused.

## Reporting security problems

Please do not open a public issue for something that lets screen content steer the agent, leaks the API key, or bypasses a guard. Use GitHub's private vulnerability reporting on this repository instead.
