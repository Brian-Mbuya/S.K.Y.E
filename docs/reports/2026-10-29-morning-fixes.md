# Skye — 2026-10-29: sync down, a missed ask, spending, a Fix that fixes, news, calendar, recommendations

Written for ChatGPT's review. Follows `2026-10-29-body-step6.md`. Brian's messages from 12:04 to 12:36 his time: "Give Skye
actually read and write access to the calendar, and this wasn't registered as a task"; "And I thought this was self
healing … why am I told to fix and when clicked it just goes to settings"; "till and pay bill do count as spending, even
to people but if … frequently or a large amount is sent maybe above 100ksh"; "am I supposed to remember to open
notifications everyday to see the news"; "let's stay with tailscale for now".

## 1. Sync down (HOME: "The Dell · 143 writes queued")

The Dell restarted at 11:55 and Docker Desktop did not start, so Skye's server was off and the phone's writes queued (329
by 12:24). The guardian's heal (`scripts/p4/dell-heal.ps1`) returned "engine not answering" and did nothing. Now, when the
engine does not answer, it starts Docker Desktop. It also finds Docker's CLI when the guardian's PATH lacks it. Started by
hand this time; the server was healthy at once, and by 12:32 the phone's self-check had no findings, the queue sent. The
guardian loads the new heal on its next start (I can't restart it from here).

## 2. Angie's "be ready kukuwa na hio doh by kesho"

The Dell, the better reader, was off. The phone's Gemma read the line as news ("FYI/model"). `ChatPlans` only looks for
a meeting at a time. New `brain/ChatAsks`: in a one-to-one chat, from the other person, an ask (be ready, make sure,
bring, pay, send, don't forget, in English, Swahili or Sheng), about money (doh, pesa, chapaa, mullah, ganji, ksh …),
with a day (kesho, tomorrow, kesho kutwa, today/leo, a weekday) → "Have the money ready for <name>", due that day at 09:00,
once, with the line as its origin (so it shows FROM A MESSAGE on HOME with Keep / Not a task). A question is not an ask.
Hooked beside `ChatPlans.onLine` in `MessageIntake`.

## 3. Spending, his rule (`Money.isSpend(row, rows)`)

Tills, paybills, airtime and the rest always count. Money sent to a person counts above KSh 100, or when he sends to the
same person 3+ times within seven days (small sends to the mama mboga). Small one-off sends do not. Every caller
(summary, the day series, insights, alerts, associations, weekly review) passes its ledger. `SpendRuleTest` pins it. An
older budget test used sends as its fixture; it now uses till payments (the test is about pacing).

## 4. Fix that fixes

- HOME's setup cards had one action: open Settings. Now a watchdog finding is healed on the spot. For the Dell's link (SYNC,
  TAILSCALE), `sensors/DellReach.diagnose` checks in order: the phone's internet, Tailscale on the phone, then the
  Dell itself (`/healthz`, 6 s). It says the cause in plain words. When the Dell answers, it sends the queue at once;
  when Tailscale is off, it opens the Tailscale app; when the Dell is silent, it says the server restarts itself within 10
  minutes if the Dell is on. Other findings run the self-check.
- Setup items (calendar, steps, location, notification access, battery) ask Android directly with its own prompt.
- Tailscale stays (his call). A direct link at home over Wi-Fi would need the server opened beyond the Dell; not done.

## 5. News on HOME

The morning brief's headlines lived only in a notification. HOME now has one quiet NEWS line (the first headline, "+N"),
and a tap opens all of them with their sources. The notification is unchanged.

## 6. Calendar, read and write

- `WRITE_CALENDAR` declared; the setup item asks for read and write together.
- `control/CalendarWriter`: add (and move) events through `CalendarContract` in his own primary calendar (or the first
  he can edit). An event the bar reads ("group meeting Thursday 2pm at the library") rings as before and also goes into
  his calendar, an hour long, said back as "· in your calendar". Only on his word; a message never writes his calendar.
  Reading was there already.

## 7. Redesign step 7 (committed last night)

Recommendations from Skye's own interventions and money tips (`brain/Recommendations`): evidence chips or nothing, a
certainty, severity × urgency × weight, title ≤ 48 and why ≤ 140 cut in code. A Comms Line on Tasks, Money and Body: tap
for the sheet (why, evidence, certainty, its own answers, Snooze 3 h, Not useful 7 days, logged as `RecFeedback`),
swipe to cycle, swipe down to snooze. Critical items (score ≥ 4, not a guess) go on HOME, at most two, and leave their
tab. A deviation from the spec: feedback is a small prefs file, not Room tables, to avoid a migration for ids and times.

## Checked

- 987 JVM tests, 0 failures (new: `ChatAsksTest`, `SpendRuleTest`, `RecommendationsTest`).
- On his phone at 12:32 (0.2.local.533, steps 3–4): TODAY's status marks show. The gym he took is a filled dot, Aiesec and
  supper dashed rings. Health record clean.
- The build with today's fixes is staged on the Dell. He left with the phone, so it installs over the air. **Owed on the
  phone:** Fix on a real Dell outage, the news line, the calendar grant and an event from the bar, the Comms Line.
