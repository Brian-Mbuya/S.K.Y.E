# 0005. On-device alarms are the notification mechanism; push is a supplement

Date: 2026-09-07
Status: accepted
Supersedes the delivery decision in `JARVIS_PLAN_V2.md` ("server-authoritative
APScheduler → FCM high-priority, on-device exact alarms only as secondary").

## Context

`JARVIS_PLAN_V2.md` chose server-authoritative FCM push, reasoning that Transsion
(Tecno) devices aggressively kill background work and therefore "never trust the
phone to be the scheduler". The reasoning about the device is correct. The
conclusion does not follow, because it trades a flaky component for a *less*
reliable one.

Non-negotiable N9 and `CLAUDE.md` non-negotiable #7 both say the opposite:
anything time-critical must have an on-device fallback and must never assume the
server is up.

The Phase 0 audit settled it empirically. The backend had been down for 27 hours
and the Android app has no `AlarmManager`, no notification channels, no
`POST_NOTIFICATIONS` permission, and no `BOOT_COMPLETED` receiver. During those
27 hours the phone could not have fired a single reminder. A class reminder that
depends on a desktop being powered on is not a reminder.

## Decision

**The device is the notification mechanism.**

1. `GET /v1/reminders/window?days=14` returns concrete reminder **instants**.
   Recurrence expansion is the server's job; the phone stores instants.
2. The window is persisted in Room. WorkManager syncs it periodically and on
   connectivity regain. Reminders fire from Room, never from a live request.
3. `AlarmManager` fires class-start and user-set exact reminders. WorkManager or
   inexact alarms handle everything else.
4. `BOOT_COMPLETED` and timezone-change receivers rebuild the whole alarm set
   from Room.
5. FCM may still push, but only as a supplement — a nudge that arrives when the
   server happens to be up. Nothing depends on it.

### Exact-alarm permission

- `SCHEDULE_EXACT_ALARM` / `USE_EXACT_ALARM` is **not** requested at launch.
- It is requested only when the user turns on precise class alarms, at that
  moment, with the reason visible.
- If denied, the app degrades to inexact alarms and keeps working. Denial is
  explained once, without nagging, and never blocks the app.
- `POST_NOTIFICATIONS` is likewise requested in context, not on first launch.

## Consequences

- Reminder correctness becomes a device concern: stale-alarm cancellation,
  exactly-one-replacement on snooze, and rebuild-on-boot all need tests. The
  spec §8 acceptance matrix is that test, run on the physical device.
- Server-side reminder state stays authoritative for *content*; the device is
  authoritative for *firing*.
- Battery optimisation on Transsion firmware may still delay inexact alarms.
  Exact alarms for class starts are the mitigation, which is why the permission
  is worth asking for at the right moment.

## Evidence

Phase 0 audit: `docker-server-1` `Exited (137) 27 hours ago`; the desktop
(`desktop-qprbui9`) is the only host and is routinely off.
`android/app/src/main/AndroidManifest.xml` before this change declared exactly
four permissions, none of them notification- or alarm-related.
