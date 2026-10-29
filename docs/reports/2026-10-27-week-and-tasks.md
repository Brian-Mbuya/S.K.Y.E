# Skye — 2026-10-27 late: WEEK tells the truth, tasks save at once, research status

Written for ChatGPT's review. Responds to ChatGPT's redesign review (sections 13–15) and two reports from Brian.

## Research vs production (section 15)
ChatGPT said the prediction research was not integrated. Checked against the code:
- **In the app since 10-21 (commit 6479511), on by default:** the Bayesian hierarchy and semi-Markov leave hazard
  (`brain/PlaceForecast.kt`), the unusual-day score (`brain/DaySurprise.kt`), nudges that learn with sleep nudges held
  (`brain/NudgeLearning.kt`), and the Dell's nightly scoring of old vs new models (`server/app/learning/trial.py`).
  Replanning runs every tick (~15 min).
- **Not in the app:** the exact day planner (greedy still in use) and the tensor network (shadow only, on the Dell).
  Interference, quantum walks and QAOA lost to classical rivals and stay out.
- **Why it looks absent:** the 10-26 reinstall wiped the phone's move history and the Dell's database, so the models
  have no data ("next place null", trial 0 days scored). They resume as moves accumulate.

## Fixed (section 14's "most important immediate fix" and Brian's reports)
| Problem | Fix | Where |
|---|---|---|
| WEEK said MISSED with no evidence | MISSED only when the phone placed him somewhere other than campus while the class ran; else "NOT CONFIRMED" | `ui/HomeViewModel.kt` weekStatus |
| A personal event under CLASSES | Events from chats get their own EVENTS list on WEEK | `ui/HudDays.kt`, `WeekClass.event` |
| Empty timetable stopped class-message reading | His units stand in for slots, so a dated class message is still read | `brain/ClassChangeIntake.kt` |
| "1 of 5 reminders have no alarm" (false) | The Clock app's wake alarm is not counted as an alarm Skye failed to arm (Fix would have made it ring twice) | `sensors/SelfHealing.kt` |
| Clipped BODY title, weather line, split "Un/do" | Two lines allowed; Undo never wraps | `ui/Hud.kt`, `ui/HudPages.kt`, `launcher/HomePage.kt` |
| "Added a task after waking, nothing happened" | Reproduced: "buy bread tomorrow" waited 12 s on "Thinking…" (20 s on his morning build) for Gemma. Only lines about himself wait for the model now; orders to himself save at once | `capture/CaptureViewModel.kt`, `ai/BarMind.aboutHimself` |

## Proposed, not built (awaiting Brian)
Four stages from section 13: one data model (confirmed / event / pattern / prediction / attendance), five pages
(HOME, LIFE, TASKS, MONEY, BODY), one recommendation per page with reason and calibrated certainty (covering his whole
life, not only class), and transition tests. Proposal: https://claude.ai/artifact/Kj7PDn1m3VnYTciZCeNev9

## Tests
Android unit tests: 955 pass. Driven on the phone: see the follow-up once installed.
