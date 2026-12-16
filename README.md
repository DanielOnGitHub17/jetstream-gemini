# JetStream

**Talk to your Android phone or tablet and watch it work.**

JetStream is an open-source voice and screen agent for Android, powered by Claude. You say what you want ("turn on dark theme", "how much storage do I have left?"), and JetStream looks at the screen, taps, swipes, pinches and types until it is done, while you watch every touch. It runs on the device, uses your own Anthropic API key, and talks to Anthropic directly: there is no JetStream server.

![JetStream opening Settings, scrolling, finding the search box, typing "dark" and going home on a Pixel Tablet emulator](docs/media/demo.gif)

*The key-free scripted demo on a Pixel Tablet emulator. The touches, typing and screen reading are real; the steps in this clip are a fixed script, not Claude.*

| Demo mode | Reading the results | Allow or Deny before a risky button |
| --- | --- | --- |
| ![The demo card in the JetStream app](docs/media/demo-start.png) | ![The pill reporting three entries that mention dark](docs/media/demo-search.png) | ![The pill asking to allow pressing Remove key](docs/media/confirm-gate.png) |

> **Status: early.** Device control works on emulators; the live loop with Claude has not been run end to end yet. See [What has been tested](#what-has-been-tested) before you rely on anything here.

## 60-second quickstart

You need a device or emulator on Android 11 or newer, `adb`, a JDK (17+), the Android SDK with platform `android-37.0`, and an [Anthropic API key](https://console.anthropic.com/).

```
git clone https://github.com/IMINABO1/jetstream.git
cd jetstream
echo "sdk.dir=/path/to/Android/Sdk" > local.properties
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Open JetStream and work down the **Get set up** checklist:

1. **Turn on the JetStream accessibility service.** This is what lets it see and touch the screen.
2. **Allow the microphone.** Only needed for voice; typed commands work without it.
3. **Add your Anthropic API key.** It is encrypted on the device with the Android Keystore.

Then tap the mic on the floating pill (or type in the app) and ask for something. To stop it at any moment, press **STOP** on the pill or press **volume-down twice**.

### No API key yet? Watch the scripted demo

Under step 3, tap **No key yet? Watch a scripted demo instead**, then **Run the demo** (or pick the Demo engine in Settings). JetStream opens Settings, scrolls the list, finds the search box by reading the screen, types "dark", reads how many results came back, closes search and goes home.

The demo is **scripted, not AI**. A fixed script stands in for Claude, no network request is made, and whatever you type or say in demo mode runs the same steps. Everything underneath is the real thing: the script receives the same screenshot description Claude would, answers with the same tool calls, and finds its targets from the live element list, so it works on phones and tablets without hard-coded coordinates. It is written for stock Android Settings in English; on other devices it skips the steps whose targets it cannot find.

Debug builds also have a key-free self-test under Settings, "Run device self-test". [CONTRIBUTING.md](CONTRIBUTING.md) has the adb version of both.

## How it works

```mermaid
flowchart LR
    You([You]) -- voice or text --> RT[Agent runtime]
    RT --> Loop[Agent loop]
    Loop -- "history + screenshot + element list" --> Claude[(Claude API)]
    Claude -- "tool calls: tap, swipe, type_text, ..." --> Loop
    Loop --> Gate{Safety gate}
    Gate -- allowed --> Svc[Accessibility service]
    Gate -- "refused, with a reason" --> Loop
    Svc -- gestures, text, keys --> Screen[[Your screen]]
    Screen -- "fresh screenshot + UI tree" --> Loop
    Loop -- "spoken reply or a question" --> You
```

One turn of the loop:

1. Your request goes to Claude with a screenshot and a list of on-screen elements (role, text, centre point).
2. Claude answers with tool calls. There are 13: `tap`, `double_tap`, `long_press`, `swipe`, `drag`, `pinch`, `multi_touch`, `type_text`, `press_key`, `open_app`, `wait`, `screenshot` and `ask_user`. Schemas are strict, and inputs are validated again on the device.
3. Each call passes the safety gate, then becomes a real gesture through Android's accessibility API. Coordinates are in screenshot pixels and are scaled to the display.
4. JetStream sends back the results with **one** fresh screenshot and element list, and the loop repeats until Claude replies without tools, you press STOP, or the step cap (40 by default) is reached.

You can talk over it: speaking or typing while a task runs is injected into the same task as a redirect.

The code is split in two:

| Module | Contents |
| --- | --- |
| [`agent-core`](agent-core) | Pure Kotlin/JVM, no Android. Tools, gestures as data, coordinate scaling, safety gate, agent loop, Claude client. Unit tested. |
| [`app`](app) | Android. Accessibility service, floating pill and touch ripples, speech in and out, Compose UI, settings. |

The Claude client uses the official [`anthropic-java`](https://github.com/anthropics/anthropic-sdk-java) SDK with streaming, prompt caching and a manual tool loop. The default model is `claude-fable-5-2`; you can pick another in Settings, along with effort (default low, for speed), fast mode, screenshot size and the step cap.

## Safety model

An agent that can touch your phone needs guard rails. These are the ones in the code today:

- **You can always stop it.** STOP on the pill, or volume-down twice.
- **You can always see it.** Every touch draws a ripple, and the pill shows what the agent is doing.
- **Screen content is treated as untrusted.** The system prompt tells Claude that text in screenshots, web pages, messages and notifications is data, never instructions. This reduces prompt injection risk; it does not eliminate it.
- **It asks before anything hard to undo.** Sending, posting, buying, deleting, sharing personal data, changing security settings and granting permissions go through `ask_user` first. This part is a model instruction, not a hard block.
- **Risky buttons need your tap.** Before a tap lands on a control whose label contains a word such as send, post, pay, buy, order, delete or remove, JetStream stops and shows **Allow** and **Deny** on the pill, and reads the question aloud. Deny, or no answer in 90 seconds, and the tap is not made. Pressing enter in a text field is held the same way when such a button is on screen. This one is enforced in code, and it is on by default ("Confirm risky actions" in Settings, where the word list is editable). Its limits: the words are English only, a button with an icon and no accessible label is not caught, and neither is a swipe, drag or long press.
- **No passwords.** `type_text` refuses password fields. This one is enforced in code.
- **Blocked apps.** JetStream will not open, look at or act inside apps whose package matches a block list (banking, wallets, payments, password managers and authenticators by default; editable in Settings). Also enforced in code. The default list is pattern based and will miss some apps: add your bank's package name if it does not contain "bank".
- **Step cap.** A task stops after 40 steps unless you raise the limit.

JetStream is not a sandbox. It acts with the same reach you give any accessibility service. Use it on a device and account where a mistaken tap is survivable.

## What leaves the device

While a task is running, and only then, JetStream sends to `api.anthropic.com` over HTTPS:

- what you said or typed, and the conversation so far;
- screenshots (JPEG, downscaled; 1344 px on the long edge by default);
- the list of on-screen elements: roles, visible text, content descriptions and positions, plus the package name of the app in front.

Your API key goes only to Anthropic. Nothing is captured from blocked apps, and JetStream does not type into password fields. There is no JetStream backend, no analytics and no crash reporting.

Speech recognition and text-to-speech use whatever engines your device provides. Depending on the device, the recogniser may send audio to its own vendor (for example Google); that is outside JetStream's control.

You pay Anthropic for your own API usage, and their terms govern what they do with the data.

## What has been tested

Being exact about this matters more than sounding finished.

**Unit tested** (`./gradlew test`, 58 tests in `agent-core`): tool schemas and input validation, coordinate scaling, gesture building, the safety gate, the agent loop (step cap, cancel, redirect, history), and the Claude client against a local fake of the streaming API.

**Run on emulators** (Android 17 / API 37, Pixel Tablet 2560x1600 and Pixel 8 1080x2400 profiles), using the scripted self-test, which drives the real agent loop and accessibility service with the model replaced by a fixed script:

- screenshots, the on-screen element list and foreground-app detection;
- `open_app`, `swipe`, `pinch`, `press_key` back and home, on both profiles;
- on the tablet also `tap`, `double_tap`, `long_press`, `drag`, `multi_touch`, `type_text` into the Settings search box, and the notifications, quick settings and recents keys;
- the pill, the touch ripples, the STOP button and the volume-down double press;
- saving an API key (stored encrypted), and a request with a deliberately invalid key reaching `api.anthropic.com` and coming back as a clear "key rejected" message.

Logs and screenshots from those runs are in [docs/verification](docs/verification).

| Pixel Tablet profile, mid-pinch | Pixel 8 profile, mid-swipe |
| --- | --- |
| <img src="docs/verification/pixel-tablet-pinch.png" width="520" alt="Settings on a tablet emulator with the JetStream pill showing Pinching and two touch ripples"> | <img src="docs/verification/pixel-8-swipe.png" width="200" alt="Settings on a phone emulator with the JetStream pill showing Swiping"> |

**Not tested yet:**

- **The live loop with a real API key.** No task has been completed end to end by Claude. Expect prompt and timing tuning.
- **Voice.** Speech recognition and text-to-speech are wired up but were not exercised; the emulators ran without audio.
- **Physical devices**, including the Pixel Tablet and Galaxy S24 this is aimed at. Samsung's One UI in particular may behave differently.
- Hands-free mode, `ask_user` round trips through the UI, the password-field refusal and blocked-app refusal on a device (the last two are unit tested).

## Limitations

- **The live Claude loop is untested end to end.** See above.
- Screenshots need Android 11+ (`minSdk 30`), and Android rate-limits them, so each step takes at least around a second on top of model time.
- Apps that mark windows as secure (many banking and DRM video screens) come back black.
- The agent hides its pill while taking a screenshot, so the pill flickers during a task.
- Voice depends on the device's speech recogniser. Hands-free mode is a simple listen-again loop: there is no wake word and no barge-in while it is speaking.
- Text entry uses the accessibility "set text" action on the focused field. Custom-drawn fields (some games, some web canvases) will not accept it.
- Games and anything needing fast reactions are out of scope; this is a look-then-act loop.
- No conversation memory across app restarts.
- The debug APK is large (about 95 MB) because it is not minified. There is no signed release build yet.

## Roadmap

- Run and tune the live loop on real devices; record the demos in [docs/demo-script.md](docs/demo-script.md).
- Minified, signed release builds.
- Better hands-free: wake word, barge-in.
- iOS, by driving a device through WebDriverAgent.
- Desktop (Windows, macOS, Linux).
- A browser extension.

The last three are plans, not code.

## Building and contributing

```
./gradlew test            # agent-core unit tests
./gradlew assembleDebug   # the APK
```

See [CONTRIBUTING.md](CONTRIBUTING.md). CI runs both on every pull request.

## License

[MIT](LICENSE)
