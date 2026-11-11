# Skye — the week of 4 to 11 Nov 2026, graded 📝

Written for Brian and for ChatGPT's review. Read-only: nothing was installed, deployed or restarted, and no phone
data was written. Phone build **0.2.local.609** all week (confirmed by the phone's own snapshot, 11 Nov 17:40).

**Sources.** The phone was not reachable over adb today (Windows saw no Android device on USB; wireless adb was
refused), so the phone side comes from what it sends the Dell: its event log backup (`phone_memory:events`, 4,901
events, saved 11 Nov 03:07, so the phone log covers 4 Nov 00:00 to 11 Nov 03:06), its brain snapshot (`phone.brain`,
11 Nov 17:40), its answers, routine and lessons parts, and the context stream (`context_events`). The Dell side is
Postgres (`tasks`, `reminders`, `predictions`, `recommendations`, `phone_readings`, `day_digests`,
`week_reflections`, `film_titles`, `film_feedback`), `GET /learning/p4`, `GET /console/feed`, and the Windows event
log. The Google Calendar check failed (the connector would not authorise), so what Skye wrote into his calendar is not
graded. All times are EAT. Chat lines are not quoted and contacts are given as initials, because this repo is public.

---

## Report card

| Area | Grade | One line |
|---|---|---|
| ⏰ Alarms | 🟡 **B** | 15 rang, 0 in class, she caught the clock app dropping his wake alarm; one rang 38 min late |
| 📚 Revision placement | 🟢 **B+** | Best part of the week: two alarms he followed within 4 and 24 minutes, then 4 h 25 and 2 h 40 at Hillside |
| 🏋️ Gym placement | 🔴 **D** | Routine says 06:00, offers said 06:30 and 09:15, he goes at 13:00 or 18:00; nagged him "due" while he was at the gym |
| 🎬 Film offers | 🟠 **C** | 5 offers, 1 taken (Shutter Island); one landed on an event he'd accepted, one while he was out studying |
| ✅ Tasks from messages | 🟠 **C** | 11 made: 3 right (both CATs caught), 4 half-right (2 he had to fix), 4 junk. Last week 6 of 7 were junk |
| 📅 Events and class changes from chats | 🟠 **C-** | 19:00 COSC 434 move right (he was in class at 19:04); junk titles, one wrong year, an "URGENT leave by 09:30" for a 19:00 class |
| 🙋 NEEDS YOU | 🟡 **B-** | He answered 13 questions; change alerts land 0 of 14 |
| 🤖 Baymax / body | 🔴 **D** | 0 of 16 body alerts landed; "pulse high" up to 7 times a day; rain and news counted as "body" |
| 😴 Sleep judgments | 🔴 **D-** | Six different bedtimes in one week; 17 "sleep now" nags, 16 dismissed, the latest saying bedtime was 4 h ago |
| 💸 Money | 🔴 **F** | About KSh 3,090 out against a KSh 1,000 week, Fuliza 4 days, 0 of 15 budget alerts landed, he hit "stop this" |
| 🧠 Learning from take/skip/no | 🟠 **C-** | Learned which alerts never land (good); never learned his gym hour; didn't credit his revision wins |
| 🔗 Phone ↔ Dell | 🟠 **C** | Zero data lost (🟢), but the Dell was deaf about two thirds of the week (🔴) |
| 🖥️ Dell itself | 🔴 **D** | 3 unexpected shutdowns, 1 GPU hang, 1 Windows Update reboot; Skye's server stays down until he logs in |
| 🔕 "Works without him noticing" | 🔴 **D** | About 20 pings a day: 61 "charge now", 22 gym nags, 17 "sleep now", plus 49 "only you can fix this" escalations |

**Overall: C-.** She can be trusted to ring alarms and to never lose data, and revision finally worked. But she is
loud, her clocks disagree with each other, and the coaching (sleep, gym, money) is ignored because it's wrong or
too often.

## Five truths

1. **Alarms really set: 🟡 mostly.** 15 alarm screens this week (daily counts match the log), none in class. On
   9 Nov his wake alarm set in the Clock app at 01:34 was gone by 05:32; Skye noticed ("clock app did not hold it"),
   re-armed it in Skye and it rang at 07:33. That's the verified fallback working exactly as designed. ❌ One failure:
   **"Present cosc 435 project", set for Thu 5 Nov 10:00, appeared at 10:38.** The phone was awake and sampling every
   5 minutes the whole time, with the screen on inside Skye from 08:34 to 10:42 (only Skye's alarm screen keeps the
   screen on), so the likely cause is an earlier alarm screen left up for two hours and the 10:00 one queued behind it.
   Not proven without logcat.
2. **Sync never loses data: 🟢.** The outbox reached 3,531 writes queued for 37 hours (10–11 Nov) and drained to 0.
   The Dell has phone samples in all 24 hours of every day this week (last week: 3 to 14 hours a day).
3. **Recovery keeps learning: ⚪ not tested.** No reinstall this week. The nightly backup ran (events, lessons, answers,
   routine, places, spots at 00:07 on 11 Nov).
4. **One time per activity everywhere: 🔴 broken.** See problem 1.
5. **Dell down never breaks the phone: 🟢.** The Dell heard nothing for 38.5 h (9 to 11 Nov) and crashed three times;
   the phone kept ringing alarms, placing revision, judging classes and offering films alone.

## Top five problems 🔥

### 1. Every clock disagrees (truth 4)

- **Bedtime.** His stored routine says 02:30 (and "wind down" at 21:30, five hours before bed). Today's routine on
  the phone says "Sleep 21:30". The "sleep now" nags used 00:00, 01:00, 01:15, 01:45, 02:30, 21:45 and 22:00 on
  different nights. On Fri 6 Nov at 01:43 she told him "Bedtime was 21:45, 238 min ago". The memory card says
  "He wants to be in bed by 02:30", which also breaks the 3 Nov fix (no bedtime proposal past 23:30).
- **Wake.** Memory: "He wants to be up at 04:55". Routine: 07:30. Tue 10 Nov: a wake nudge at 06:08 saying
  "you meant 05:45". Actual wake alarms he set: 08:45, 05:15, 08:30, 07:30.
- **Gym.** Routine: weekdays at **06:00**, 75 min. Offers: 17:00, 10:00, 09:00, 06:30, 15:00, 16:15. Where he really
  went: 13:03, 13:16, 17:59, 17:53. Skye's own memory knows "routine alerts land best around 16:00".
- **Classes.** The Dell's `/academics/overview` lists COSC 428 at 10:00 today and COSC 435 at 13:00. The phone had
  428 cancelled (by him, 00:22) and 435 moved to 10:00. The phone still holds `class_start` reminders for every
  fixed-timetable slot (none rang this week, so they're held back, but they're still armed).
- **The COSC 434 CAT** has two sets of reminders: the deadline set (Thu 08:00, Sat 08:00, Sun 08:00) and the task set
  (Sat 19:00, Sun 08:00). Sunday 08:00 will ring twice for one CAT.

### 2. Too loud for "works without him noticing" 📢

In the phone log (4 Nov 00:00 to 11 Nov 03:06) she showed: **61 "charge now"** (the Dell copy to 17:40 today has 67, 34 dismissed, the rest unanswered), **22 gym-routine nags**,
**17 "sleep now"** (16 dismissed, by the Dell copy), 16 class prompts, 15 alarms, 7 event proposals. That's about 20 a day. On top of
that there were 49 escalations: 20 "updates" (the Dell's update manifest serves 595 while the phone runs 609, then
"update check failed"), 16 "Tailscale is off", 13 "sync queued".

Skye did learn the right lesson (her memory says body alerts land 0 of 16, budget 0 of 15, brief 0 of 6, change 0 of
14, routine 1 of 66) and now marks them "shown, not pushed". **But level 4 "urgent" ignores that rule.** On Thu
5 Nov the gym routine (06:00) was shown at 06:11, 06:24, 06:48, 07:06, 11:02, 11:16, 11:31, 11:43 and 11:56, after
she had written "never lands — 0 of 44 gym alerts landed". On Tue 10 Nov she showed "gym due" at 18:00 and 18:13
**while he was at the gym** (arrived 17:53).

### 3. The Dell was deaf about two thirds of the week 🙉

Gaps longer than 45 minutes with nothing received add up to **123 hours of 186** (66%). Longest: Mon 9 Nov 12:34 to
Wed 11 Nov 03:06 (38.5 h). The phone says why: "Tailscale is off on this phone" 16 times. On top of that the Dell
itself went down:

- unexpected shutdowns (Kernel-Power 41) around **9 Nov 19:31, 9 Nov 23:34 and 11 Nov 04:23**;
- a GPU hang (LiveKernelEvent 141) at **11 Nov 02:46**, inside the nightly film-judging window (00:01 to 03:31);
- a forced Windows Update restart at **11 Nov 13:03**;
- after each reboot, Skye's server appears to stay down until he logs in (Docker Desktop starts at login; the
  receive gaps end at his logins): down from 04:23 to about 12:30, and again from 13:03 to 17:38 today.

So the P4's day readings, message teacher and film judge ran in bursts: no readings received on 10 Nov, and 130 of
156 received today are still unread.

### 4. State machines flip-flop (breaks his own rule: "past time alone never missed")

- **Gym, Tue 10 Nov, while he was at the gym 17:53 to 18:57:** MISSED 18:17, STARTED 18:21, MISSED 18:38, STARTED
  18:50, MISSED 18:52, STARTED 18:57, MISSED 19:04.
- **COSC 472, Fri 6 Nov 10:00:** he said "going" at 09:37 and again at 10:11. Skye: RUNNING_LATE 10:03, MISSED 10:20,
  IN_CLASS 10:26 (no place), MISSED 10:33 when he reached the library.
- **COSC 434, Tue 10 Nov 19:00:** IN_CLASS at 19:04 on campus (right), then MISSED at 19:24 when he walked to the
  hostel.

### 5. She doesn't credit his wins, so she learns the wrong lesson

- Sun 8 Nov he took "Revise COSC 451" at 13:21; the alarm rang at 13:45, and he was at Hillside at **13:49** and stayed
  **4 h 25**. Mon 9 Nov: "Revise COSC 434" rang at 12:45, he was at Hillside at 13:09 for **2 h 40**. The daily counts
  for both days say `blocks_done: 0`, and neither block was ever judged. Her memory now says "Revision is seen on 2 of
  5 planned days".
- The daily counts say `offers_made: 0` on days with `offers_taken: 3` or `4`. The counter for offers made is broken,
  so any take-rate built on it is garbage.
- Gym: "He starts 2 of 4 planned gym sessions", but he went 4 times this week (once for 17 min), mostly at hours Skye
  never planned.

## What went right 🙌

- **Revision worked** (see problem 5): three clean hits (8, 9 and 10 Nov, the last 225 min inferred at Hillside) and
  one partial (4 Nov: 12:00 block, Hillside from 13:52 for 2 h). About 14 h at Hillside plus 2 h at the library this
  week.
- **The clock-app rescue on 9 Nov** (truth 1, above).
- **No data lost** through a 37-hour outage and three Dell crashes.
- **The class move on Tue 10 Nov:** COSC 434 moved to 19:00 from the chat; he went from the gym and was on campus at
  19:04.
- **Tasks from messages are better:** both CATs were caught (COSC 434 group work, due 15 Nov; COSC 472 CAT 1,
  group), plus the GDG frontend session and the internet bill. Last week 6 of 7 were junk.
- **Films:** she matched 5 titles he typed (for example "The unusual suspects" to The Usual Suspects, 1995, 8.5), the
  nightly judge has now read **507 titles** (18 on 4 Nov); it skipped the night the Dell crashed (9 to 10 Nov), and he took one offer (Shutter Island, from his own
  list, mood "Okay", 9 Nov).
- **She asked and he answered:** 13 answers in NEEDS YOU (what he does in each part of the day, Rotaract = hanging
  out, film titles, mood, pick). When the P4 guessed "free afternoons = studying" from 150 min of social apps, his
  answer "Gaming" overruled it.
- **Sleep got a bit longer:** 6 nights measured, mean **6 h 47** (last week 6 h 00): 4 h 30, 7 h 00, 5 h 44, 4 h 25,
  9 h 33, 9 h 28. Bedtime is still after 01:00 every night; he was on the phone at 06:03 on 4 Nov and at 04:04 on
  11 Nov (battery 4%).

## Area by area

### ⏰ Alarms

| When | What | Result |
|---|---|---|
| Wed 4 Nov 08:45 | Wake (set at 08:38) | Rang, dismissed |
| Wed 4 Nov 10:00 | Gym | Rang, dismissed; he went at 13:03 for 32 min |
| Wed 4 Nov 12:00 | Revise COSC 435 | Rang, dismissed; Hillside 13:52 to 15:53 |
| Thu 5 Nov 10:00 | Present COSC 435 project | **Shown 10:38**, snoozed, dismissed 10:49 |
| Thu 5 Nov 18:30 | Walk 30 min | Rang twice, dismissed; he left for an AIESEC event at 18:32 |
| Fri 6 Nov 05:15 | Wake (for a 06:30 event) | Rang, dismissed; he didn't go, stayed home until 10:33 |
| Sun 8 Nov 08:30 | Wake | Rang, dismissed |
| Sun 8 Nov 13:45 | Revise COSC 451 | Rang; at Hillside 13:49 ✅ |
| Mon 9 Nov 07:30 | Wake (rescued from the Clock app) | Rang 07:33 ✅ |
| Mon 9 Nov 12:45 | Revise COSC 434 | Snoozed once; Hillside 13:09 ✅ |
| Mon 9 Nov 14:15 | Walk 30 min | Rang **inside his own revision block** (12:45 to 14:45), dismissed |
| Tue 10 Nov 06:08 | "Up. You meant 05:45" | A nudge, not an alarm, 23 min after the time it names |

### 🏋️ Gym and 📚 revision placement

- Revision offers: 6 placed, 3 clean hits, 1 partial, 2 not seen (Thu 5 Nov 16:00 to 18:00; Fri 6 Nov 13:30 to 15:30,
  he was home all afternoon). Grade B+.
- Gym: Thu 5 Nov the routine was "due" from **06:00** after he went to bed around 03:30. Mon 9 Nov she offered
  **06:30**, then 15:00 (declined); he went at 17:59. Tue 10 Nov the routine said 09:15 and was shown 5 times between 09:15 and
  10:16 until he moved it to 16:15 himself; he went at 17:53. Grade D.
- The place predictor keeps saying "next: gym" from home and is wrong almost every time (hostel, Hillside, campus,
  library, Rotaract). Accuracy on the phone: place 8 of 28, activity 10 of 23, arrival 0 of 3 (off by about 46 min).
  It writes "3 different misses in a row" five times this week and changes nothing.

### 🎬 Film offers (free-slot predictions)

| Slot | Result | Note |
|---|---|---|
| Thu 5 Nov 19:00 | Ignored | **He had accepted an AIESEC event at 19:00** and went |
| Fri 6 Nov 17:00 | Ignored | He was home; fair offer |
| Sat 7 Nov 13:01 | Ignored | Home; fair offer |
| Sun 8 Nov 15:45 | Ignored | **He was at Hillside studying** (13:49 to 18:14) |
| Mon 9 Nov 11:03 | **Taken**, Shutter Island | The day the group's dates say first CATs start; he revised 2 h 40 right after |

The other free-slot misses: gym at 06:00 and 06:30, a walk inside a revision block, a walk at 18:30 when he was
leaving for an accepted event. A free slot must not be over an accepted event, his own block, a time he's out, or
before he's usually awake.

### ✅ Tasks from messages and the class chat

| Task (names as initials) | Verdict |
|---|---|
| COSC 434 CAT/test Sunday (from the group, due 15 Nov) | ✅ Real coursework; clumsy title; double reminders |
| COSC 472 CAT 1 (group) | ✅ Real; no due date yet, which is honest |
| Frontend Dev with AI Session (Thu 20:30) | ✅ |
| Have the money ready for the internet bill | 🟡 Useful, but the SMS said "expires in 3 days" and she made it due the same day |
| See A., 13 Nov 14:00 | 🟡 He renamed it "GameDay" and moved it to **14 Nov**; the matching event had said 7 Nov |
| See M., Wed 16:00 | 🟡 Plausible; a second "See M." for Mon was also made |
| A. — open the project brief (a PDF in the chat) | 🟡 Maybe; very long title |
| Show M. your website now | ❌ He declined it |
| See (a company), Sat 16:30 | ❌ A company name as a meeting; gone the same evening |
| Assist with the project | ❌ Vague |
| See R., Tue 16:00 | ❌ He skipped the meeting; the task is still open on the Dell |

3 right, 4 half-right, 4 junk. Clear progress from last week, not good enough to run without him.

### 📅 Events and class changes from chats

- Junk event titles proposed to him: "Not Kenyan time", "Important Details", "Group BY", "Saturday 14 November,
  Mitini Lounge", a named person's family, "Heeeeey Aiesec", "We've got you covered" (that one was his weekly Rotaract
  night, already in his routine, so it was also a duplicate).
- Wrong year: "GDG Chuka Data Science" dated **31 Oct 2027**.
- The same "already heard" event line is written to the log again and again (e.g. one Saturday event 9 times in two
  days). Harmless for him, bad for any learner that counts lines.
- Class changes: 7 applied (434 extra Thu 13:00, which he cancelled at 12:51; 472 extra Fri 10:00; 435 moved to Wed;
  434 extra Tue; 451 extra Tue 07:00; 434 moved to Tue 19:00 ✅; 428 moved, then cancelled by him). The Tue 19:00 move
  came with **"URGENT, act within 33 min: leave by 09:30"** at 08:56, so the urgency was computed from a different time
  than the one applied.

### 🙋 NEEDS YOU

13 answers from him this week. The question flow works when the question is a real one. It's wasted on junk event
proposals: change alerts land 0 of 14.

### 🤖 Baymax, body and 😴 sleep

- Body alerts land 0 of 16. "pulse-high" was raised up to 7 times in a day while his resting pulse sat at 80 to 94.
  Rain forecasts and news are filed as "body".
- The news line picked a topic "by what your chats talk about: internships and jobs (0 of your messages)", i.e. on
  no evidence.
- Sleep: see problem 1 for the bedtimes. "Sleep now" lands 6 of 32 by her own count.

### 💸 Money

Week budget KSh 1,000, day budget KSh 150. M-Pesa out from 4 to 10 Nov: about **KSh 3,090** (8, 6, 9, 2, 3, 8 and 9
payments a day), plus Fuliza overdraft 7 times on 7, 8 and 9 Nov, KSh 0 balance on the morning of 8 Nov, and a
KSh 3,000 paybill today. The day budget was over on most days. Budget alerts landed 0 of 15; on Tue 10 Nov he answered
the low-balance warning with **"stop this"**. Whatever money help Skye gives now, he is not using it.

### 🧠 Learning: take, skip, no

- **Learned:** which alert kinds never land (now shown, not pushed); his day bands (gaming late, chores on weekend
  mornings and evenings); Rotaract = hanging out; travel times between his places.
- **Didn't learn:** his gym hour (06:00 stays); that Hillside is where he revises (credited on 1 of 3 days); that "next
  is the gym" is usually wrong.
- **Message teacher (P4):** 528 lines this week, 398 checked, agreement with the phone **42%** (last week 45%).
  Teacher confidence is 0.5 or lower on most lines. It calls one-word replies "ask" (for example a bare "Eeeh").
  One forwarded broadcast was read 5 times from 5 senders. **His own verdicts this week: 0** (487 lines waiting).
  The nightly self-exam scores 10 of 12, but it is the same 12 lines from October, so it measures memory, not skill.
- **P4 day readings:** all 8 days read, but the proposals are weak ("Rotaract = training" because the pulse rose;
  "free afternoons = studying" because of 150 min of social apps). Records: 1 confirmed, 1 proposed, 2 rejected.
- **The Dell's leave-in-15-min model:** 219 predictions this week; it says about 25% on average, and it happens 8%
  of the time. Three times too confident.

## Fix next, in this order 🛠️

**P0 (this is what makes her feel broken)**

1. **One clock per activity.** One source for bedtime, wake and gym time that the routine, "sleep now", the coach, the
   wake nudge, HOME, the brief and the Dell all read. Drop the 02:30 bedtime and the 21:30 wind-down; move the gym
   start to what his visits show (13:00 to 18:00), not 06:00. Ask him once for the bedtime he actually wants.
2. **Quiet her down.** Make "never lands, shown not pushed" apply to level 4 too, except alarms and a class he
   confirmed. At most 1 "charge now" per evening, and only when the battery won't last to his usual charge time.
   No "gym due" while he is at the gym. No "sleep now" more than an hour after the bedtime it names. Cap total pushes
   (for example 6 a day) and show the count on /skye.
3. **Keep the Dell hearing the phone.** Two parts, both his call: (a) the phone, Android's "Always-on VPN" for
   Tailscale; (b) the Dell, Docker starting without a login, Windows Update active hours, and a look at the three
   shutdowns and the GPU hang (one fell inside the film-judging window; consider throttling or skipping the nightly
   judge when the guardian sees trouble).
4. **No flip-flops.** Once IN_CLASS or STARTED, a session ends as attended or done, never MISSED. MISSED only if he
   was never there by the end, and never from the clock alone.

**P1**

5. **Credit what he did:** judge revision blocks taken from offers (8 and 9 Nov were never judged), count Hillside as a
   study place, fix `offers_made`.
6. **No offers over his commitments:** a free slot excludes accepted events, his own blocks, times he is out, and the
   hours before his usual wake.
7. **Event and task names from chats:** reject titles that are a date, a venue, a greeting or a phrase ("Not Kenyan
   time"); never a year past the next 12 months; one event per day and time; read a forwarded broadcast once; a bill
   that "expires in 3 days" is due in 3 days.
8. **The 38-minute-late alarm:** next USB session, pull logcat and `dumpsys alarm` and check whether an alarm screen
   left up blocks the next one.

**P2**

9. Place and activity predictor: when the reviewer finds 3 misses, lower that transition's weight instead of only
   logging it.
10. Message teacher: a held-out set the exam has never trained on, one reading per forwarded text, and no "ask" for
    one-word replies. Ask him for 3 verdicts a day in NEEDS YOU, not 487 at once.
11. Money: ask him what help he wants (one weekly line, a hard stop on Fuliza, or nothing) and switch off the rest.
12. Publish 609 in the Dell's update manifest, or don't escalate when the phone is newer than the Dell.
13. Merge duplicate reminders for one deadline (the COSC 434 CAT rings twice on Sunday 08:00).

## Not measured, and how to measure next time

- **What the phone showed on screen** (HOME, NEEDS YOU cards, the brief text): the release build can't be read
  over adb and the phone wasn't on USB. Next time: `dumpsys activity service com.jarvis.app/.watch.WatchLinkService`
  plus a screenshot of HOME and NEEDS YOU.
- **Google Calendar** (what Skye wrote there): the calendar connector would not authorise today.
- **11 Nov after 03:06** on the phone side: the next nightly backup will have it.
- **Why the 10:00 alarm was late:** needs logcat from 5 Nov, which may already be gone; set up `logcat -b events` to
  a file on the phone if this happens again.
