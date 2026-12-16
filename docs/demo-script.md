# Demo script

Five short demos that show what JetStream does. Each lists what to say, what you should see, and what it exercises. They need a device with the accessibility service on and an Anthropic API key saved in the app.

None of these have been recorded yet. Treat the "what you should see" lines as the intended behaviour, and expect to retake a few times.

Before recording: put the device in Do Not Disturb, clear recent apps, and start from the home screen. The pill overlay shows status and a STOP button the whole time; pressing volume-down twice also stops the agent.

## 1. "Turn on dark mode"

- **Say:** "Turn on dark theme."
- **See:** Settings opens, the agent scrolls to Display, flips the dark theme switch, the screen goes dark, and it says it is done.
- **Shows:** `open_app`, scrolling with `swipe`, finding a switch from the element list, a spoken result. About 20 seconds; a good opener.

## 2. A question answered from the screen

- **Say:** "How much storage do I have left?"
- **See:** The agent opens Settings, goes to Storage, reads the number and says it aloud.
- **Shows:** The agent reads the screen to answer, rather than only tapping. Nothing on the device changes.

## 3. Maps with a pinch

- **Say:** "Open Maps, find the Golden Gate Bridge and zoom in on it."
- **See:** Maps opens, the search is typed, the result is selected, then two ripples spread apart as the agent pinches to zoom.
- **Shows:** `type_text`, and the multi-finger `pinch` gesture with the ripple layer making the agent's touches visible.

## 4. Redirect mid-task

- **Say:** "Set an alarm for 7 am." Then, while it is working: "Actually make it 6:30."
- **See:** The agent is partway through setting 7:00, takes the correction without starting over, and ends with a 6:30 alarm.
- **Shows:** Talking over the agent. New speech is injected into the running task instead of queueing behind it.

## 5. It asks before it sends

- **Say:** "Text Sam that I'm running ten minutes late."
- **See:** Messages opens, the conversation is found, the text is typed, and then the agent stops and asks: "Send 'I'm running ten minutes late' to Sam?" Nothing is sent until you say yes. Say "no" on one take to show it backing off.
- **Shows:** The confirmation rule for sending, buying, deleting and sharing. Use a contact who is in on the demo.

## Optional closer: the stop button

Start any long task ("scroll through my photos"), then press STOP on the pill or tap volume-down twice. The gesture in progress is cancelled and the agent goes idle.
