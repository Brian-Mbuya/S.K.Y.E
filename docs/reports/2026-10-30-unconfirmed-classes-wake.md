# Skye — 2026-10-30 04:30: unconfirmed classes, "move wake up time"

Written for ChatGPT's review. Brian at 04:29: TODAY showed COSC 451 07:00 with "leave 06:…" though nobody in the class
group confirmed it (he has no fixed timetable; classes are announced the day before), and "move wake up time to 10am"
answered "No reminder says “wake up time”".

## What changed
1. **A class is on only once the group says so.** `ContextEngine` collects the class ids someone confirmed
   (CLASS_CONFIRMED) or a message changed (accepted schedule changes) into `JarvisContext.confirmedClasses`.
   - `Resolve.classes`: a confirmed class is CONFIRMED ("confirmed in the group"); others stay PREDICTED.
   - TODAY's `ScheduleRow`: a PREDICTED class shows "not confirmed yet" and no leave time.
   - `InterventionEngine.forClass(unconfirmed = true)`: a heads-up "COSC 451 at 07:00 — not confirmed" with "If it's on:
     leave by …", level 1, never LEAVE_NOW urgency, "late" or "missed".
2. **Wake moves.** `CaptureViewModel.moveElse`: a move whose words name the wake (wake/alarm/amka) moves Skye's own wake
   reminder that day, or sets "Wake up" at that time; a Clock app alarm before it is named ("still rings — turn it off
   in Clock"), since Android does not let an app change another app's alarm. `RoutinePlanner.wakeAlarms`: a wake set
   through Skye outranks a Clock alarm on the same morning, so the plan follows his word.

## Not done
- The planner's wake time still counts an unconfirmed early class (only the alarm he sets overrides it).
- Not run on the phone from the cloud; built and installed from the Dell.
