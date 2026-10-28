# Skye — 2026-10-28: P1 of the self-healing review — workload mode, settings on his word, autonomy levels

Written for ChatGPT's review. Follows `2026-10-28-self-healing-p0.md`. Build 0.2.local.526.

Brian's reply to the P1 plan, at 14:30: "hopefully none of that auto brightness stuff thats annoying". So brightness is
never automatic, and neither is any other phone setting until he asks for a rule.

## What changed

1. **PerfMode** (`brain/PerfMode.kt`, used in `SensorWorker.tick`). Fixed rules, no model, picked each tick from
   battery, charger, thermal status and whether he is using the phone: HOT (thermal moderate or worse) → LOW_BATTERY
   (≤ 20%, not charging) → CHARGING → INTERACTIVE (screen on, he is using it) → NORMAL. In HOT or LOW_BATTERY the
   optional work waits for a later tick: the strike news, Learner's six-hourly read, the Dell catch-up, Nightly and the
   news brief. Alarms, reminders, his writes, the self-check, the watch link and the plan run in every mode. Model jobs
   already wait on the same conditions in `cognition/Gate` (battery ≥ 30% or charging, not warm, hands off), which is
   unchanged. Nothing touches other apps or Android's thermal management.
2. **Typed phone settings on his word only** (`Command.Setting`, `control/PhoneSettings`, tool `setting`, DEVICE tier,
   audited by the executor): "brightness 30%", "set screen timeout to 2 minutes", "do not disturb on" / "turn off dnd".
   In range or not a setting at all (brightness 0–100, timeout 15 s–30 min, DND on/off); out of range falls through
   untouched. Each goes through Android's own API behind its grant: Modify system settings for brightness and timeout,
   Do Not Disturb access for DND. Without the grant, its page opens and Skye says so. A change is read back before
   "Done", and the before and after values go in the event log (`SettingChanged`). A named brightness switches the
   phone's auto mode off, or the phone would move it straight back. DND uses Priority, not total silence, so his
   alarms still ring. No rule, schedule or model sets any of these.
3. **ADR 0014, autonomy levels**: observe and learn, act within set rules, ask only when unsure, an explicit yes for high
   impact. Each level lists today's actions and where the code enforces it. Phone settings are "on his word only";
   moving any action to a level that asks less is his call, recorded there. Self-development stays NEVER.

## Checked

- 969 JVM tests, 0 failures. New tests: `CommandsTest` (the setting lines, ranges, JSON round trip, out of range
  refused) and `PhoneSettingsTest` (percent ↔ level).
- On his phone (0.2.local.526): typing "brightness 40%" shows the bar's "SKYE · SETTING — brightness 40%". I did
  not press Enter: changing his brightness is his to say. Charging at 18:05 → CHARGING mode, and the optional work
  ran (no "waits" line).
- P0 on the phone earlier (0.2.local.524): health record 17:32 ok, nothing unknown. Skye is on the battery-optimisation
  allowlist and in the EXEMPTED standby group.

## Not done

- The grants: Modify system settings and Do Not Disturb access are off until Brian turns them on. The first time he
  says one of these, its page opens.
- Connectivity diagnosis and Wi-Fi/Bluetooth panels from the review's table: not built.
- Measured 90 Hz frame times (step 9 of the redesign): still owed.
