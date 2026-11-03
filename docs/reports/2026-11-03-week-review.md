# Skye — the week of 27 Oct to 3 Nov 2026, measured

Written for ChatGPT's review and for Brian. Sources: the phone over USB on 2026-11-03 (`dumpsys dropbox`, `logcat -b crash`,
the context dump `dumpsys activity service …WatchLinkService`, which holds 24 hours of detail and 14 days of nights), and
the Dell's Postgres (read-only queries: `tasks`, `phone_readings`, `context_events`, `day_digests`). Phone build 558 all
week. Where a number could not be measured it says so.

## Top five problems

1. **Junk tasks from messages: 6 of 7 message-made tasks were junk.** Dell `tasks` for the week: 18 tasks, 7 made from
   messages. On 3 Nov at 03:36 the phone's model made six at once from one evening's chats: "Paste number and end it —
   Wilis", "Paste juu siko kejani uwashie huyo dem — Wilis", "Let +254 know when — +254 743 125012", "Download Tupunguze
   now — Justice<3", "Check and send it — Eric", and one real one, "Edit video for publicity — +254 743 125012" (which also
   carries a phone number in its name). On 31 Oct, "Review where you download pirated software — Davis". Separately, the
   "Jose turn off pls" event (30 Oct, 16:30, "leave 16:17") came from the rules, not the model (see the 11-03 report).
   Typed tasks had bar misreads too: "put in the calendar to get a on May 2027", "anything about Nvidia" (a question),
   "going to the library right now" next to "Go to the library".
2. **No class came from the group; every class was the fixed timetable.** The phone's dump shows class alarms (`class_start`)
   every weekday from the Dell's weekly slots, and today's plan built round COSC 472 at 07:00, which nobody announced. No
   `ClassConfirmed` in the 24 hours seen. Gym and revision were planned around those guesses (Fri 30 Oct: gym at 10:15
   "after COSC 451", moved to 13:15; he was at the gym 12:26–14:13 by the Dell's digest).
3. **Sleep: 0 of 5 measured nights started before midnight; mean bedtime about 02:40, mean 6 h.** Nights (wake date, from
   the phone): 28 Oct 02:41–09:15 (6 h 22), 29 Oct 01:59–09:30 (7 h 22), 30 Oct not read, 31 Oct 02:37–07:03 (4 h 24),
   1 Nov 02:26–10:02 (7 h 24), 2 Nov 03:47–08:31 (4 h 31); 3 Nov still up at 05:00. His stored bedtime target had become
   02:30 (Skye's own "match the plan to your nights" proposal), and the card called 01:59 "As usual". The watch logged
   only 65–154 minutes a night (it is not worn to bed), so every night is the phone's estimate.
4. **Two crashes, one cause.** `data_app_crash` on Sun 1 Nov 22:57 and Mon 2 Nov 23:32, both `NullPointerException:
   Mutex.tryLock` in `HomeViewModel.readAndRender` from the constructor (init order). No ANRs, no native crashes.
5. **The Dell heard the phone in only 3–14 hours a day.** `context_events` per day (EAT): Tue 27: 1,524 events in 14
   distinct hours; Wed 28: 1,684 / 12; Thu 29: 1,809 / 9; Fri 30: 1,707 / 11; Sat 31: 1,654 / 11; **Sun 1: 160 / 5**;
   Mon 2: 2,533 / 10. The P4's brief failed on 3 Nov ("the Dell didn't answer: UnknownHostException"); HOME showed
   "Tailscale is off" on 30 Oct. So the P4's morning brief and its teacher pass ran on partial days.

## The rest, by area

- **Message reading (learning).** Phone readings sent to the P4 this week: 447; the P4 re-read 429 of them and agreed on
  the kind for 193 (45%). Most disagreement is harmless (phone "noise", P4 "fyi": 131). On tasks: the phone said task 12
  times, the P4 agreed 4 times; the P4 said task 14 times. His own labels on the phone: 12 (11 "wrong", 1 right), 435
  readings waiting for his answer: the label loop is barely used.
- **Places and the gym.** By the P4's digests: gym Thu 29 (13:17–14:39), Fri 30 (12:26–14:13), Mon 2 (14:55–16:19): 3
  sessions on a five-day plan; library Tue 27 (13:21–16:37); Hillside Thu 29 (17:06–20:59).
- **Money.** Week budget KSh 1,000; spent KSh 1,355 by Mon (135%); 34 small buys; balance KSh 1,511 on Mon 20:53.
- **The P4's daily digests.** 8 days written, all by qwen3 4B, all with **no proposals**; the summaries repeat the same
  "home for 3 hours 59 minutes" blocks, so they inform little.
- **Alarms.** The one alarm trail kept in the dump (COSC 435 online class, 10:50) armed, fired on time, rang, was snoozed
  and dismissed. Whether the gym heads-up rang during a class on 30 Oct cannot be read back (the phone keeps 24 hours of
  decisions); the plan at the time had the gym on a timetable-free slot that the real class took.
- **Offers taken / declined, plans followed / skipped:** not measured here. These live only in the phone's Room
  (`SuggestionDecided`, `BlockJudged`) and the release build cannot be read over adb; the dump keeps 24 hours.

## What changed because of it (branch `fixes-2026-11-03`)

The crash (init order), classes only from EB1/CS/23, "Jose" (poster rename needs the event's time or room; an "aside" act
for the model; the chat around a line for the model), no block over a class, the honest night, the coach on HOME and in
the brief, gym hours read as he writes them, no bedtime proposal past 23:30, no phone numbers in task names, nearest named
place from OpenStreetMap. Details and phone evidence are in `2026-11-03-crash-timetable-coach.md`.

## Not measured, and how to measure it next week

A release build cannot be read with `run-as`, and the dump keeps 24 hours. To measure offers, plan adherence and alarms
over a week, the phone should send a daily count (offers made/taken/declined, blocks kept/skipped, alarms rung in class)
to the Dell through the outbox, as it already sends readings.
