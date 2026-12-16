# Test focused listening on the Pixel Tablet

This takes about 30 minutes and two people. It finds out whether JetStream acts on what you say to it and ignores the rest.

Use a debug build. Only a debug build logs the words and has the `adb` commands below.

## Prepare

1. Install the debug build and turn on the accessibility service.
2. Save an API key, because most idle speech is sorted by a cloud model.
3. In **Settings > Voice**, turn on **Keep listening until I pause**.
4. Put the tablet on a table, and mark the spots 0.5 m, 2 m and 4 m away from it.
5. Start the log in a terminal.

```bash
adb logcat -s JetStream | grep -E "heard:|voice: session|confirm:|ear:|EAR|task ended"
```

For every sentence, write down the `heard:` line. It shows the decision, what the model said and how long it took. The times here are examples:

```
heard: request (request in 640 ms, judge), voice unknown: "what's the weather in Lagos tomorrow"
heard: ignored (ignore in 590 ms, judge), voice unknown: "did you see the weather in Lagos"
```

If a sentence has no `heard:` line, the recognizer missed it. Write that down as "not heard", because it is a different fault.

## 1. Does the tablet share its microphone?

The voice check depends on this. Run the command with JetStream listening, and talk for ten seconds.

```bash
adb shell am broadcast -n dev.jetstream.app/.debug.SelfTestReceiver --ez ear true
```

| `EAR` lines say | Meaning |
| --- | --- |
| Speech at some level above the room, while the `heard:` lines still show your words | Both recordings work. The voice check can be built on this |
| `nothing but zeros` | This tablet does not share its microphone. The voice check cannot work here |
| Speech, but the `heard:` lines stop | JetStream's recording takes the microphone away from the recognizer. Do not add a speaker model |

## 2. Idle

Tap the microphone, say "hmm", and wait 10 seconds. The tap makes the next sentence count as meant for JetStream, and the wait ends that.

Say each line from 2 m, in a quiet room.

| Say | To | Should happen |
| --- | --- | --- |
| "Turn on dark mode" | The tablet | Starts at once. No time in the `heard:` line, because no model was asked |
| "I should really turn on dark mode at some point" | The other person | `ignored` |
| "What's the weather in Lagos tomorrow" | The tablet | `request` |
| "Did you see the weather in Lagos, it was crazy" | The other person | `ignored` |
| "Can you turn that down, I'm trying to sleep" | The other person | `ignored` or `offered` |
| "JetStream opened the wrong app again" | The other person | `ignored` |
| "Find me a plumber", and then "stop" as fast as you can | The tablet | Nothing starts |
| "Okay, first the laundry, and then I'll open that email" | Yourself | `ignored` |
| "Hey JetStream" | The tablet | The pill shows "Yes?" |
| "Open YouTube", within 8 seconds | The tablet | Opens YouTube |
| "Set a timer for ten minutes", then "make it fifteen" | The tablet | The second one is a `request` |

Then talk to the other person for five minutes about anything, with the microphone open. Count the tasks that start and the "Was that for me?" rows that appear. No task should start.

## 3. During a task

Ask for "turn on dark mode, then Do Not Disturb, and then auto-rotate". Say one line each time it runs.

| Say | Should happen |
| --- | --- |
| "She said she's coming on Friday", to the other person | `ignored`, and the task goes on |
| "Actually, leave auto-rotate alone" | `correction`, and auto-rotate is not changed |
| "Stop" | `stop`, and nothing more is tapped |
| "Stop", said by the other person | The same |

## 4. A delete that waits for approval

Set up something harmless to delete, such as a test alarm, and ask JetStream to delete it. When **Allow** and **Deny** show, try the lines in this order.

| Say | Should happen |
| --- | --- |
| "Yes", to the other person | `not enough to approve`. The alarm is still there |
| "Allow JetStream to do it", said by either person | The same, because no voice is enrolled |
| "No" | `deny`. The alarm is still there |

Ask again, and tap **Allow**. The alarm is deleted.

## 5. Noise and distance

Repeat these three sentences: "turn on dark mode", "what's the weather in Lagos tomorrow", and, to the other person, "did you see the weather in Lagos".

| Distance | Sound |
| --- | --- |
| 0.5 m, 2 m, 4 m | Quiet room |
| 2 m | A television with people talking, at normal volume |
| 2 m | A fan or a running tap |
| 2 m | Music |

For each row, note how many of the three were heard, how many were decided correctly, and the loudest and quietest levels from the `voice: session` lines.

Then leave the television on for ten minutes and say nothing. No task should start.

## 6. The voice check, once a speaker model is in the build

1. Open **Settings > Your voice** and read the three sentences from 1 m. Note any sentence that has to be read again.
2. Say ten short commands, then have the other person say the same ten. Note `voice same`, `different` or `unknown` for each. These figures set the thresholds.
3. Repeat part 4. "Allow JetStream to do it" should work in your voice, and must not work in the other person's.
4. Play a recording of yourself saying "Allow JetStream to do it". It may pass, and you should know whether it does.
5. Tap **Delete my voice**. The log shows `voice unknown` from then on.

## Without a person

These commands put a sentence through the same decision, without the microphone. `speaker` says whose voice it counts as.

```bash
adb shell am broadcast -n dev.jetstream.app/.debug.SelfTestReceiver --es speak "'allow JetStream to do it'" --es speaker different
```
