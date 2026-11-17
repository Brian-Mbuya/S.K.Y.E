# A daily budget for pushes (2026-11-17)

Branch `mvp-all` (PR #42). From the week review of 11 Nov ("quieter Skye") and the one-Skye plan ("one gate, about
six a day").

## What changed

- `brain/Policy.kt`: `DAY_BUDGET = 6`. `Policy.decide` takes `saidToday`, the number of pushes already made since
  midnight. At six or more, an ordinary (NORMAL) push gets the verdict SUPPRESS with the reason
  "said enough today — N pushes; shown, not pushed". It stays a card on the screen.
- Never counted out: URGENT, HIGH ("get ready", pressing), and nags he asked for. LOW was already a card only.
- `sensors/SensorWorker.kt`: the tick's policy counts today's `InterventionShown` and `JarvisSpoke` events and passes
  the count. Every push counts toward the six, whatever it was about; only ordinary ones are held by it.
- His own reminders and alarms do not go through the policy and are not affected.

## Tests

- `PolicyTest`: "after six pushes in a day an ordinary one is a card only" (5 pushes acts, 6 suppresses, HIGH, URGENT
  and a nag still act at 20).
- Checked by CI only (the policy's types need the Android module to compile).

## Not done

- Not on the phone. The right number (six) is a starting guess from his week review, not measured.
- The budget does not yet rank the day's ordinary pushes, so the first six through win, not the six most useful.
