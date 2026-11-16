# One Skye: where every feature lives (2026-11-16)

Brian: "how will every feature be shown … but still make Skye seem like one wholesome and intelligent
system, not just different features". This map came from scanning the app's 265 Kotlin files (brain 115,
ai 36, sensors 29, notifications 19, launcher 14, watch 11, and more).

## The rule

**A feature never gets its own page. It gets a moment where Skye uses it.** Every feature reaches Brian
through one of five surfaces, and all five speak as Skye ("I moved…", "I see…", "You skipped…"):

| Surface | What it is | What feeds it |
|---|---|---|
| **1. The Ring** (HOME) | The one day: now, next, the day's arc, leave-by | DayPlan, DayTick, Schedule, ClassChanges, Travel, Gym, CourseworkDue, Sessions, StudyPlan, Holidays/ExamSeason, Places (where he is) |
| **2. What I changed** (HOME) | What Skye already did, with Undo and a FROM tag | Trust (act + undo), LifeActions (cap today, bed early), DayOptimizer, PlanMoves/TakenMoves, ClassChangeIntake, RoutineAlarms/ClockAlarms, ClassQuiet/ClassMode, CalendarWriter, Collisions |
| **3. Needs you** (HOME, max 2) | Only what Skye can't decide, each with its cost | Important, FollowThrough (skip → why → repercussion), Costs, Consequence, MessageIntake proposals, PeopleWaiting, MoneyAlerts (critical), CheckIns/Questions (only what sensors can't know) |
| **4. Tell Skye** (the bar) | One line in, a direct answer or an action out | Bar/BarMind, Direct, Answers, Commands, CaptureParser, LifeFacts, WorldNow, Weather, NewsBook, FilmBook |
| **5. Skye's Mind** (one page, replaces Body/Money/Week as destinations) | The evidence behind every line: what she sees, predicts, and has learned | see below |

Ambient (Skye acting on the world, no screen): alarms (AlarmService, LocalReminders), class quiet mode,
the watch face (WatchFaceRenderer), lock screen (LockFace), notifications (InterventionNotifier, NudgeNotifier),
morning brief (MorningBrief/TodayBrief), Nightly + WeeklyReview.

## Skye's Mind: the "why" page

Body, Money and Week stop being tabs you visit. They become sections of one page that a FROM tag opens
at the right spot. Each section is in Skye's voice and ends in what she will DO with it.

- **I see** (senses, live): sleep (SleepCard, BodySense, HealthConnect), steps and pulse (WatchFusion,
  PhoneSteps), money (Mpesa, Money, MoneyInsight), place (Geo, Places, PlaceNamer), phone time
  (ScreenTime, UsageWindow), messages read today (MessageReader, LabelBook).
- **I predict** (with her own hit rate): Forecasts, PlaceForecast, Predictor, PredictionLedger
  (accuracy shown, so trust is earned), DaySurprise ("today is unusual"), Rhythm.
- **I learned** (from what he did): Learner, OfferLearning, NudgeLearning, GymLearned, LessonBook,
  StudentHead, Interests, WeeklyHabits, Associations ("on days you sleep <6h you skip gym 80%").
- **Keeping you on track**: Coach, Costs, TaskProgress, the streak/rewards (TasksProgress), Gym week.

## Why this reads as ONE system

1. **One voice.** Every surface speaks in first person as Skye. No section headers named after data
   ("BODY", "MONEY"); headers are verbs: *What I changed*, *Needs you*, *I see*, *I predict*, *I learned*.
2. **Every line names its senses** (FROM BODY + PLAN). The point is visible: one brain, many senses.
3. **Skye acts first, asks second.** Recommendations become actions with Undo (Trust already does
   this). Only what she can't decide reaches Needs you.
4. **Cause → effect is always shown.** A money low changes the plan; the plan line says why.
5. **She shows her own accuracy.** "My leave-by guesses: 84% right this week." That is what makes an
   assistant feel intelligent rather than decorated.

## Build order (after Brian's go)

1. "What I changed" feed: one `SkyeLog` of Skye's own acts (Trust + LifeActions + DayOptimizer +
   PlanMoves + alarms + class quiet), each with FROM tags and an undo. HOME shows the last 3.
2. Rewrite HOME copy into Skye's first person; FROM tags on every line.
3. Skye's Mind page: merge BODY/MONEY/WEEK into I see / I predict / I learned; FROM tags deep-link.
4. PredictionLedger hit rates surfaced in I predict.
