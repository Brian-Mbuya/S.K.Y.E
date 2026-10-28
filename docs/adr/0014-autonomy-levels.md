# ADR 0014 — Autonomy levels: what Skye does by itself, what it asks, and who enforces it

Status: ACCEPTED (2026-10-28). Context: ChatGPT's review of self-healing, autonomy and system control, which Brian
pasted on 2026-10-28, and his rule from the same day: "none of that auto brightness stuff".

## Decision

Every action Skye can take is at one of four levels. The level is fixed in code, by the tool's spec and the executor,
never chosen by a model at run time. A broad "be autonomous" is not permission to guess a missing fact, go around an
Android grant, or move an action to a lower level.

| Level | What Skye does | Examples today | Where it is enforced |
| --- | --- | --- | --- |
| 1. Observe and learn | Records and learns, within his privacy switches, asking nothing | wake times from his mornings, places held 5 min, spending by hour, answers to offers | `Sensor` switches; `Boundary` for anything leaving the phone |
| 2. Act within set rules | Reversible upkeep and the rules he set, with no confirmation each time | worker reschedule, outbox drain, alarm re-arm, cache sweep (allowlist), watch relink, PerfMode holding back optional work, "no classes tomorrow" crossing classes off with Undo | `Watchdog` budget (3 tries an hour, backoff, verified next run); `PerfMode.allows`; the action's Undo |
| 3. Ask only when it is unsure | A question when the evidence can't decide and the answers lead to different acts | a new Wi-Fi place, a class change read off a chat at 0.6, a task read off a message (Keep / Not a task) | confidence gates in `MessageIntake` / `Consequence`; NEEDS YOU cards |
| 4. Explicit yes for high impact | His yes for that one act, every time | sending a message, deleting what he did not name, changing what goes to the Dell, a permission | the executor's `confirm` tools and their token; Rule of Two; RESTRICTED never runs |

**The phone's settings are level 4's cousin: on his word only.** Brightness, screen timeout and Do Not Disturb
(`Command.Setting`, `control/PhoneSettings`) run when he says them, through the executor (audited), each behind its
Android grant, read back before "done", before and after in the event log (`SettingChanged`). There is no rule, schedule
or model that sets them. A rule for one (say, DND in class) is a decision for him first, and brightness never gets one.

**What no level allows:** killing other apps, toggling Wi-Fi or Bluetooth directly (Android forbids it; the system
panel opens instead), changing the gates, the executor or this table by itself (self-development stays NEVER, ADR 0007/7F).

## Consequences

- A new action ships with its level in its `ToolSpec` (tier, confirm, audit) and a test that pins it.
- When the level is 2, the action has an Undo or is safe to repeat, and its result is checked, not assumed.
- Moving an action up a level (asking less) is a change Brian approves in the thread, recorded here.
