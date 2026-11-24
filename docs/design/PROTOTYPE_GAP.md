# PROTOTYPE_GAP — one row per prototype item and requirement

Fill every row. Status: ❌ not built · 🟡 partly · ✅ done · BLOCKED (note must say "approved by Brian <date>").
A ✅ row needs all three: **code** (repo path, optionally `:line`; several comma-separated), **test** (`TestClass#testName`), **screenshot** (repo path to the app render or phone shot that shows it).
`python3 docs/design/prototype-v3/check_prototype_parity.py` verifies every column. Do not delete or reword rows.

## Requirements · Step 1 · Trust

| id | status | code | test | screenshot | note | prototype says |
|---|---|---|---|---|---|---|
| T1 | 🟡 |  |  |  | Now: Home reads a reminder's title ('due tomorrow · Wednesday'), Tasks reads CourseworkBook ('Thu · in 3 days'): two sources, two formatters (the 23 Nov bug). Backend: yes, one DueLabel over CourseworkBook. | see prompt T1 |
| T2 | 🟡 |  |  |  | Now: brain/Watchdog + SelfHealing check worker/notifications/location/usage/Health Connect/Dell; no per-source lastEventAt or usual-gap line; no requestRebind; no TECNO battery step; 'as of' only on Money balance (build 701). Backend: yes, phone-side. | see prompt T2 |
| T3 | ✅ | android/app/src/main/java/com/jarvis/app/sensors/MoneyPlan.kt, android/app/src/main/java/com/jarvis/app/ui/skye/SkyeMoneySetup.kt | MoneyPlanTest#safeMidPeriod | docs/design/screens/v3/app/MoneySetup.png | MoneySetup: period, budget −/+ and 3 quick picks, daily target (auto or his), safe = max(0,(budget−spent−setAside)/daysLeft); Skye never changes it. Tests: every period, mid-period, over budget, zero days left. | see prompt T3 |
| T4 | 🟡 |  |  |  | Now: Fuliza parsed in sensors/Mpesa.kt and not counted as spend; UI still says Fuliza; M-Shwari/KCB/digital-lender loans not parsed; no single rule table. Backend: yes, needs sample messages per lender. | see prompt T4 |
| T5 | 🟡 |  |  |  | Now: Money.runway + 'Money runs out <day> at this pace' intervention exist; no CAP AT n/DAY + Undo, no cap-crossed private notification, no pre-loan 'left until Friday'. Backend: yes. | see prompt T5 |
| T6 | 🟡 |  |  |  | Now: M-Shwari deposits not counted as spend; Lock Savings, Ziidi, KCB, bank deposits not detected; no Saved +X; no ask-once per unknown paybill. Backend: yes, notification rules. | see prompt T6 |
| T7 | ❌ |  |  |  | Now: a send counts by Brian's fixed rule (>KSh 100, or 3+ to one person in 7 days); no ask-once per person. Needs Brian's call on which wins. Backend: yes. | see prompt T7 |

## Requirements · Global

| id | status | code | test | screenshot | note | prototype says |
|---|---|---|---|---|---|---|
| G1 | 🟡 |  |  |  | Now: frame inside status/gesture insets and scaled to the window (launcher/SkyeLauncher.kt, ui/skye/SkyeFrame.kt); no test. | see prompt G1 |
| G2 | 🟡 |  |  |  | Now: several TextOverflow.Ellipsis remain (ring centre, payees, drawer labels). | see prompt G2 |
| G3 | 🟡 |  |  |  | Now: M-Pesa payees arrive in CAPS; courseworkLine footer is caps. | see prompt G3 |
| G4 | ❌ |  |  |  | Now: 4-step text size setting only; no WindowSizeClass, no font-scale/width tests. | see prompt G4 |
| G5 | ❌ |  |  |  | Now: build 701 draws a tile behind real app icons in dock and drawer. | see prompt G5 |
| G6 | 🟡 |  |  |  | Now: Home ring centre and calm line both state the next item. | see prompt G6 |
| G7 | 🟡 |  |  |  | Now: Home shows one card with Why; Body/Money/Tasks can show a tip and a card together; source line not on every card. | see prompt G7 |
| G8 | ❌ |  |  |  |  | see prompt G8 |

## Requirements · Home

| id | status | code | test | screenshot | note | prototype says |
|---|---|---|---|---|---|---|
| H1 | ❌ |  |  |  | Now: no place / P4 chips on Home; data exists (ctx.place, ai/P4State). | see prompt H1 |
| H2 | 🟡 |  |  |  | Now: ring, callouts, cycling centre built (ui/skye/SkyeHome.kt); no 'Leave 12:48 · 12 min walk · rain' though leaveAt, travel and weather exist. | see prompt H2 |
| H3 | ❌ |  |  |  | Now: briefs removed 20 Nov at Brian's word; v3 asks for 3 code-composed briefs a day. Needs Brian's call. | see prompt H3 |
| H4 | 🟡 |  |  |  | Now: NEEDS YOU card with one action and ×; no inline PICK ONE (no calendar decline), no CAP action, no › next. | see prompt H4 |
| H5 | 🟡 |  |  |  | Now: one calm line; no UP NEXT list (class, gym progress, next money). | see prompt H5 |
| H6 | 🟡 |  |  |  | Now: Tell bar, 5-app dock with real apps (pinned or most used), first-week learning state; dock draws tiles (see G5). | see prompt H6 |

## Requirements · Tasks

| id | status | code | test | screenshot | note | prototype says |
|---|---|---|---|---|---|---|
| K1 | 🟡 |  |  |  | Now: today rows with type/time chips, free-time suggestion, today's clash card; not a timeline with gap rows. | see prompt K1 |
| K2 | 🟡 |  |  |  | Now: week load cells per day, today bold, selected-day summary; counts classes only. | see prompt K2 |
| K3 | 🟡 |  |  |  | Now: plan card shows the TASKS recommendation; block hours not learned from past sessions; no ADD BOTH → calendar + Undo. | see prompt K3 |
| K4 | 🟡 |  |  |  | Now: brain/CheckIns asks about due tasks; not about yesterday's study block; answers don't feed pace. | see prompt K4 |
| K5 | 🟡 |  |  |  | Now: coursework rows exist; ALL-CAPS footer present. | see prompt K5 |

## Requirements · Money

| id | status | code | test | screenshot | note | prototype says |
|---|---|---|---|---|---|---|
| M1 | 🟡 |  |  |  | Now: Overview/Activity toggle (equal cells); no NEXT MONEY day (income pattern not computed yet). | see prompt M1 |
| M2 | 🟡 |  |  |  | Now: safe to spend, How does Skye know?, M-Pesa and Fuliza; no target, no Saved, wording differs. | see prompt M2 |
| M3 | 🟡 |  |  |  | Now: month total vs budget; no 'This week x of y ✎' or run-out line. | see prompt M3 |
| M4 | 🟡 |  |  |  | Now: daily bars for the month; no 7-day view, target line or dashed future days. | see prompt M4 |
| M5 | 🟡 |  |  |  | Now: Coming up has Fuliza only; data-bundle and M-Shwari not detected. | see prompt M5 |
| M6 | 🟡 |  |  |  | Now: Activity day groups with spending / not spending; no asked-once question, no WHO YOU PAY. | see prompt M6 |
| M7 | 🟡 |  |  |  | Now: one Money tip from recommendations; no SET ASIDE + Undo; MoneyOff built without the cash-only link (no cash entry). | see prompt M7 |

## Requirements · Body

| id | status | code | test | screenshot | note | prototype says |
|---|---|---|---|---|---|---|
| B1 | 🟡 |  |  |  | Now: 'WATCH LINKED · 68% · 1M AGO' / Health Connect line; wording and dot differ. | see prompt B1 |
| B2 | 🟡 |  |  |  | Now: verdict + SLEEP/MOVE gauges; third gauge is HEART without gym; goal texts differ. | see prompt B2 |
| B3 | 🟡 |  |  |  | Now: 22:00→10:00 bar and bed→wake times; usual marker uses tonight's plan; no 'Phone until'. | see prompt B3 |
| B4 | 🟡 |  |  |  | Now: 7-day sleep/steps bars, tap shows a day; empty days blank, not dashed. | see prompt B4 |
| B5 | 🟡 |  |  |  | Now: gym card with tickable exercises only on a gym day; no 'Skipped twice · Move to Sat' nudge (skip counts exist in GymSession). | see prompt B5 |
| B6 | ❌ |  |  |  |  | see prompt B6 |

## Requirements · App drawer

| id | status | code | test | screenshot | note | prototype says |
|---|---|---|---|---|---|---|
| D1 | 🟡 |  |  |  | Now: drawer inside the frame with a close button; not frameless, no top handle. | see prompt D1 |
| D2 | 🟡 |  |  |  | Now: 4 columns, rows by height; no 3×5 large-text or 5-column wide layout. | see prompt D2 |
| D3 | ❌ |  |  |  | Now: search at top, ‹ › buttons present. | see prompt D3 |

## Requirements · Tell Skye

| id | status | code | test | screenshot | note | prototype says |
|---|---|---|---|---|---|---|
| S1 | 🟡 |  |  |  | Now: moves, not-going and errands by place with geofences work; cash spends not built. | see prompt S1 |
| S2 | 🟡 |  |  |  | Now: SKYE WILL → CONFIRM / Not now; no Undo after confirming. | see prompt S2 |

## Requirements · Lock screen

| id | status | code | test | screenshot | note | prototype says |
|---|---|---|---|---|---|---|
| L1 | 🟡 |  |  |  | Now: class mode holds alerts to the wrist; no '1 more held' line, no private money note, actions differ from the board. | see prompt L1 |
| L2 | ❌ |  |  |  | Now: lengths and action counts not enforced; 'stop this' only on the Dell. | see prompt L2 |

## Requirements · Settings/Welcome/Widget

| id | status | code | test | screenshot | note | prototype says |
|---|---|---|---|---|---|---|
| X1 | 🟡 |  |  |  | Now: Settings has look/text size/switches but no Devices or delete-with-confirm; Welcome 4 steps built; Widget recoloured, not the drawn ring layout. | see prompt X1 |

## Requirements · States the prototype does not draw

| id | status | code | test | screenshot | note | prototype says |
|---|---|---|---|---|---|---|
| U1 | ❌ |  |  |  | Now: no 'No gym today · next …' line. | see prompt U1 |
| U2 | 🟡 |  |  |  | Now: Body works from phone data when no watch; header wording differs. | see prompt U2 |
| U3 | ❌ |  |  |  | Now: no 'still learning your pace' state for new money data. | see prompt U3 |
| U4 | 🟡 |  |  |  | Now: safe to spend floors at 0 and the month bar turns red; no plain 'over by' line. | see prompt U4 |
| U5 | 🟡 |  |  |  | Now: brain/Coach gives bedtime advice, not gated on an early commitment. | see prompt U5 |
| U6 | 🟡 |  |  |  | Now: Tasks has an empty line; payees, deadlines and others not all covered. | see prompt U6 |

## Board · Main

| id | status | code | test | screenshot | note | prototype says |
|---|---|---|---|---|---|---|
| Main-01 | ❌ |  |  |  |  | component: uses component Frame theme={{theme}} left=BODY left-href={{L.body}} right=TASKS right-href={{L.tasks}} apps-href={{L.drawer}} page={{pageNo}} |
| Main-02 | ❌ |  |  |  |  | text: 12:26 |
| Main-03 | ❌ |  |  |  |  | text: THU 19 NOV · 27° RAIN |
| Main-04 | ❌ |  |  |  |  | control: [link] Settings — opens L.settings |
| Main-05 | ❌ |  |  |  |  | list: repeats over: status |
| Main-06 | ❌ |  |  |  |  | control: [link] {{s.label}} (label: {{s.aria}}) — opens s.href |
| Main-07 | ❌ |  |  |  |  | state: shown when: showCallouts |
| Main-08 | ❌ |  |  |  |  | control: [link] TASKS 2 of 6 (label: Tasks: 2 of 6 done. Open Tasks) — opens L.tasks |
| Main-09 | ❌ |  |  |  |  | control: [link] BODY 7h 11m (label: Body: 7 hours 11 minutes sleep. Open Body) — opens L.body |
| Main-10 | ❌ |  |  |  |  | control: [link] MONEY {{safe}} (label: {{moneyAria}}) — opens L.money |
| Main-11 | ❌ |  |  |  |  | control: [button] {{view.kicker}} {{view.big}} {{view.sub}} (label: {{viewAria}}) — on tap → nextView |
| Main-12 | ❌ |  |  |  |  | state: shown when: showBrief |
| Main-13 | ❌ |  |  |  |  | text: SKYE · MIDDAY · NEXT 17:00 |
| Main-14 | ❌ |  |  |  |  | text: {{brief}} |
| Main-15 | ❌ |  |  |  |  | state: shown when: hasCard |
| Main-16 | ❌ |  |  |  |  | text: {{card.kicker}} |
| Main-17 | ❌ |  |  |  |  | text: {{card.title}} |
| Main-18 | ❌ |  |  |  |  | text: {{card.source}} |
| Main-19 | ❌ |  |  |  |  | state: shown when: card.canAct |
| Main-20 | ❌ |  |  |  |  | control: [button] {{card.action}} — on tap → card.act |
| Main-21 | ❌ |  |  |  |  | control: [button] {{card.closeGlyph}} (label: {{card.closeAria}}) — on tap → dismiss |
| Main-22 | ❌ |  |  |  |  | state: shown when: card.choosing |
| Main-23 | ❌ |  |  |  |  | control: [button] Go to “They GRADUATED with impact” — on tap → pickA |
| Main-24 | ❌ |  |  |  |  | control: [button] Go to “Join us this fellowship” — on tap → pickB |
| Main-25 | ❌ |  |  |  |  | state: shown when: card.done |
| Main-26 | ❌ |  |  |  |  | text: {{card.doneText}} |
| Main-27 | ❌ |  |  |  |  | control: [button] Undo — on tap → undo |
| Main-28 | ❌ |  |  |  |  | state: shown when: card.showWhy |
| Main-29 | ❌ |  |  |  |  | control: [button] {{whyLabel}} — on tap → toggleWhy |
| Main-30 | ❌ |  |  |  |  | state: shown when: whyOpen |
| Main-31 | ❌ |  |  |  |  | text: {{card.why}} |
| Main-32 | ❌ |  |  |  |  | state: shown when: calm |
| Main-33 | ❌ |  |  |  |  | text: UP NEXT |
| Main-34 | ❌ |  |  |  |  | list: repeats over: upNext |
| Main-35 | ❌ |  |  |  |  | control: [link] {{u.time}} {{u.what}} — opens u.href |
| Main-36 | ❌ |  |  |  |  | control: [link] Tell Skye about a change… (label: Tell Skye about a change in your plans) — opens L.tell |
| Main-37 | ❌ |  |  |  |  | list: repeats over: dock |
| Main-38 | ❌ |  |  |  |  | control: [button] {{a.name}} |
| Main-39 | ❌ |  |  |  |  | copy: "At this pace, money runs out Saturday" |
| Main-40 | ❌ |  |  |  |  | copy: "CAP AT 210/DAY" |
| Main-41 | ❌ |  |  |  |  | copy: "COSC 435 · 12 min walk" |
| Main-42 | ❌ |  |  |  |  | copy: "COSC 435 · BSL303" |
| Main-43 | ❌ |  |  |  |  | copy: "Clash solved" |
| Main-44 | ❌ |  |  |  |  | copy: "Daily cap on: KSh 210" |
| Main-45 | ❌ |  |  |  |  | copy: "From M-Pesa · 1,760 of 2,600 spent" |
| Main-46 | ❌ |  |  |  |  | copy: "From your calendar" |
| Main-47 | ❌ |  |  |  |  | copy: "Gym · Upper A · 1 of 6 done" |
| Main-48 | ❌ |  |  |  |  | copy: "I’m still learning your week — day 3 of 7. Clashes and deadlines already work." |
| Main-49 | ❌ |  |  |  |  | copy: "Join us this fellowship" |
| Main-50 | ❌ |  |  |  |  | copy: "Leave 12:48" |
| Main-51 | ❌ |  |  |  |  | copy: "Location: at your hostel since 11:40" |
| Main-52 | ❌ |  |  |  |  | copy: "M3 6h7l2 2h9v11H3z" |
| Main-53 | ❌ |  |  |  |  | copy: "M4 5h16v11H9l-5 4z" |
| Main-54 | ❌ |  |  |  |  | copy: "M4 8h4l2-3h4l2 3h4v11H4zM9 13a3 3 0 1 0 6 0a3 3 0 1 0-6 0" |
| Main-55 | ❌ |  |  |  |  | copy: "M5 4h4l2 5-2.5 1.5a11 11 0 0 0 5 5L15 13l5 2v4h-2A16 16 0 0 1 3 6V4z" |
| Main-56 | ❌ |  |  |  |  | copy: "Money: " |
| Main-57 | ❌ |  |  |  |  | copy: "Next money comes in · loan repays itself" |
| Main-58 | ❌ |  |  |  |  | copy: "Not now" |
| Main-59 | ❌ |  |  |  |  | copy: "P4 deep brain is off. Last ran at 06:10. Skye still works on the phone." |
| Main-60 | ❌ |  |  |  |  | copy: "P4 · OFF" |
| Main-61 | ❌ |  |  |  |  | copy: "PICK ONE" |
| Main-62 | ❌ |  |  |  |  | copy: "Rain on the walk — take an umbrella. Gym after class." |
| Main-63 | ❌ |  |  |  |  | copy: "SKYE IS LEARNING" |
| Main-64 | ❌ |  |  |  |  | copy: "SKYE · MONEY HEADS-UP · 2 OF 2" |
| Main-65 | ❌ |  |  |  |  | copy: "SKYE · NEEDS YOU" |
| Main-66 | ❌ |  |  |  |  | copy: "SKYE · NEEDS YOU · 1 OF 2" |
| Main-67 | ❌ |  |  |  |  | copy: "Skye is learning, day 3 of 7" |
| Main-68 | ❌ |  |  |  |  | copy: "Skye warns you when today passes 210." |
| Main-69 | ❌ |  |  |  |  | copy: "They GRADUATED with impact" |
| Main-70 | ❌ |  |  |  |  | copy: "Today: tasks 2 of 6 done, 68 percent of this week’s budget spent, body goals 64 percent" |
| Main-71 | ❌ |  |  |  |  | copy: "Two events clash at 19:00" |
| Main-72 | ❌ |  |  |  |  | copy: "YOUR BODY" |
| Main-73 | ❌ |  |  |  |  | copy: "YOUR DAY" |
| Main-74 | ❌ |  |  |  |  | copy: "YOUR MONEY" |
| Main-75 | ❌ |  |  |  |  | copy: "You have 840 left for 4 days. At your usual pace Saturday and Sunday would go on a loan." |
| Main-76 | ❌ |  |  |  |  | copy: "Your calendar has two events at 19:00 today. Pick one here — no need to open Tasks." |
| Main-77 | ❌ |  |  |  |  | copy: "You’re clear. Rain on the walk — take an umbrella." |

## Board · Body

| id | status | code | test | screenshot | note | prototype says |
|---|---|---|---|---|---|---|
| Body-01 | ❌ |  |  |  |  | component: uses component Frame theme={{theme}} right=HOME right-href={{L.home}} apps-href={{L.drawer}} page={{pageNo}} |
| Body-02 | ❌ |  |  |  |  | text: BODY |
| Body-03 | ❌ |  |  |  |  | control: [link] {{watchLabel}} (label: {{watchAria}}) — opens L.settings |
| Body-04 | ❌ |  |  |  |  | state: shown when: off |
| Body-05 | ❌ |  |  |  |  | text: BODY IS OFF |
| Body-06 | ❌ |  |  |  |  | text: Let Skye see your steps and sleep |
| Body-07 | ❌ |  |  |  |  | text: Works with your phone alone, or any watch through Health Connect. |
| Body-08 | ❌ |  |  |  |  | control: [link] CONNECT HEALTH CONNECT — opens L.settings |
| Body-09 | ❌ |  |  |  |  | state: shown when: on |
| Body-10 | ❌ |  |  |  |  | text: SKYE |
| Body-11 | ❌ |  |  |  |  | text: Rested, but slept late. |
| Body-12 | ❌ |  |  |  |  | list: repeats over: tiles |
| Body-13 | ❌ |  |  |  |  | control: [button] {{t.label}} {{t.value}} {{t.unit}} {{t.note}} — on tap → t.pick |
| Body-14 | ❌ |  |  |  |  | state: shown when: noWatch |
| Body-15 | ❌ |  |  |  |  | control: [link] HEART + Add a watch — opens L.settings |
| Body-16 | ❌ |  |  |  |  | state: shown when: showChart |
| Body-17 | ❌ |  |  |  |  | text: {{chart.title}} |
| Body-18 | ❌ |  |  |  |  | text: {{chart.side}} |
| Body-19 | ❌ |  |  |  |  | state: shown when: chart.isNight |
| Body-20 | ❌ |  |  |  |  | text: 22:00 |
| Body-21 | ❌ |  |  |  |  | text: ▲ usual 00:40 |
| Body-22 | ❌ |  |  |  |  | text: 10:00 |
| Body-23 | ❌ |  |  |  |  | text: Phone until 02:20 |
| Body-24 | ❌ |  |  |  |  | state: shown when: chart.isBars |
| Body-25 | ❌ |  |  |  |  | state: shown when: chart.barsTitle |
| Body-26 | ❌ |  |  |  |  | text: Last 7 nights |
| Body-27 | ❌ |  |  |  |  | text: {{chart.barsTitle}} |
| Body-28 | ❌ |  |  |  |  | list: repeats over: chart.bars |
| Body-29 | ❌ |  |  |  |  | text: {{b.label}} |
| Body-30 | ❌ |  |  |  |  | state: shown when: chart.isHeart |
| Body-31 | ❌ |  |  |  |  | text: 00:00 |
| Body-32 | ❌ |  |  |  |  | text: - - resting 58 |
| Body-33 | ❌ |  |  |  |  | text: NOW |
| Body-34 | ❌ |  |  |  |  | control: [button] Gym · Upper A · 16:45 {{doneLabel}} {{chev}} — on tap → toggleGym |
| Body-35 | ❌ |  |  |  |  | state: shown when: nudgeOn |
| Body-36 | ❌ |  |  |  |  | text: {{nudge}} |
| Body-37 | ❌ |  |  |  |  | control: [button] {{nudgeLabel}} — on tap → nudgeAct |
| Body-38 | ❌ |  |  |  |  | state: shown when: gymOpen |
| Body-39 | ❌ |  |  |  |  | list: repeats over: ex |
| Body-40 | ❌ |  |  |  |  | control: [button] {{e.mark}} {{e.name}} {{e.reps}} — on tap → e.toggle |
| Body-41 | ❌ |  |  |  |  | copy: "Bench press" |
| Body-42 | ❌ |  |  |  |  | copy: "Bent-over row" |
| Body-43 | ❌ |  |  |  |  | copy: "Bicep curl" |
| Body-44 | ❌ |  |  |  |  | copy: "Body is off" |
| Body-45 | ❌ |  |  |  |  | copy: "Heart today" |
| Body-46 | ❌ |  |  |  |  | copy: "LINKED · 64%" |
| Body-47 | ❌ |  |  |  |  | copy: "Last night" |
| Body-48 | ❌ |  |  |  |  | copy: "Moved to Sat 14:00 · " |
| Body-49 | ❌ |  |  |  |  | copy: "NOT SEEN 2H" |
| Body-50 | ❌ |  |  |  |  | copy: "No watch. Add one in settings" |
| Body-51 | ❌ |  |  |  |  | copy: "PHONE ONLY" |
| Body-52 | ❌ |  |  |  |  | copy: "Shoulder press" |
| Body-53 | ❌ |  |  |  |  | copy: "Skipped twice. Move to Sat 14:00?" |
| Body-54 | ❌ |  |  |  |  | copy: "Steps · 7 days" |
| Body-55 | ❌ |  |  |  |  | copy: "Tricep dips" |
| Body-56 | ❌ |  |  |  |  | copy: "Watch linked, battery 64 percent, synced 3 minutes ago" |
| Body-57 | ❌ |  |  |  |  | copy: "Watch not seen for 2 hours. Open settings" |

## Board · Tasks

| id | status | code | test | screenshot | note | prototype says |
|---|---|---|---|---|---|---|
| Tasks-01 | ❌ |  |  |  |  | component: uses component Frame theme={{theme}} left=HOME left-href={{L.home}} right=MONEY right-href={{L.money}} apps-href={{L.drawer}} page={{pageNo}} |
| Tasks-02 | ❌ |  |  |  |  | text: TASKS |
| Tasks-03 | ❌ |  |  |  |  | text: THU 19 NOV · {{leftLabel}} |
| Tasks-04 | ❌ |  |  |  |  | control: [button] TODAY — on tap → showDay |
| Tasks-05 | ❌ |  |  |  |  | control: [button] WEEK — on tap → showWeek |
| Tasks-06 | ❌ |  |  |  |  | state: shown when: isDay |
| Tasks-07 | ❌ |  |  |  |  | text: SCHEDULE |
| Tasks-08 | ❌ |  |  |  |  | text: 13:00 |
| Tasks-09 | ❌ |  |  |  |  | text: COSC 435 |
| Tasks-10 | ❌ |  |  |  |  | text: · BSL303 |
| Tasks-11 | ❌ |  |  |  |  | text: in 33 min |
| Tasks-12 | ❌ |  |  |  |  | control: [link] 16:45 Gym · Upper A 1/6 › — opens L.body |
| Tasks-13 | ❌ |  |  |  |  | text: 19:00 |
| Tasks-14 | ❌ |  |  |  |  | text: {{clashTitle}} |
| Tasks-15 | ❌ |  |  |  |  | state: shown when: clashDone |
| Tasks-16 | ❌ |  |  |  |  | control: [button] Undo — on tap → undoClash |
| Tasks-17 | ❌ |  |  |  |  | state: shown when: clashOpen |
| Tasks-18 | ❌ |  |  |  |  | control: [button] Graduation — on tap → pickA |
| Tasks-19 | ❌ |  |  |  |  | control: [button] Fellowship — on tap → pickB |
| Tasks-20 | ❌ |  |  |  |  | text: TO DO |
| Tasks-21 | ❌ |  |  |  |  | list: repeats over: todos |
| Tasks-22 | ❌ |  |  |  |  | control: [button] {{t.mark}} (label: {{t.aria}}) — on tap → t.tick |
| Tasks-23 | ❌ |  |  |  |  | text: {{t.unit}} |
| Tasks-24 | ❌ |  |  |  |  | text: {{t.title}} |
| Tasks-25 | ❌ |  |  |  |  | text: {{t.due}} |
| Tasks-26 | ❌ |  |  |  |  | state: shown when: adding |
| Tasks-27 | ❌ |  |  |  |  | text: + |
| Tasks-28 | ❌ |  |  |  |  | control: [input] New task |
| Tasks-29 | ❌ |  |  |  |  | state: shown when: notAdding |
| Tasks-30 | ❌ |  |  |  |  | control: [button] + Add task — on tap → startAdd |
| Tasks-31 | ❌ |  |  |  |  | state: shown when: isWeek |
| Tasks-32 | ❌ |  |  |  |  | list: repeats over: week |
| Tasks-33 | ❌ |  |  |  |  | list: repeats over: d.dots |
| Tasks-34 | ❌ |  |  |  |  | state: shown when: d.on |
| Tasks-35 | ❌ |  |  |  |  | list: repeats over: d.items |
| Tasks-36 | ❌ |  |  |  |  | control: [button] {{d.day}} {{d.sum}} {{i}} — on tap → d.pick |
| Tasks-37 | ❌ |  |  |  |  | text: ANYTIME |
| Tasks-38 | ❌ |  |  |  |  | list: repeats over: anytime |
| Tasks-39 | ❌ |  |  |  |  | control: [button] {{t.mark}} (label: {{t.aria}}) — on tap → t.tick |
| Tasks-40 | ❌ |  |  |  |  | text: {{t.unit}} |
| Tasks-41 | ❌ |  |  |  |  | text: {{t.title}} |
| Tasks-42 | ❌ |  |  |  |  | text: {{t.due}} |
| Tasks-43 | ❌ |  |  |  |  | state: shown when: checkOpen |
| Tasks-44 | ❌ |  |  |  |  | text: SKYE · CHECK-IN |
| Tasks-45 | ❌ |  |  |  |  | text: Yesterday's COSC 434 block — done? |
| Tasks-46 | ❌ |  |  |  |  | control: [button] Yes — on tap → chkYes |
| Tasks-47 | ❌ |  |  |  |  | control: [button] Partly — on tap → chkPart |
| Tasks-48 | ❌ |  |  |  |  | control: [button] No — on tap → chkNo |
| Tasks-49 | ❌ |  |  |  |  | state: shown when: planOpen |
| Tasks-50 | ❌ |  |  |  |  | text: SKYE · COSC 428 DUE THU 26 |
| Tasks-51 | ❌ |  |  |  |  | text: Needs ~4 h. Block Fri 10–12 and Sun 15–17? |
| Tasks-52 | ❌ |  |  |  |  | control: [button] ADD BOTH — on tap → addPlan |
| Tasks-53 | ❌ |  |  |  |  | control: [button] Not now — on tap → closePlan |
| Tasks-54 | ❌ |  |  |  |  | state: shown when: planDone |
| Tasks-55 | ❌ |  |  |  |  | text: {{planMsg}} |
| Tasks-56 | ❌ |  |  |  |  | control: [button] Undo — on tap → undoPlan |
| Tasks-57 | ❌ |  |  |  |  | copy: "AT NAIVAS" |
| Tasks-58 | ❌ |  |  |  |  | copy: "Added Fri 10–12 and Sun 15–17" |
| Tasks-59 | ❌ |  |  |  |  | copy: "BY 13:00" |
| Tasks-60 | ❌ |  |  |  |  | copy: "Buy a charger" |
| Tasks-61 | ❌ |  |  |  |  | copy: "COSC 428 due" |
| Tasks-62 | ❌ |  |  |  |  | copy: "COSC 434 due" |
| Tasks-63 | ❌ |  |  |  |  | copy: "COSC 435" |
| Tasks-64 | ❌ |  |  |  |  | copy: "COSC 482" |
| Tasks-65 | ❌ |  |  |  |  | copy: "Church 10:00" |
| Tasks-66 | ❌ |  |  |  |  | copy: "Class · gym · clash" |
| Tasks-67 | ❌ |  |  |  |  | copy: "Due: COSC 428 assignment" |
| Tasks-68 | ❌ |  |  |  |  | copy: "Due: COSC 434 assignment" |
| Tasks-69 | ❌ |  |  |  |  | copy: "GDG Core Team 10:00" |
| Tasks-70 | ❌ |  |  |  |  | copy: "Good day for COSC 428" |
| Tasks-71 | ❌ |  |  |  |  | copy: "Group work" |
| Tasks-72 | ❌ |  |  |  |  | copy: "Mark done: " |
| Tasks-73 | ❌ |  |  |  |  | copy: "Mark not done: " |
| Tasks-74 | ❌ |  |  |  |  | copy: "NO DATE" |
| Tasks-75 | ❌ |  |  |  |  | copy: "Okay, not today." |
| Tasks-76 | ❌ |  |  |  |  | copy: "Print lab notes" |
| Tasks-77 | ❌ |  |  |  |  | copy: "Send GDG slides" |
| Tasks-78 | ❌ |  |  |  |  | copy: "Two events clash — pick one" |

## Board · Money

| id | status | code | test | screenshot | note | prototype says |
|---|---|---|---|---|---|---|
| Money-01 | ❌ |  |  |  |  | component: uses component Frame theme={{theme}} left=TASKS left-href={{L.tasks}} apps-href={{L.drawer}} page={{pageNo}} |
| Money-02 | ❌ |  |  |  |  | text: MONEY |
| Money-03 | ❌ |  |  |  |  | text: NEXT MONEY · FRI |
| Money-04 | ❌ |  |  |  |  | state: shown when: on |
| Money-05 | ❌ |  |  |  |  | control: [button] OVERVIEW — on tap → showO |
| Money-06 | ❌ |  |  |  |  | control: [button] ACTIVITY — on tap → showA |
| Money-07 | ❌ |  |  |  |  | state: shown when: off |
| Money-08 | ❌ |  |  |  |  | text: MONEY IS OFF |
| Money-09 | ❌ |  |  |  |  | text: Skye can't see your money yet |
| Money-10 | ❌ |  |  |  |  | text: Turn on money notifications and Skye works out what is safe to spend each day — from M-Pesa and bank alerts, on this phone. |
| Money-11 | ❌ |  |  |  |  | text: ✓ |
| Money-12 | ❌ |  |  |  |  | text: Reads only money alerts you allow |
| Money-13 | ❌ |  |  |  |  | text: ✓ |
| Money-14 | ❌ |  |  |  |  | text: Never your PIN, chats or SMS inbox |
| Money-15 | ❌ |  |  |  |  | text: ✓ |
| Money-16 | ❌ |  |  |  |  | text: Nothing leaves this phone |
| Money-17 | ❌ |  |  |  |  | control: [link] TURN ON MONEY — opens L.settings |
| Money-18 | ❌ |  |  |  |  | control: [link] Only use cash? Tell Skye what you spend instead — opens L.tell |
| Money-19 | ❌ |  |  |  |  | state: shown when: showOverview |
| Money-20 | ❌ |  |  |  |  | text: SAFE TO SPEND TODAY |
| Money-21 | ❌ |  |  |  |  | text: {{safe}} |
| Money-22 | ❌ |  |  |  |  | text: / 370 TARGET |
| Money-23 | ❌ |  |  |  |  | control: [button] {{howLabel}} — on tap → toggleHow |
| Money-24 | ❌ |  |  |  |  | state: shown when: how |
| Money-25 | ❌ |  |  |  |  | text: What is left of your weekly budget, minus anything set aside, split over the 4 days left (today included). Savings and money you moved don't count as spending. A loan that repays itself is taken off your next money, not today's. |
| Money-26 | ❌ |  |  |  |  | text: M-Pesa |
| Money-27 | ❌ |  |  |  |  | text: 1,240 |
| Money-28 | ❌ |  |  |  |  | text: Loan · auto-repays |
| Money-29 | ❌ |  |  |  |  | text: 300 |
| Money-30 | ❌ |  |  |  |  | text: Saved |
| Money-31 | ❌ |  |  |  |  | text: +500 |
| Money-32 | ❌ |  |  |  |  | control: [link] This week 1,760 of 2,600 ✎ Runs out Saturday at this pace. (label: This week: 1,760 of 2,600 spent. Tap to change your budget) — opens L.setup |
| Money-33 | ❌ |  |  |  |  | list: repeats over: week |
| Money-34 | ❌ |  |  |  |  | text: {{d.l}} |
| Money-35 | ❌ |  |  |  |  | text: COMING UP & SAVINGS |
| Money-36 | ❌ |  |  |  |  | text: Data bundle |
| Money-37 | ❌ |  |  |  |  | text: · Mon 23 |
| Money-38 | ❌ |  |  |  |  | text: ~250 |
| Money-39 | ❌ |  |  |  |  | text: Loan auto-repay |
| Money-40 | ❌ |  |  |  |  | text: · Fri |
| Money-41 | ❌ |  |  |  |  | text: −300 |
| Money-42 | ❌ |  |  |  |  | text: M-Shwari |
| Money-43 | ❌ |  |  |  |  | text: · +500 Tue |
| Money-44 | ❌ |  |  |  |  | text: 6,200 |
| Money-45 | ❌ |  |  |  |  | state: shown when: showActivity |
| Money-46 | ❌ |  |  |  |  | state: shown when: needAnswer |
| Money-47 | ❌ |  |  |  |  | text: SKYE · ASKED ONCE, REMEMBERED |
| Money-48 | ❌ |  |  |  |  | text: You sent |
| Money-49 | ❌ |  |  |  |  | text: K. Kamau |
| Money-50 | ❌ |  |  |  |  | text: money twice this week. Is that spending, or moving money? |
| Money-51 | ❌ |  |  |  |  | control: [button] Spending — on tap → ansSpend |
| Money-52 | ❌ |  |  |  |  | control: [button] Moving money — on tap → ansMove |
| Money-53 | ❌ |  |  |  |  | text: WHO YOU PAY · THIS WEEK |
| Money-54 | ❌ |  |  |  |  | list: repeats over: payees |
| Money-55 | ❌ |  |  |  |  | text: {{p.name}} |
| Money-56 | ❌ |  |  |  |  | text: {{p.meta}} |
| Money-57 | ❌ |  |  |  |  | text: {{p.amt}} |
| Money-58 | ❌ |  |  |  |  | list: repeats over: groups |
| Money-59 | ❌ |  |  |  |  | text: {{g.day}} |
| Money-60 | ❌ |  |  |  |  | text: {{g.net}} |
| Money-61 | ❌ |  |  |  |  | list: repeats over: g.rows |
| Money-62 | ❌ |  |  |  |  | text: {{r.name}} |
| Money-63 | ❌ |  |  |  |  | text: {{r.meta}} |
| Money-64 | ❌ |  |  |  |  | text: {{r.amt}} |
| Money-65 | ❌ |  |  |  |  | state: shown when: tipOpen |
| Money-66 | ❌ |  |  |  |  | text: SKYE |
| Money-67 | ❌ |  |  |  |  | text: Set aside 250 for Monday's data? |
| Money-68 | ❌ |  |  |  |  | control: [button] SET ASIDE — on tap → doSet |
| Money-69 | ❌ |  |  |  |  | state: shown when: tipDone |
| Money-70 | ❌ |  |  |  |  | text: 250 set aside. Safe to spend is now KSh 190. |
| Money-71 | ❌ |  |  |  |  | control: [button] Undo — on tap → undoSet |
| Money-72 | ❌ |  |  |  |  | copy: "Campus Cafeteria" |
| Money-73 | ❌ |  |  |  |  | copy: "Data · 08:15" |
| Money-74 | ❌ |  |  |  |  | copy: "Hide how" |
| Money-75 | ❌ |  |  |  |  | copy: "How does Skye know?" |
| Money-76 | ❌ |  |  |  |  | copy: "Jane W." |
| Money-77 | ❌ |  |  |  |  | copy: "K. Kamau" |
| Money-78 | ❌ |  |  |  |  | copy: "KSh 190" |
| Money-79 | ❌ |  |  |  |  | copy: "KSh 210" |
| Money-80 | ❌ |  |  |  |  | copy: "Pochi la Biashara · 09:40" |
| Money-81 | ❌ |  |  |  |  | copy: "Pochi la Biashara · 6 times · usually evenings" |
| Money-82 | ❌ |  |  |  |  | copy: "Savings · not spending" |
| Money-83 | ❌ |  |  |  |  | copy: "Sent · 2 times" |
| Money-84 | ❌ |  |  |  |  | copy: "Sent · Skye will ask" |
| Money-85 | ❌ |  |  |  |  | copy: "Sent · moving money" |
| Money-86 | ❌ |  |  |  |  | copy: "Sent · moving money, not counted" |
| Money-87 | ❌ |  |  |  |  | copy: "Sent · spending" |
| Money-88 | ❌ |  |  |  |  | copy: "TODAY · THU 19" |
| Money-89 | ❌ |  |  |  |  | copy: "Till · 12:05" |
| Money-90 | ❌ |  |  |  |  | copy: "Till · 3 times · around lunch" |

## Board · MoneySetup

| id | status | code | test | screenshot | note | prototype says |
|---|---|---|---|---|---|---|
| MoneySetup-01 | ❌ |  |  |  |  | component: uses component Frame theme={{theme}} page={{noPage}} |
| MoneySetup-02 | ❌ |  |  |  |  | text: YOUR MONEY, YOUR WAY |
| MoneySetup-03 | ❌ |  |  |  |  | text: You set it. Skye only suggests changes later. |
| MoneySetup-04 | ❌ |  |  |  |  | control: [link] Close — opens L.money |
| MoneySetup-05 | ❌ |  |  |  |  | text: 1 · HOW OFTEN DO YOU GET MONEY? |
| MoneySetup-06 | ❌ |  |  |  |  | list: repeats over: periods |
| MoneySetup-07 | ❌ |  |  |  |  | control: [button] {{p.label}} — on tap → p.pick |
| MoneySetup-08 | ❌ |  |  |  |  | text: 2 · {{budgetQ}} |
| MoneySetup-09 | ❌ |  |  |  |  | control: [button] − (label: Less) — on tap → less |
| MoneySetup-10 | ❌ |  |  |  |  | text: KSh {{budget}} |
| MoneySetup-11 | ❌ |  |  |  |  | control: [button] + (label: More) — on tap → more |
| MoneySetup-12 | ❌ |  |  |  |  | list: repeats over: quick |
| MoneySetup-13 | ❌ |  |  |  |  | control: [button] {{q.label}} — on tap → q.pick |
| MoneySetup-14 | ❌ |  |  |  |  | text: 3 · DAILY TARGET |
| MoneySetup-15 | ❌ |  |  |  |  | text: About |
| MoneySetup-16 | ❌ |  |  |  |  | text: KSh {{daily}} |
| MoneySetup-17 | ❌ |  |  |  |  | text: a day{{dailyNote}} |
| MoneySetup-18 | ❌ |  |  |  |  | control: [button] − (label: Lower daily target) — on tap → dLess |
| MoneySetup-19 | ❌ |  |  |  |  | control: [button] + (label: Raise daily target) — on tap → dMore |
| MoneySetup-20 | ❌ |  |  |  |  | text: SAVINGS · AUTOMATIC |
| MoneySetup-21 | ❌ |  |  |  |  | text: Saving to M-Shwari, KCB M-Pesa, Lock Savings or your bank? Skye spots it from the confirmation message and keeps it out of spending. |
| MoneySetup-22 | ❌ |  |  |  |  | text: Save through a person, chama or SACCO? Skye asks once the first time it sees it. |
| MoneySetup-23 | ❌ |  |  |  |  | control: [link] START TRACKING — opens L.money |
| MoneySetup-24 | ❌ |  |  |  |  | copy: "Every 2 weeks" |
| MoneySetup-25 | ❌ |  |  |  |  | copy: "HOW MUCH PER WEEK, ROUGHLY?" |
| MoneySetup-26 | ❌ |  |  |  |  | copy: "HOW MUCH TO SPEND EACH " |
| MoneySetup-27 | ❌ |  |  |  |  | copy: "It varies" |

## Board · AppDrawer

| id | status | code | test | screenshot | note | prototype says |
|---|---|---|---|---|---|---|
| AppDrawer-01 | ❌ |  |  |  |  | control: [input] Search apps |
| AppDrawer-02 | ❌ |  |  |  |  | control: [button] App options — on tap → toggleMenu |
| AppDrawer-03 | ❌ |  |  |  |  | state: shown when: menuOpen |
| AppDrawer-04 | ❌ |  |  |  |  | list: repeats over: menu |
| AppDrawer-05 | ❌ |  |  |  |  | control: [button] {{m.label}} — on tap → m.pick |
| AppDrawer-06 | ❌ |  |  |  |  | list: repeats over: pages |
| AppDrawer-07 | ❌ |  |  |  |  | list: repeats over: p.apps |
| AppDrawer-08 | ❌ |  |  |  |  | control: [button] {{a.glyph}} {{a.name}} (label: {{a.name}}) |
| AppDrawer-09 | ❌ |  |  |  |  | state: shown when: noMatch |
| AppDrawer-10 | ❌ |  |  |  |  | text: No app called “{{query}}” |
| AppDrawer-11 | ❌ |  |  |  |  | list: repeats over: dots |
| AppDrawer-12 | ❌ |  |  |  |  | control: [button] {{d.aria}} — on tap → d.pick |
| AppDrawer-13 | ❌ |  |  |  |  | copy: "Hide apps" |
| AppDrawer-14 | ❌ |  |  |  |  | copy: "KCB M-Pesa" |
| AppDrawer-15 | ❌ |  |  |  |  | copy: "Most used" |
| AppDrawer-16 | ❌ |  |  |  |  | copy: "Play Store" |

## Board · TellSkye

| id | status | code | test | screenshot | note | prototype says |
|---|---|---|---|---|---|---|
| TellSkye-01 | ❌ |  |  |  |  | component: uses component Frame theme={{theme}} page={{noPage}} |
| TellSkye-02 | ❌ |  |  |  |  | text: TELL SKYE |
| TellSkye-03 | ❌ |  |  |  |  | text: A change in plans? Say it once. Skye shows you what it will do first. |
| TellSkye-04 | ❌ |  |  |  |  | control: [link] Close and go home — opens L.home |
| TellSkye-05 | ❌ |  |  |  |  | control: [input] Tell Skye about a change |
| TellSkye-06 | ❌ |  |  |  |  | state: shown when: idle |
| TellSkye-07 | ❌ |  |  |  |  | text: TRY ONE |
| TellSkye-08 | ❌ |  |  |  |  | list: repeats over: asks |
| TellSkye-09 | ❌ |  |  |  |  | control: [button] “{{a.said}}” › — on tap → a.pick |
| TellSkye-10 | ❌ |  |  |  |  | text: You can also share a screenshot or photo to Skye — a timetable, a poster, a receipt. Skye reads it on this phone and asks before saving anything. |
| TellSkye-11 | ❌ |  |  |  |  | state: shown when: asked |
| TellSkye-12 | ❌ |  |  |  |  | text: {{cur.said}} |
| TellSkye-13 | ❌ |  |  |  |  | state: shown when: pending |
| TellSkye-14 | ❌ |  |  |  |  | text: SKYE WILL |
| TellSkye-15 | ❌ |  |  |  |  | list: repeats over: cur.will |
| TellSkye-16 | ❌ |  |  |  |  | text: {{w}} |
| TellSkye-17 | ❌ |  |  |  |  | control: [button] CONFIRM — on tap → confirm |
| TellSkye-18 | ❌ |  |  |  |  | control: [button] Not now — on tap → reset |
| TellSkye-19 | ❌ |  |  |  |  | state: shown when: done |
| TellSkye-20 | ❌ |  |  |  |  | text: {{cur.doneText}} |
| TellSkye-21 | ❌ |  |  |  |  | control: [button] Undo — on tap → undo |
| TellSkye-22 | ❌ |  |  |  |  | control: [button] Tell Skye something else — on tap → reset |
| TellSkye-23 | ❌ |  |  |  |  | text: Understood on this phone. Nothing is uploaded. |
| TellSkye-24 | ❌ |  |  |  |  | copy: "Buy a charger when I\u2019m at Naivas" |
| TellSkye-25 | ❌ |  |  |  |  | copy: "COSC 435 moved to 2pm" |
| TellSkye-26 | ❌ |  |  |  |  | copy: "Clash solved" |
| TellSkye-27 | ❌ |  |  |  |  | copy: "Class and gym moved" |
| TellSkye-28 | ❌ |  |  |  |  | copy: "Errand saved for Naivas" |
| TellSkye-29 | ❌ |  |  |  |  | copy: "Keep it on your list until then" |
| TellSkye-30 | ❌ |  |  |  |  | copy: "Keep “They GRADUATED with impact” at 19:00" |
| TellSkye-31 | ❌ |  |  |  |  | copy: "Mark “Join us this fellowship” as not going — the 19:00 clash is solved" |
| TellSkye-32 | ❌ |  |  |  |  | copy: "Move COSC 435 to 14:00–17:00 today" |
| TellSkye-33 | ❌ |  |  |  |  | copy: "Move Gym · Upper A from 16:45 to 17:30" |
| TellSkye-34 | ❌ |  |  |  |  | copy: "Not going to the fellowship tonight" |
| TellSkye-35 | ❌ |  |  |  |  | copy: "Remind you the moment you arrive at Naivas" |

## Board · Settings

| id | status | code | test | screenshot | note | prototype says |
|---|---|---|---|---|---|---|
| Settings-01 | ❌ |  |  |  |  | component: uses component Frame theme={{theme}} page={{noPage}} |
| Settings-02 | ❌ |  |  |  |  | text: SETTINGS |
| Settings-03 | ❌ |  |  |  |  | control: [link] Close settings and go home — opens L.home |
| Settings-04 | ❌ |  |  |  |  | text: LOOK |
| Settings-05 | ❌ |  |  |  |  | control: [link] Light — opens Settings.dc.html |
| Settings-06 | ❌ |  |  |  |  | control: [link] Dark — opens SettingsDark.dc.html |
| Settings-07 | ❌ |  |  |  |  | control: [button] Match phone — on tap → toggleAuto |
| Settings-08 | ❌ |  |  |  |  | text: TEXT SIZE |
| Settings-09 | ❌ |  |  |  |  | text: {{sizeLabel}} |
| Settings-10 | ❌ |  |  |  |  | list: repeats over: sizes |
| Settings-11 | ❌ |  |  |  |  | control: [button] A (label: {{s.aria}}) — on tap → s.pick |
| Settings-12 | ❌ |  |  |  |  | text: SKYE HELPS WITH |
| Settings-13 | ❌ |  |  |  |  | list: repeats over: helpers |
| Settings-14 | ❌ |  |  |  |  | control: [button] {{r.label}} {{r.sub}} — on tap → r.toggle |
| Settings-15 | ❌ |  |  |  |  | text: DEVICES |
| Settings-16 | ❌ |  |  |  |  | text: Any watch, through Health Connect |
| Settings-17 | ❌ |  |  |  |  | text: {{watchSub}} |
| Settings-18 | ❌ |  |  |  |  | control: [button] {{watchLabel}} — on tap → toggleWatch |
| Settings-19 | ❌ |  |  |  |  | text: P4 · home PC brain |
| Settings-20 | ❌ |  |  |  |  | text: {{p4Sub}} |
| Settings-21 | ❌ |  |  |  |  | text: {{p4Label}} |
| Settings-22 | ❌ |  |  |  |  | text: Optional. When you switch the PC on, the P4 reads and thinks deeper; Skye keeps working on the phone when it is off. |
| Settings-23 | ❌ |  |  |  |  | text: PRIVACY · STAYS ON THIS PHONE |
| Settings-24 | ❌ |  |  |  |  | list: repeats over: perms |
| Settings-25 | ❌ |  |  |  |  | control: [button] {{r.label}} {{r.sub}} — on tap → r.toggle |
| Settings-26 | ❌ |  |  |  |  | state: shown when: askDelete |
| Settings-27 | ❌ |  |  |  |  | text: Delete everything Skye knows? |
| Settings-28 | ❌ |  |  |  |  | text: Your calendar and messages stay. Skye's learning, budgets and history on this phone are erased. This can't be undone. |
| Settings-29 | ❌ |  |  |  |  | control: [button] DELETE — on tap → doDelete |
| Settings-30 | ❌ |  |  |  |  | control: [button] Cancel — on tap → cancelDelete |
| Settings-31 | ❌ |  |  |  |  | state: shown when: showDelete |
| Settings-32 | ❌ |  |  |  |  | control: [button] Delete everything Skye knows — on tap → startDelete |
| Settings-33 | ❌ |  |  |  |  | state: shown when: deleted |
| Settings-34 | ❌ |  |  |  |  | text: Done. Skye starts learning again from today. |
| Settings-35 | ❌ |  |  |  |  | copy: "Classes, clashes and deadlines" |
| Settings-36 | ❌ |  |  |  |  | copy: "From your phone or watch" |
| Settings-37 | ❌ |  |  |  |  | copy: "Home, campus, gym — never uploaded" |
| Settings-38 | ❌ |  |  |  |  | copy: "Last ran 06:10 · read 38 messages · runs when you switch it on" |
| Settings-39 | ❌ |  |  |  |  | copy: "Linked · synced 3 min ago" |
| Settings-40 | ❌ |  |  |  |  | copy: "M-Pesa and bank alerts, read on this phone" |
| Settings-41 | ❌ |  |  |  |  | copy: "Money notifications" |
| Settings-42 | ❌ |  |  |  |  | copy: "Not connected · adds sleep and heart rate" |
| Settings-43 | ❌ |  |  |  |  | copy: "Off hides the Body page" |
| Settings-44 | ❌ |  |  |  |  | copy: "Off hides the Money page" |
| Settings-45 | ❌ |  |  |  |  | copy: "Off hides the Tasks page" |
| Settings-46 | ❌ |  |  |  |  | copy: "Steps & sleep" |

## Board · Welcome

| id | status | code | test | screenshot | note | prototype says |
|---|---|---|---|---|---|---|
| Welcome-01 | ❌ |  |  |  |  | component: uses component Frame theme={{theme}} page={{noPage}} |
| Welcome-02 | ❌ |  |  |  |  | state: shown when: canBack |
| Welcome-03 | ❌ |  |  |  |  | control: [button] Back — on tap → back |
| Welcome-04 | ❌ |  |  |  |  | state: shown when: noBack |
| Welcome-05 | ❌ |  |  |  |  | text: {{stepLabel}} |
| Welcome-06 | ❌ |  |  |  |  | control: [link] Skip — opens L.home |
| Welcome-07 | ❌ |  |  |  |  | state: shown when: s0 |
| Welcome-08 | ❌ |  |  |  |  | text: SKYE |
| Welcome-09 | ❌ |  |  |  |  | text: Hi, I'm Skye. |
| Welcome-10 | ❌ |  |  |  |  | text: I learn your day, your money and your body from this phone — then tell you only what matters. |
| Welcome-11 | ❌ |  |  |  |  | text: Warns you before plans clash |
| Welcome-12 | ❌ |  |  |  |  | text: Shows what is safe to spend |
| Welcome-13 | ❌ |  |  |  |  | text: Tracks sleep and steps |
| Welcome-14 | ❌ |  |  |  |  | text: The first week I mostly watch and learn. |
| Welcome-15 | ❌ |  |  |  |  | state: shown when: s1 |
| Welcome-16 | ❌ |  |  |  |  | text: What should Skye help with? |
| Welcome-17 | ❌ |  |  |  |  | text: Start small. Turn the rest on any time in Settings. |
| Welcome-18 | ❌ |  |  |  |  | list: repeats over: helpers |
| Welcome-19 | ❌ |  |  |  |  | control: [button] {{h.title}} {{h.desc}} {{h.mark}} — on tap → h.toggle |
| Welcome-20 | ❌ |  |  |  |  | state: shown when: none |
| Welcome-21 | ❌ |  |  |  |  | text: Pick at least one to continue. |
| Welcome-22 | ❌ |  |  |  |  | state: shown when: s2 |
| Welcome-23 | ❌ |  |  |  |  | text: Your data stays on this phone |
| Welcome-24 | ❌ |  |  |  |  | text: ✓ |
| Welcome-25 | ❌ |  |  |  |  | text: Messages are read here and never uploaded. |
| Welcome-26 | ❌ |  |  |  |  | text: ✓ |
| Welcome-27 | ❌ |  |  |  |  | text: No ads. Your data is never sold. |
| Welcome-28 | ❌ |  |  |  |  | text: ✓ |
| Welcome-29 | ❌ |  |  |  |  | text: Turn anything off, or delete it all, in Settings. |
| Welcome-30 | ❌ |  |  |  |  | text: SKYE WILL ASK FOR |
| Welcome-31 | ❌ |  |  |  |  | list: repeats over: perms |
| Welcome-32 | ❌ |  |  |  |  | text: {{p}} |
| Welcome-33 | ❌ |  |  |  |  | state: shown when: s3 |
| Welcome-34 | ❌ |  |  |  |  | text: How should Skye show up? |
| Welcome-35 | ❌ |  |  |  |  | list: repeats over: places |
| Welcome-36 | ❌ |  |  |  |  | control: [button] {{m.title}} {{m.desc}} — on tap → m.pick |
| Welcome-37 | ❌ |  |  |  |  | text: LOOK |
| Welcome-38 | ❌ |  |  |  |  | list: repeats over: looks |
| Welcome-39 | ❌ |  |  |  |  | control: [button] {{l.label}} — on tap → l.pick |
| Welcome-40 | ❌ |  |  |  |  | state: shown when: notLast |
| Welcome-41 | ❌ |  |  |  |  | control: [button] {{primaryLabel}} — on tap → next |
| Welcome-42 | ❌ |  |  |  |  | state: shown when: isLast |
| Welcome-43 | ❌ |  |  |  |  | control: [link] START USING SKYE — opens startHref |
| Welcome-44 | ❌ |  |  |  |  | state: shown when: s2 |
| Welcome-45 | ❌ |  |  |  |  | control: [button] Not now — on tap → next |
| Welcome-46 | ❌ |  |  |  |  | copy: "ALLOW AND CONTINUE" |
| Welcome-47 | ❌ |  |  |  |  | copy: "GET STARTED" |
| Welcome-48 | ❌ |  |  |  |  | copy: "Health Connect" |
| Welcome-49 | ❌ |  |  |  |  | copy: "Just a widget" |
| Welcome-50 | ❌ |  |  |  |  | copy: "Keep your home screen. Add Skye as one widget." |
| Welcome-51 | ❌ |  |  |  |  | copy: "Match phone" |
| Welcome-52 | ❌ |  |  |  |  | copy: "Money notifications" |
| Welcome-53 | ❌ |  |  |  |  | copy: "Reads M-Pesa notifications on this phone. Shows what is safe to spend." |
| Welcome-54 | ❌ |  |  |  |  | copy: "Reads your calendar. Warns about clashes and deadlines." |
| Welcome-55 | ❌ |  |  |  |  | copy: "Replaces your home screen. Everything Skye knows meets on Home." |
| Welcome-56 | ❌ |  |  |  |  | copy: "Skye home screen (recommended)" |
| Welcome-57 | ❌ |  |  |  |  | copy: "Steps and sleep from your phone or any watch." |
| Welcome-58 | ❌ |  |  |  |  | copy: "Tasks & classes" |
| Welcome-59 | ❌ |  |  |  |  | copy: "Usage access" |

## Board · LockScreen

| id | status | code | test | screenshot | note | prototype says |
|---|---|---|---|---|---|---|
| LockScreen-01 | ❌ |  |  |  |  | component: uses component Frame theme={{theme}} page={{noPage}} |
| LockScreen-02 | ❌ |  |  |  |  | text: 12:50 |
| LockScreen-03 | ❌ |  |  |  |  | text: Thursday 19 November · 27° rain |
| LockScreen-04 | ❌ |  |  |  |  | text: CLASS MODE 13:00–16:00 · CALLS WILL BUZZ |
| LockScreen-05 | ❌ |  |  |  |  | text: SKYE · NOW |
| LockScreen-06 | ❌ |  |  |  |  | text: TIME-SENSITIVE |
| LockScreen-07 | ❌ |  |  |  |  | text: {{n1.title}} |
| LockScreen-08 | ❌ |  |  |  |  | text: {{n1.text}} |
| LockScreen-09 | ❌ |  |  |  |  | state: shown when: n1.open |
| LockScreen-10 | ❌ |  |  |  |  | control: [button] ON MY WAY — on tap → go |
| LockScreen-11 | ❌ |  |  |  |  | control: [button] SKIPPING TODAY — on tap → skip |
| LockScreen-12 | ❌ |  |  |  |  | state: shown when: n1.closed |
| LockScreen-13 | ❌ |  |  |  |  | control: [button] Undo — on tap → undo1 |
| LockScreen-14 | ❌ |  |  |  |  | text: SKYE · 4 MIN AGO |
| LockScreen-15 | ❌ |  |  |  |  | text: {{n2.title}} |
| LockScreen-16 | ❌ |  |  |  |  | text: {{n2.text}} |
| LockScreen-17 | ❌ |  |  |  |  | state: shown when: n2.open |
| LockScreen-18 | ❌ |  |  |  |  | control: [button] UPDATE MY WEEK — on tap → upd |
| LockScreen-19 | ❌ |  |  |  |  | control: [button] NOT MINE — on tap → ign |
| LockScreen-20 | ❌ |  |  |  |  | state: shown when: n2.closed |
| LockScreen-21 | ❌ |  |  |  |  | control: [button] Undo — on tap → undo2 |
| LockScreen-22 | ❌ |  |  |  |  | text: Money heads-up |
| LockScreen-23 | ❌ |  |  |  |  | text: Near this week's limit · unlock to see |
| LockScreen-24 | ❌ |  |  |  |  | text: 1 more held until after class — not urgent |
| LockScreen-25 | ❌ |  |  |  |  | copy: "COSC 428 due date changed?" |
| LockScreen-26 | ❌ |  |  |  |  | copy: "COSC 428 moved to Fri 27" |
| LockScreen-27 | ❌ |  |  |  |  | copy: "COSC 435 · 13:00 · BSL303 · it’s raining" |
| LockScreen-28 | ❌ |  |  |  |  | copy: "Class group: “deadline moved to Friday 27th”" |
| LockScreen-29 | ❌ |  |  |  |  | copy: "Class mode turns on at 13:00." |
| LockScreen-30 | ❌ |  |  |  |  | copy: "Got it — see you at BSL303" |
| LockScreen-31 | ❌ |  |  |  |  | copy: "Ignored. Skye will learn from this." |
| LockScreen-32 | ❌ |  |  |  |  | copy: "Leave in 10 min" |
| LockScreen-33 | ❌ |  |  |  |  | copy: "Skipped. No more reminders." |
| LockScreen-34 | ❌ |  |  |  |  | copy: "Skye marks COSC 435 as skipped today." |
| LockScreen-35 | ❌ |  |  |  |  | copy: "Your study blocks still fit." |
| LockScreen-36 | ❌ |  |  |  |  | copy: "Your week stays as it was." |

## Board · Widget

| id | status | code | test | screenshot | note | prototype says |
|---|---|---|---|---|---|---|
| Widget-01 | ❌ |  |  |  |  | text: 12:26 |
| Widget-02 | ❌ |  |  |  |  | text: Thursday, 19 November |
| Widget-03 | ❌ |  |  |  |  | control: [link] SKYE · YOUR DAY Free for 33 min COSC 435 at 13:00 · BSL303 KSh 210 safe to spend today Two events clash at 19:00 PICK (label: Open Skye) — opens L.home |
| Widget-04 | ❌ |  |  |  |  | list: repeats over: apps |
| Widget-05 | ❌ |  |  |  |  | text: {{a.g}} |
| Widget-06 | ❌ |  |  |  |  | text: {{a.n}} |
| Widget-07 | ❌ |  |  |  |  | list: repeats over: dock |
| Widget-08 | ❌ |  |  |  |  | text: {{a.g}} |
| Widget-09 | ❌ |  |  |  |  | text: Your own launcher stays. Skye lives in one widget. |

## Board · Frame

| id | status | code | test | screenshot | note | prototype says |
|---|---|---|---|---|---|---|
| Frame-01 | ❌ |  |  |  |  | text: {{left}} |
| Frame-02 | ❌ |  |  |  |  | text: {{right}} |
| Frame-03 | ❌ |  |  |  |  | state: shown when: hasLeft |
| Frame-04 | ❌ |  |  |  |  | control: [link] {{leftAria}} — opens leftHref |
| Frame-05 | ❌ |  |  |  |  | state: shown when: hasRight |
| Frame-06 | ❌ |  |  |  |  | control: [link] {{rightAria}} — opens rightHref |
| Frame-07 | ❌ |  |  |  |  | state: shown when: hasApps |
| Frame-08 | ❌ |  |  |  |  | control: [link] Open all apps (swipe up) — opens appsHref |
