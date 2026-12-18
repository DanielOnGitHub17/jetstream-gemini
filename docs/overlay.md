# The overlay

JetStream's on-screen indicator follows OpenAI Skydive's: a frosted voice bar that opens into a six-lobed
blue flower with a label pill under it. The look and the timings were measured from Skydive's own page
animation and from screen captures of it; the drawing and animation code here is JetStream's own.

## States

`OverlayMachine` (in `app/.../overlay/motion`) reduces what the runtime reports to one `Mode`:

| Mode | When | What shows |
| --- | --- | --- |
| Idle | nothing going on | the voice bar: "Ask JetStream" (or an error or answer) and a microphone |
| Listening | the microphone is open outside a task, or a task waits for a spoken answer | the blue flower; pill "Listening" with a live waveform and a stop button |
| Working | a task is running | the flower, breathing and turning a little; pill "Working" (or the step, with Show text on) and stop |
| Resting | 1.53 s after a task ends, while a task is paused, or after 8 s of listening with no voice | the flower frosted to milky glass, a glint passing over it once |
| Confirming | a delete waits for Allow or Deny | the flower, the question in the pill, **Deny** and **Allow** under it; no stop, and the flower does not open the mic |
| Offer | something heard may have been meant for JetStream | the bar, "Was that for me?" over the words, **No** and **Yes** under it |

Confirming wins over everything, then a paused task, a question, a running task, an offer and listening.
The machine is pure Kotlin and unit tested (`OverlayMachineTest`).

## Motion

All times are milliseconds. Each transition starts every value from where it is now, so one that
interrupts another turns around without a jump (tested: `TimelineTest`).

- **Bar to flower** (Idle or Offer to any flower mode): the outline morphs evenly over 688, shaped by the
  reference's pose tables (the capsule narrows first, then rises into the flower); the petals unfold over
  488 after 200; the colour comes in between; a light sweeps the rim (flare, drift, light angle and fill
  tracks, 167 to 1834 in). The bar's own content does what the reference's listening-in does: the microphone
  blurs to the waveform, the stop button grows in (220 to 0.648, then 275 to 1) as it fades. The pill drops
  in from under the flower at 300 for 320.
- **Flower to bar**: the reference's stepped collapse, 250 in all; the bar overshoots in width and settles
  (0 to 18 to 6 to 0 reference units over 467, from 200); then the waveform and stop leave and the
  microphone comes back (listening-out). The pill leaves in 160.
- **Into Resting**: the blue drains to frost in 450, then a milky glint moves across in 1167. Leaving it
  drains the frost in 450 and replays the light sweep.
- **Label changes** (Listening to Working, as in the reference capture): the old word fades out in 180 and
  the new one in over 240, while the pill's width follows on a spring.
- **Stop button**: grows in and out on the listening curves (opacity smoothstep 0.08 to 0.88, scale 0.46 to 1).
- **Breathing**: while listening, working or confirming the flower's radius drifts within ±2% on an
  11 s loop; the bar does not breathe.
- **Waveform**: four bars, 6.8 wide and 18.3 apart in reference units, 14 tall at rest and up to the
  reference's peaks (36, 52, 46, 30), driven by the recognizer's loudness (`onRmsChanged`) through springs.
  Recognizers that report no loudness (the cloud one, GPT-Live) leave it at rest.
- **Allow/Deny, No/Yes and the plan card** fade and settle in over 300, out over 160.
- **Touch marks**: a dark pointer with a white edge lands on each point (scale 0.88 to 1 over 120) with a
  ring of blue glass spreading under it (450), follows a swipe along a soft blue trail, and fades over
  450. The spot the user is asked to tap breathes in the same glass every 2.2 s.

## Drawing

- Android 13 and later: one AGSL `RuntimeShader` (`GlassShader`) draws the bar and the flower as a single
  signed-depth shape, so the capsule melts into the lobes; colour, milky lip, rim light, frost and wall
  are laid out in the reference's units.
- Android 11 and 12, or if the shader will not compile: `ShapePainter` builds the same look from Canvas paths
  and gradients, cross-fading the capsule into the stretched flower outline. Shadow and the arrow inside
  the flower are drawn the same way on both.
- No window backdrop blur: it is not available on every device and blurs the whole window rectangle, not
  the shape. The glass is nearly opaque frost instead, so the label stays readable over any app (label
  `#6D6E6E` on `#F5F6F7` is 4.7:1; dark theme `#C6C7C8` on `#2B2C2F`).

## Rules it keeps

- **Never in a screenshot.** `hiddenDuring` sets alpha 0 on both window roots (and nothing else ever sets
  their alpha, so no animation can bring them back), stops the indicator's frames, and waits 80 ms before
  the capture. Touch marks are hidden too now.
- **Animations off** in system settings (`ValueAnimator.areAnimatorsEnabled()` false): every value snaps to
  its end, nothing breathes, the spot ring stands still.
- **Battery**: frames run only while something moves. Idle, Resting, hidden for a capture, or with the
  window not visible, no frames are drawn.
- **A large stop.** Skydive's stop is a small circle in the pill. Here the whole pill is the stop target,
  at least 48 dp tall, and volume-down twice still stops.
- **Readable by TalkBack**: the bar or flower reads "Talk to JetStream" with the state as its state
  description; the pill reads "Stop JetStream".

## Tablet test checklist

Build `./gradlew assembleDebug`, install, enable the accessibility service, and go through these on the
Pixel Tablet (and once on an Android 11 or 12 device or emulator for the Canvas path):

1. **Idle bar**: frosted capsule centred at the top, "Ask JetStream", microphone on the right. Drag it
   by the bar; it stays where dropped. Tap it: listening starts.
2. **Bar to flower**: on the tap, the microphone blurs into four bars and the stop circle starts to grow,
   then the bar narrows and rises into the six-lobed blue flower with a dark arrow inside, a warm light
   sweeping round the rim; the "Listening" pill drops in under it. No frame where the shape jumps.
3. **Waveform**: talk; the four bars in the pill follow your voice, the second tallest. Silence: they rest.
4. **Listening to Working**: give a request; "Listening" fades out and "Working" fades in, the pill width
   eases. The flower breathes and turns slightly.
5. **Stop**: tap anywhere on the pill while working; the task stops. Check the target with a thumb.
6. **Resting and back**: when the task ends the flower frosts to milky glass with one glint, then after
   about 1.5 s collapses to the bar with a small width bounce, the waveform and stop give way to the mic.
7. **Interruptions**: tap the bar and press stop within half a second, several times; the flower must turn
   back from wherever it is, never snap. Start a task while the flower is collapsing.
8. **Confirming**: ask for something that deletes (for example removing a Wi-Fi network); the question shows
   in the pill, Deny and Allow fade in under it, the stop is gone, tapping the flower does nothing.
9. **Offer**: with hands-free listening on, say something ambiguous; the flower collapses to the bar with
   "Was that for me?", No and Yes under it.
10. **Captures**: debug builds keep the latest screenshot the model saw. During a task, pull it a few times
    (`adb pull /sdcard/Android/data/dev.jetstream.app/files/last-screenshot.jpg`), including right after the
    flower opens and while touch marks are fading; none may show the indicator, a touch mark or the spot ring.
11. **Animations off**: Settings > Accessibility > Remove animations. Every state change is instant; nothing
    moves on its own.
12. **Dark theme**: the bar and pill turn dark grey with light label, white stop circle with a dark square.
13. **Frame drops**: reset, exercise steps 2 to 7 for a minute, then read the counters for the app's
    process (the overlay windows belong to it):

    ```
    adb shell dumpsys gfxinfo dev.jetstream.app reset
    adb shell dumpsys gfxinfo dev.jetstream.app
    ```

    Note "Janky frames" and the 90th and 99th percentiles. Target: under 5% janky and a 90th percentile under
    the panel's frame time (16 ms at 60 Hz, 8 ms at 120 Hz). `adb shell dumpsys gfxinfo dev.jetstream.app framestats`
    gives per-frame timings if something stands out. Record the numbers in `docs/verification/`.
14. **Idle cost**: leave it on the idle bar and on a resting flower for a minute; `gfxinfo` should count no new
    frames.

## Checking it without a key

Debug builds let `adb` put the overlay in any state, with nothing behind it, so it can be looked at on an emulator:

```
adb shell am broadcast -a dev.jetstream.app.SELF_TEST -n dev.jetstream.app/.debug.SelfTestReceiver --es overlay listening
adb shell am broadcast -a dev.jetstream.app.SELF_TEST -n dev.jetstream.app/.debug.SelfTestReceiver --ef level 7
adb shell am broadcast -a dev.jetstream.app.SELF_TEST -n dev.jetstream.app/.debug.SelfTestReceiver --ez canvas true
```

The states are idle, listening, working, resting, confirming and offer; `level` is the microphone loudness in dB
for the waveform; `canvas true` draws the glass the way Android 11 and 12 do. The results of the last run, with
frame counts and captures, are in `docs/verification/emulator-api36-overlay.log`.
