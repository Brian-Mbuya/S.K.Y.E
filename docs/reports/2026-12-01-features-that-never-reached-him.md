# Features that never reached him, and money round 2 (2026-12-01)

Brian: "where is the good health practices, financial healthy practices, better task tips, movie recommendation during
free time, recreational activities in an area during free time … so much stuff in this code that is not being used".
Each traced from source to screen on `claude/skye-final-design`:

| Feature | Before | Now |
| --- | --- | --- |
| Films in free time | `FilmBook.today` had no caller since the old HUD went; a slot reached him only as a notice at its minute | Today's slot and its best pick join the free-time offers (HOME card, TASKS offer); take = a ring, answers learned (`FilmBook.offerToday`, `answerOffer`) |
| Things to do nearby | Never existed: OpenStreetMap was only used to name where he stood | `places/Outings`: parks, pools, sports, cinema, arts, sights, cafés within 3 km of home, fetched weekly; offered in a 2 h+ free stretch by day, dry, money not low; a turned-down place rests 14 days |
| Health tips | `Coach` makes up to 4 (sleep, gym, steps, meals); Body showed the first | Body shows each, tap for the next |
| Money tips | `MoneyInsight` makes up to 6; Money showed the first | Money shows up to 4, with the bills Skye learned |
| Task tips | None (the old "carried over" line was dropped on 13 Nov as a nag) | `TaskTips`: work due within 72 h matched to a free stretch that fits it, or a pile of 5+ to-dos |
| Steps | The watch's Health Connect total was never read into the day (watch 17,000, Skye 10,000 from the phone) | The day's watch total is the higher of the Bluetooth count and Health Connect's |

Waste removed: HOME computed 14 values no screen shows (telemetry, readings, predictions, week ahead, Jarvis line, read
line, news, three money lines, messages, heard, costs, ring), including a Dell call (`importantMessages`) on every load.

## Money

- "KSh 6,500 came in — save some?" on HOME once per arrival (`saveAsk`, `MoneySavings`): 20 % (the 50/30/20 rule) or
  10 % or not this time; the answer is held back from that period's safe-to-spend, Undo clears it.
- `RecurringBills`: any payee paid on 4+ days in 90 with steady gaps and amounts is a bill (KPLC: every 7 days, about
  KSh 150; the snack shop is not). Bills due before the period ends are held back from safe-to-spend and listed under
  Coming up.

## Tests

`RecurringBillsTest` (3) on his real KPLC dates. Full suite: 1,280 run, only `MigrationTest`'s 3 fail (release variant
has no schema files; unchanged).
