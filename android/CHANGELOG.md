# Jarvis Android — Changelog

The top section is what ships as the "What's new" release notes for the next
wireless build. Add a new `## ` heading above it when you start the next change
set; keep entries short and user-facing.

## Get ready, class mode, and a voice (2026-09-25)
- "Get ready" now reaches you when it's time to start preparing, not only "Time to leave". It used to wait whenever you were busy on the phone, so it never showed.
- The watch buzzes for Jarvis's alerts and your reminders, not just the wake alarm, and shows what each one is. It uses the same buzz as "find my watch", the command confirmed on your watch.
- Class mode: during a class your phone goes to vibrate by itself and back to ring when the class ends (only if Jarvis switched it). Reminders don't ring in class: the watch buzzes and the shade keeps them quietly. Jarvis's own alerts arrive silently. Settings → ALARMS → Class mode.
- Jarvis speaks, using your phone's own offline voice (British if the phone has it). You get a short morning brief when you turn off the wake alarm (the day's classes, a CAT coming up, battery, money). Hold the ring on HOME, or type "status", for a status report. Pressing alerts are said in your earbuds, never in class. Turn it off in Settings → ALARMS → Jarvis speaks.
- The home screen is smoother: the ring and top bar no longer redraw every frame, the background texture draws in one pass, and the app drawer is ready before you swipe up.

## Jarvis Home (2026-09-25)
- Your home screen feels like a real home screen now. Your wallpaper shows, with the time, the ring around what's next, and FOR NOW: the apps you usually open at this hour, in this place. The whole day is one swipe right, on Jarvis's page.
- Swipe up anywhere for every app. The drawer follows your finger and shows your apps in pages side to side, like One UI, with a dash for each page. The apps you use most come first, or A to Z if you prefer.
- The search sits at the bottom of the drawer, and the keyboard only comes up when you tap it. Type an app's name, or tell Jarvis something ("remind me to call mum at 5pm"). The line above the search says which one Enter will do. A typo still finds the app, and nothing on the phone called that offers the web and the Play Store.
- Swipe down for your notifications, or for the search if you'd rather.
- Hold an app for its own shortcuts (new chat, scan, …), to pin it to the dock, hide it, or uninstall it. Icons show how many notifications each app has waiting.
- Apps open out of their own icon, and a newly installed app shows up straight away.
- Hold the wallpaper to change it, choose the drawer order and what swipe down does, or turn FOR NOW off. The way back to your phone's own launcher is there too.
- The first time, one card shows every gesture.
- The watch face is now this week's timetable: each class with its room (including room changes you accepted) and the week's CAT or exam. It used to show things like battery and budget alerts, which were out of date the moment it went on the watch, since a shared face is a still picture. It keeps clear the corner where the watch draws its clock (top right or bottom right, your pick in Settings → Watch), and text is resized instead of cut off. When the week or a room changes, one quiet notification says a new face is ready, and a tap shares it.
- Jarvis on the lock screen (Settings → LOCK SCREEN, off until you turn it on): today's classes and rooms, what's next and the week's tests, as the lock screen's picture, below the phone's clock. Turning it off gives the lock screen your own wallpaper back.

## The loop (2026-09-24)
- Class changes from the groups: any room is understood ("venue will be SGT1"), a new start time said with a room is kept ("lab 4 from 7:20"), and a change to an extra class applies to it. A change to a class in the next three hours now rings like an alarm-level alert with Accept / Ignore; later today it is a loud notification.
- Updates reach the phone again: the Dell's own builds and GitHub's now share one version number that only goes up.
- Updates keep what Jarvis has learned about you — your habits, trips, money history and alerts are no longer at risk of being wiped when an update changes how they are stored.
- A CAT or exam in the next three days and no revision seen lately (study apps or the library): Jarvis says so once, in the afternoon, while tonight's revision can still be for it. If you revised where the phone can't see, ignore it — it only says what it saw.
- Money, forward: tap the money tile to see how long what you have lasts at your usual day's spending ("KSh 1,240 lasts to about Thursday") — worked out from your own M-Pesa days, not a budget. When Fuliza is owed, its due date is a deadline in your day like any other, and a partial repayment now lowers what Jarvis shows as owed.
- Sunday evening, a LAST WEEK line on the home screen: classes attended, gym sessions, revision, spending against your budget and sleep — each as done of planned. Tap it for the review: what changed most on the week before, and what is coming (deadlines, your fullest day, calendar events). Settings → WEEK shows it any day, with this week so far. A class the phone never saw is "not seen", never "missed".
- The top of the home screen no longer cuts words short: the clock stands at the edge with your heart rate, battery and the Dell link; the day, the place and what you are doing have the line under it.
- The ring says "18 min to leave", not "18 to leave". The money tile is labelled MONEY.
- Your Google Calendar is in Jarvis: its events show with your classes and plans (all-day ones on their day), revision and chores are never planned on top of busy ones, and a class you also keep in your calendar is not shown twice. Read on the phone — it works with no internet, and nothing from your calendar is sent anywhere. Allow it once from NEEDS YOU.
- A new look — techy orange. The home screen leads with one ring around the one thing that matters now: its countdown, where, and what to do. Everything else is small at the edge or a tap away: one "Jarvis noticed" line, one NEEDS YOU line for decisions and settings, the next few things today.
- Jarvis picks its moment: nothing ordinary interrupts a class, a call, a game or sleep, and what it held back comes once you are free — it is not lost.
- It learns what works: every alert is scored by what you did next, and alerts that usually go unheard at a given hour wait for a better one.
- "Get ready" comes earlier if you usually leave late for that class, says when you usually set off, and gets louder if your usual time passes and you are still home.
- On the way, the card says when you will get there.
- Before you leave for class, Jarvis tells you to charge if, at your usual drain, the phone would run low before your last class ends — while the charger is still in reach.
- When a class runs over or a block's time passes, the home screen, the watch and the widget all show the day as Jarvis re-planned it, and say why a block moved.
- Study time is measured properly: the "last half hour" screen figures were whole-day totals, and time on the Jarvis home screen counted as studying.
- Revision is noticed: when the phone sees you studying (study apps or the library) the revision block counts as done and stops moving. After a week, LEARNED shows how revision goes, and the plan puts it when you actually revise.
- The watch: its buttons control your music again, play answers the alert on screen, find-my-phone pressed twice rings the phone, and a stale heart rate is never shown as live.
- Type "timer 20", "what's next", "open whatsapp", "take me home" or "find my watch" in the bar, and it is done.
- Jarvis watches its own machinery: a dead watch link, missed background checks, stuck syncs and unarmed alarms are fixed on their own, and only said on SYSTEMS if that fails.
- SYSTEMS also says, with a button to fix it, when location or usage access is off, when Jarvis stops being your home screen, when storage is nearly full or its records can't be saved, and when watch health data stops arriving while you wear the watch.
- Settings → Watch → "Share today's face": today's class and leave time as a watch face.
- LEARNED shows your habits, how often each forecast was right, and how your days relate — sleep, the gym, running late, spending — as associations, not causes.

## Earlier
- Settings now shows what the update check actually found: installed and available version, channel, backend version, when the last check succeeded, and whether the server is missing features this app needs. A failed or stale check says so instead of "up to date".
- Long jobs survive the app. Work that outgrows a single reply is queued, keeps its progress across a close-and-reopen, and posts the answer back into the same chat.
- Jarvis now tells you what he is doing while you wait — "Searching your notes", "Running get_next_class", "Writing the reply" — instead of just "thinking".
- Tasks: tapping a card no longer completes it. Tick the checkbox, and Undo puts it back where it was for six seconds.
- Today's reminder count is the reminders left to fire today, not every repeat the phone had armed in advance.
- The back button works. Back inside a unit goes to Study; back from a paper goes to the unit; back from Settings goes where you came from.
- Setup moved into Settings. It is a once-a-semester screen, not a permanent button next to Library.
- Test units no longer appear in your real unit list, dashboard or study plan.
- Your chats are kept. Close the app, restart your phone, or leave it a week — reopening picks up where you left off.
- New "Chats" button lists your past conversations; ones with unfinished work are marked.
- If Jarvis is midway through a job with you, "continue" still works tomorrow. It remembers the task, not just the words.
- When a reply fails, your message stays on screen with a Retry button instead of vanishing.
- "+ New chat" is now the only thing that starts fresh; a failed message never quietly loses the thread.
- Ask Jarvis about your own notes and past papers: it answers from what you uploaded and names the document and page, or tells you the material does not cover it.
- New Library tab: see what Jarvis read from each upload, and correct any page it was unsure about.
- Uploads now keep the original file, so a transcription can always be checked against the page it came from.
- Printed scans are read for free before anything is sent to the AI reader.
- Snooze a class reminder from the notification.

## 0.1.16
- Jarvis just does it now: adding, editing and removing a single unit, class or deadline happens straight away, with an Undo instead of a confirmation prompt.
- Undo brings back everything a delete removed, including the classes and deadlines attached to a unit.
- It still asks first for the things worth asking about: deleting a unit that takes other records with it, and anything ambiguous.
- Having a file open no longer changes what you are allowed to change.

## 0.1.15
- Jarvis now sets your semester up with you, one question at a time, saving each answer as you go.
- Ask Jarvis to change things instead of opening a form: "add my CAT on Friday", "move Monday's Cryptography class to 10", "delete that test unit".
- Before deleting anything it says what else goes with it and waits for a yes.
- Attaching a file no longer disables editing; changes just ask for confirmation first.
- Setup is still there for editing anything by hand.

## 0.1.14
- New Setup tab: enter your semester once — timezone, units, timetable, deadlines. One save covers every day a class meets.
- Reminders now fire from your phone: class alerts, deadline countdowns and a daily brief keep working when the desktop is off or you are offline, and survive a reboot.
- Notification channels let you silence what you do not want.
- Today works offline: next class, what is due in seven days, reminders armed.
- Location tracking removed.

## 0.1.12
- Add materials right inside a unit: open a unit, tap ＋ Add material, and Jarvis reads the file, sorts it by type, and links it to that unit — no need to go through chat.
- Each unit now shows its own materials list with clear labels (Past paper, CAT, Lecture notes, Course outline…) instead of a raw dump.

## 0.1.10
- Create a practice paper: open a unit and Jarvis writes new exam-style questions from your materials (with a difficulty spread), never copying past papers verbatim.
- Uploaded documents are now sorted by type and linked to the right unit automatically.

## 0.1.9
- New home: a Today dashboard that greets you and shows your next class, deadlines, and a suggestion — before you type anything.
- New navigation: Today, Study, Jarvis, and Tasks; Settings moved to the top-right gear.
- Study is now organised by your units, each with materials, questions, and progress.
- A Tasks tab to add and tick off to-dos.
- Warmer look: a techish-orange accent alongside the blue.

## 0.1.8
- New Study tab: track your accuracy, review due questions, and manage documents.
- Extract questions from an uploaded past paper, then correct and verify them.
- Practice questions (Got it / Missed) — Jarvis schedules spaced-repetition reviews.
- Approve or reject pending actions right from your phone.

## 0.1.6
- Jarvis now explains when it can't do something instead of replying blank.
- Real-time location stays on automatically in the background; tap "Turn off" any time.
- Cleaned up the upload prompts (removed the Oraimo placeholder).

## 0.1.5
- Real-time context: your local time and location stay attached automatically.
- Attach documents or a screenshot to any message and Jarvis reads them.
- Replies render basic formatting (bold, headings, code).

## 0.1.4
- Redesigned chat into an agent screen: tap a suggestion to start.
- Attach a PDF or photo and Jarvis reads it right in the chat.
- Shows a "thinking" indicator while Jarvis works, and a New chat button.

## 0.1.3
- More reliable chat: replies no longer time out on slower answers.
- The update screen now shows what's new in each version.
- New welcome screen listing what you can ask Jarvis to do.
