# Quieter gym, no flip-flops (2026-11-12)

Written for ChatGPT's review. First fixes from `2026-11-11-week-review.md` (branch `week-review-2026-11-11`).
Branch `fixes-2026-11-12`, off `home-body-onescreen` (phone build 609). Not built into an APK, not installed.

## What changed and why

1. **An unstarted gym is HIGH, not URGENT** (`brain/Interventions.kt`, `forRoutine`). `Policy` lets URGENT skip the
   "never lands" rule, so the 06:00 gym block was pushed nine times on Thu 5 Nov after Skye had already written
   "0 of 44 gym alerts landed". URGENT is for things like a class in 20 minutes. At HIGH the unstarted gym still
   goes past "occupied", but once its kind never lands it is shown, not pushed.
2. **At the gym, no nag and no MISSED** (same function). New status `AT_GYM` (urgency NONE) while the place reads
   GYM, from the lead time on. On Tue 10 Nov "gym due" was shown at 18:00 and 18:13 while he had been there since
   17:53. `GymConfirm` still decides whether the day counts as a gym day (a walk past must not), so this only quiets
   the card.
3. **Gym under way stays under way** (`brain/ContextEngine.kt`). If today's `routine:gym:<date>` was logged STARTED,
   it stays started. On 10 Nov the block went MISSED, STARTED, MISSED, STARTED, MISSED, STARTED, MISSED between
   18:17 and 19:04 as his pulse rose and fell between sets.
4. **In class once is in class** (`brain/ContextEngine.kt`, class responses). A class logged IN_CLASS in the last
   36 h counts as "arrived" for `ScheduleEngine.resolve`, unless he said he skipped it. On 10 Nov COSC 434 read
   IN_CLASS at 19:04 and MISSED at 19:24 when he walked to the hostel. On 6 Nov COSC 472 went MISSED, IN_CLASS,
   MISSED. This follows his spec rule "past time alone never missed".

## Tests

`./gradlew testDebugUnitTest` for RoutineInterventionTest (10, two new: at the gym; HIGH not URGENT),
GymConfirmTest (8), PolicyTest (11) and ScheduleEngineTest (7): all green on the Dell. The full suite and CI were
not run from here. Points 3 and 4 have no unit test: they read Room inside `ContextEngine`. Prove them on the
phone with the gym and a class.

## Not done yet (waiting on Brian)

- One clock per activity: tonight's bedtime is worked back from tomorrow's wake (his 30 Sep rule), and that wake
  can come from an unconfirmed timetable class. That's how "Bedtime was 21:45" got said at 01:43. The fix depends
  on which bedtime rule he wants.
- Tasks vs to-do and "everything is a checklist": waiting for him to say which screen he means.
