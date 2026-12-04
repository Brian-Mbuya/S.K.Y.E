# Three buzzes, one meaning each (2026-11-17)

Brian, 2026-11-17: yes to resetting the notification vibration settings so Skye can buzz in three patterns.

## What changed

- `brain/Buzz.kt` (pure): `GO` (three long pulses: leave now), `HEADS_UP` (two short taps, the old pattern: something
  to know), `DONE` (one soft tap: she did something for him). `Buzz.of(intervention, now)`: GO from 10 minutes before
  the leave time until the thing starts; DONE for a rhythm change she already made (`TYPE_ADJUST`); else HEADS_UP.
- `notifications/NotificationChannels.kt`: three new channels `skye_go`, `skye_heads_up`, `skye_done`. The old
  "Skye says" channel (`jarvis_v2`) is retired. `JARVIS` now points at `skye_heads_up`, so films, nudges and the
  morning brief buzz as a heads-up. His old per-channel settings on "Skye says" do not carry over (agreed).
- `notifications/InterventionNotifier.kt`: in class still goes to the silent class channel (the wrist buzzes);
  a leave-now goes to GO even when it is HIGH; other HIGH/URGENT keep the urgent channel; then DONE; else HEADS_UP.

## Tests

- `BuzzTest`: leave window, before and after it; done vs heads-up; the three patterns differ.
- CI only.

## Not done

- Not on the phone. The phone has been off the tailnet since 16 Nov evening, so no build reaches it until Tailscale
  is on again.
- The watch's buzz is unchanged: only FIND_WATCH is a proven watch command, so the three patterns are the phone's.
