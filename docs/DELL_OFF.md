# When the Dell is off

Brief v2 (2026-10-14), known gap "no list of what breaks when the Dell is off". The Dell is switched on
by hand and may be off for days; the phone must stay whole without it. This is what each feature does
then, and what takes its place. "Off" also covers "unreachable": Tailscale off on the phone, which
since 0.2.local.433 puts a **Tailscale is off** card on HOME after an hour.

| Feature | With the Dell off | Fallback / what is kept |
|---|---|---|
| Reminders, alarms, class heads-ups | Unchanged | Armed on the phone (`ReminderScheduler`); the Dell's push (FCM) is only a second path |
| Timetable, plan, HOME/TODAY/WEEK | Unchanged | Room holds the timetable, plan, tasks and reminders (Offline Survival Mode) |
| New tasks, reminders, deadlines, edits, skips | Saved on the phone at once | Queued in the outbox until the Dell takes them; nothing dropped |
| Reading class groups and chats | The phone's rules read every line | Lines the rules cannot place: the phone's 0.6B reads them at once (`ReadState`), not after the 20-minute Dell wait |
| Questions in the bar ("what's next", "my alarms", money, today) | Unchanged | Answered by `ai/Direct` in code, no model |
| Talk to Skye (open questions) | No P4 answer | After 20 s the phone answers with `Direct` (code, the web for a plain fact) |
| Your days for the P4 | Not read | Each finished day waits in the outbox (`digest:YYYY-MM-DD`); the Dell reads the backlog on start, oldest first |
| Morning "as Skye saw it" card | Shows the last read days | From Room's `reflections`; nothing new until the Dell reads more |
| P4 guesses on Skye's questions | From the phone's stored records | Records past review (14 days a day's, 28 a week's) are ignored; the question comes without a guess |
| Weekly reading (Sunday 19:05) | Not run | Runs once on the next start; reads whatever days are stored |
| Learning from your answers (Learner) | Unchanged | Phone-only; your answers to P4 guesses wait in the outbox for the Dell's records |
| Places, body, sleep, steps, pulse, watch | Unchanged | Phone and watch only |
| Weather, news brief | Unchanged | Fetched by the phone from open-meteo and Google News |
| M-Pesa | Unchanged | Read from notifications on the phone |
| Updates (OTA) | None | The phone checks the Dell; the "Updates" card appears only after 6 h of failed checks |
| Readings to the Dell (context events) | Not sent | Queued; sent in runs when the Dell is back |
