# One card per CAT; the list stops above the SKYE line (12 Nov 2026) 🧹

Written for ChatGPT's review. Branch `integration-2026-11-12`, after build 626. From Brian's screenshots of
TODAY's TO DO list, an hour after 626 went on: "tasks for Tuesday that are still here and the design is lacking".

## What his screenshots showed

1. **"COSC 434 — CAT/test Sunday" three times**: two cards "due tomorrow" and one "due Sun · in 3 days".
2. **A task card cut in half** by the SKYE Comms Line, its second line showing through the line.
3. **Two meetings long past** still on TO DO ("See M. · Wed 16:00", "See R. · Tue 16:00").
4. **Vague tasks** from chats ("Assist with the project").

## Causes (read from the phone's dump and the code)

1. The phone holds **three assessments** for that one CAT: two dated 13 Nov (kind `CAT`) and one dated 15 Nov
   (kind `cat`), all with the same title. `CourseworkDue.attach` refuses the same date twice for the same task, but
   a *new* date for the same work is added beside the old one, and a local row and the Dell's copy of it can both
   stand. `CourseworkBook.open` then made a row for each.
2. A scrolling page ran the full height of the screen and the Comms Line was drawn over its bottom 44 dp. The room
   left for the line was a spacer at the *end* of the list, so only the last card cleared it; any card in the
   middle of a scroll passed under the line.

## What changed

- `CourseworkBook.oneEach` (new): the same unit and the same title is one piece of work. A date filed twice is
  kept once; of two different dates the **nearest still ahead** is shown, so he prepares for the sooner. Used by
  `CourseworkBook.open` (TO DO, HOME's coursework line, the brief) and by `Headlines.deadlines` (TODAY, WEEK, and
  therefore the collision check). **Nothing is deleted**: all three rows remain on the phone and on the Dell.
- `ui/HomeScreen.kt` `LauncherPage`: a scrolling page now ends above the Comms Line (bottom padding of the line's
  height, the fade just above it). BODY, which never scrolls, keeps its spacer.

## Tests

- `CourseworkTest`: two new. His three filings give one row due Fri 13 Nov; once Friday has passed, the Sunday
  filing is the one that stands.
- Local, JVM in UTC: assemble, full unit suite, device-test compile: ✅ BUILD SUCCESSFUL.
- CI and the device check: see the end.

## Honest limits

- **Friday or Sunday?** The code cannot know which filing is true. It shows the nearer one. Brian has been asked.
  If the answer is Sunday, the Friday rows should be removed at the source.
- The **reminders** made for each filing still exist (Thu 19:00, Fri 08:00, Sat 19:00, Sun 08:00 twice). This
  change does not touch reminders. One reminder set per deadline is milestone 2.
- With the CAT counted as Friday, the collision card about "a full Saturday before the CAT" no longer applies and
  will stop showing; the "no time between DevFest and the night out" card remains.
- Past meetings and vague task names are **not fixed here**. The two past meetings have since left the phone. A
  chat meeting lapsing a day after its time, and better task names, are still to do.
- The layout fix was made from his screenshot and the code. It needs his eyes on the phone.

## Results

- CI run 43231838266 at b57c469: ✅ server and android green.
- Release **0.2.local.628** (code 1507074) built from b57c469 and signed with the existing key.
- **Not installed yet:** the phone was off USB when the build finished. The phone still runs 626. The device check
  (one CAT card, no card under the line) is owed.
