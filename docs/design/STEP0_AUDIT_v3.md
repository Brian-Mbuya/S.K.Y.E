# Step 0 audit, v3 prototype parity (no code)

Date: 2026-11-24. Base: branch `claude/skye-final-design` at build 701 (PR #48). Written before `skye-prototype-v3.zip`
reached the Dell, so it follows the spec's §6 list. Each line moves into the matching `PROTOTYPE_GAP.md` row as its
"app does now" note once the zip is committed.

Legend: **HAVE** works as asked · **PART** a piece exists · **NEW** nothing yet · **CONFLICT** contradicts an earlier rule of Brian's (needs his call).

## Trust (P0)
| Row | App does now | Backend can deliver? |
|---|---|---|
| T1 one deadline formatter | **PART.** Home ("due tomorrow · Wednesday 19:00") reads a *reminder's* title; Tasks ("due Thu · in 3 days") reads `CourseworkBook`. Two sources, two formatters: the 23 Nov bug is real. | Yes. One `DueLabel.of(deadline, now)` fed by `CourseworkBook` + the reminder rows that belong to it. |
| T2 silent-source watchdog | **PART.** `brain/Watchdog` + `SelfHealing` check worker, notifications, location, usage, Health Connect, Dell. No per-source `lastEventAt` + "usual gap"; the 19–23 Nov M-Pesa silence went unsaid. No `requestRebind`. No TECNO battery step in Welcome. "as of Thu 19" exists only on Money's balance (build 701). | Yes, all on the phone. |
| T3 MoneySetup (period, budget, target) | **PART.** Budgets are daily 150 / weekly 1,000 in `SensorStore`, set in the old Settings sheet. No period choice, quick picks, or suggest-after-4-periods. Safe-to-spend formula differs. | Yes. Needs a DataStore schema for period/budget/set-asides; the formula is pure code with tests. |
| T4 "Loan", never "Fuliza" | **PART.** Fuliza is parsed (`Mpesa.kt`) and treated as not spending; UI still says "Fuliza" in places. Other loans (M-Shwari loan, KCB M-Pesa, digital lenders) are **not** parsed. No single rule table with sample messages. | Yes for M-Shwari/KCB (their SMS-notification formats are known); digital lenders vary, so rules ship with samples and grow. |
| T5 run-out warning, cap, private lock note | **PART.** `Money.runway` + "Money runs out Tuesday at this pace" intervention exist. No CAP AT n/DAY action + Undo, no cap-crossed notification, no "left until Friday" pre-loan warning. | Yes. |
| T6 savings | **PART.** M-Shwari deposits are not spending. Lock Savings, Ziidi, KCB, bank deposits not detected; no "Saved +X"; no ask-once for unknown paybills. | Yes, notification-based. |
| T7 transfers ask once per person | **NEW / CONFLICT.** Today a send counts by Brian's fixed rule (>KSh 100, or 3+ to one person in 7 days). v3 says "unknown until answered". Needs his word on which rule wins (or: rule decides until he answers, then his answer wins). | Yes. |

## Global
| Row | App does now |
|---|---|
| G1 frame in insets | **HAVE** (status/gesture bars respected, scaled to window). |
| G2 no "…" | **PART.** Several `TextOverflow.Ellipsis` remain (ring centre, payee names, drawer labels). |
| G3 uppercase only mono labels | **PART.** Payees from M-Pesa arrive in CAPS ("WESTVIEW CHICKEN HUB"); needs Title Case. Courseworkline footer is caps. |
| G4 font scale / widths tests | **NEW.** Text size setting exists (4 steps); no WindowSizeClass, no scale/width tests. |
| G5 no tile behind 3rd-party icons | **CONFLICT with build 701**: drawer and dock draw a tile behind real icons. Remove. |
| G6 never say a thing twice | **PART.** Home ring centre + calm line both say the next item. |
| G7 one Skye card, source + why | **PART.** Home shows one; Body/Money/Tasks can each show a tip plus a card. |

## Home
| H1 place + P4 chips | **NEW** on screen; data exists (`ctx.place`, `P4State`). |
|---|---|
| H2 ring, callouts, leave time | **PART.** Ring, callouts, cycling centre built. "Leave 12:48 · 12 min walk · rain" not shown though `ScheduleEngine.leaveAt` + travel medians + weather exist. |
| H3 three batched briefs a day | **CONFLICT.** Brian removed morning/weekly briefs on 20 Nov ("i never use those"). v3 asks for midday/after-class/evening briefs composed in code. Needs his call. |
| H4 resolve cards on Home (PICK ONE inline, CAP, ×/› next) | **PART.** NEEDS YOU card with one action + ×. No inline clash pick (and no calendar decline), no › to next. |
| H5 UP NEXT when calm | **PART.** One calm line; no class/gym/next-money list. |
| H6 Tell bar, 5-app dock real icons, first-week | **HAVE** (dock tiles to remove, see G5). |

## Tasks
| K1 timeline now/next, gaps, clash | **PART.** Rows + chips + free suggestion + clash card; no true timeline with gap rows. |
|---|---|
| K2 week load bars | **HAVE** (classes only; tasks/events not counted in the bar). |
| K3 plan card with learned hours, ADD BOTH → calendar, Undo | **PART.** Plan card shows a recommendation; blocks from `StudyPlan`, durations not learned from his past sessions; no Undo. |
| K4 did-yesterday check-in | **PART.** `CheckIns` exists for due tasks; not for study blocks, answers don't feed pace. |
| K5 coursework rows, no caps footer | **PART.** Rows exist; caps footer present. |

## Money
| M1 NEXT MONEY · FRI, equal toggle | **PART.** Toggle built; no "next money" (needs income pattern from received payments — feasible). |
|---|---|
| M2 hero target, explanation, M-Pesa · Loan · Saved | **PART.** No target, no Saved. |
| M3 "This week x of y ✎" + runs out | **PART.** Shows month; no edit link. |
| M4 7-day bars + target line, future dashed | **PART.** Month bars; no target line. |
| M5 coming up & savings | **PART.** Fuliza only. Data bundle "you usually buy Monday" not detected. |
| M6 asked-once question, WHO YOU PAY, day groups | **PART.** Day groups built; others new. |
| M7 one tip, SET ASIDE → Undo; MoneyOff incl. cash link | **NEW** set-aside; MoneyOff built without the cash link (no cash entry exists). |

## Body
| B1 watch status line | **HAVE** (wording differs). |
|---|---|
| B2 verdict, 3 rings SLEEP/MOVE/TRAIN, heart as text | **PART.** Third ring is HEART when no gym; goals text differs. |
| B3 last night bar, usual marker, "Phone until" | **PART.** Bar built; usual-bedtime marker uses tonight's plan; "Phone until" not shown (screen-off time is known). |
| B4 7 days, tap a day, dashed empty | **PART.** Tap works; empty days blank, not dashed. |
| B5 gym card always, nudge MOVE→UNDO, ticks → TRAIN | **PART.** Card only on gym days with exercises; no "Skipped twice · Move to Sat" nudge (skip counts exist in `GymSession`). |

## Drawer, Tell Skye, Lock screen, Settings/Welcome/Widget
| D1 full-screen frameless, top handle | **PART.** Built inside the frame with a close button. |
|---|---|
| D2 4×6, 3×5 large, 5 cols wide | **PART.** 4 columns, rows by height; no large-text or wide variants. |
| D3 dots + search at bottom, no ‹ › | **NEW** (search is on top, arrows present). |
| S1 moves, not going, cash, errands by place | **PART.** Moves, not-going, errands-by-place with geofences **HAVE**; cash spends **NEW**. |
| S2 SKYE WILL → CONFIRM → Undo | **PART.** No Undo after confirm. |
| L1 ≤3 notifications, class chip, time-sensitive only for leave-now, private money | **PART.** Class mode holds alerts; channels exist; no "1 more held" line, no private money note, action labels differ. |
| L2 title<30, text<40, ≤3 actions, per-channel stop | **PART.** Not enforced; "stop this" exists server-side only. |
| X1 Settings / Welcome / Widget as drawn | **PART.** Settings lacks Devices (watch+P4 status) and delete-with-confirm (no wipe exists); Welcome built; Widget not the drawn ring layout. |

## Undrawn states
U1 no-gym line **NEW** · U2 phone-only Body **PART** · U3 money learning **NEW** · U4 over budget shows 0 + how much over **PART** · U5 bedtime nudge only before an early class **PART** (`Coach` exists, not gated) · U6 empty states **PART**.

## Conflicts that need Brian's call before Step A
1. **Rule 5 vs what Skye has:** Skye uses an Accessibility service (`control/HandsService`: "tap send", "reply to Kevin") and installs its own updates (`updates/`). v3 says neither (Play Store policy). Remove both?
2. **H3 briefs** vs his 20 Nov "no morning briefs".
3. **T7 transfers**: his fixed send rule vs ask-once per person.
4. **G5 tiles**: build 701's dock/drawer tiles must go (fine, just noting it reverses his 23 Nov ask's look).

## Can the backend deliver?
Everything except two things is phone-side code on data Skye already collects (ledger, calendar, Health Connect, watch,
usage, place, coursework). The two that need new inputs: **cash spends** (a new ledger row type from Tell Skye) and
**other loans / savings / income** (new notification rules, needs a handful of his real message formats as samples,
kept out of git). No Dell change is required for v3.
