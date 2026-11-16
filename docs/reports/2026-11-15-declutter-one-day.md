# Declutter: one day, one list, progress you can see (2026-11-15)

Brian, 2026-11-15: "remove those to do checklist stuff, just put them in one section so that is
just one optimized day … truly important showed in the home screen as need you … body and money
data don't do a thing and the recommendations are hidden on their pages … in tasks section, just
put something that shows progress."

What changed, all on the phone's UI, branch `mvp-ui` (cut from `integration-2026-11-12`):

1. **TODAY is one list.** The stack of checklist cards under TASKS is gone. Every task is one
   compact row — tick box, words, kind tag, where-tag, and "2/5 steps" when it has a checklist.
   The checklist itself, Add a step, Tomorrow and Skip all live in the sheet a tap opens
   (`EditSheet`), as before. Nothing was removed from what he can do, only from what he must scroll.
   (`HudDays.kt`: the TaskCard branch in `HudToday` replaced with `TodoRow` for every row; the
   workout's live card on the schedule is untouched.)

2. **A deadline takes the ring.** When nothing timed is ahead but something is due today, the HOME
   circle says DUE TODAY with the thing and its clock, instead of "Nothing planned". Deterministic,
   in `HomeViewModel.render` after `hero()`; the old filter that kept 23:59 deadlines off the ring
   still holds while real commitments are ahead.

3. **Body and money reach HOME.** The quiet SKYE line now carries, after the coach's own tips, the
   top two recommendations from the BODY and MONEY tabs by score ("title — why"). They were only on
   their tabs' Comms Line before, which he never opened. No new section, no push: one line, the
   sheet on tap. (`HomePage.kt` `CoachLine`.)

4. **TASKS shows progress.** Under the TODAY/WEEK switch: "THROUGH THE DAY · X done · Y left" and a
   bar. Done = tasks ticked since midnight (the event log's `TaskCompleted` rows, now in
   `HomeUiState.doneToday`) plus everything timed already past; left = what still stands. The bar
   turns teal when the day is cleared. All in code, no model.

Not driven on the phone yet — CI is the compile gate; the phone install happens when the Dell is
reachable and the other mvp-* branches are merged here.
