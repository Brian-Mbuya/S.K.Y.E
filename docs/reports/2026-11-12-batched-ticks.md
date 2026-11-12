# Battery, step one: background asks for a run are batched (12 Nov 2026) 🔋

Written for ChatGPT's review. Branch `integration-2026-11-12`. First piece of milestone 1 ("present").

## The measurement that asked for it

`dumpsys batterystats --charged` on build 626/628, 08:35 → 18:33: the phone used 4,994 of 5,096 mAh. Skye took
**2 h 23 min of CPU**, second only to Instagram, and her worker ran **460 times: once every 78 seconds.** Each run
rebuilds the whole day (`ContextEngine`) and may read chat lines with the 2.6 GB model.

## Cause

`SensorWorker.enqueue` (an expedited one-shot) was called for every chat notification that arrived
(`JarvisNotificationListener`), every unlock with a fix older than two minutes (`WatchLinkService`), and every
change between still and moving (`MotionReceiver`). None of those needs the day rebuilt that second.

## Change

- `sensors/TickBatch` (new, pure): a non-urgent run waits at least 2 minutes, and no sooner than 5 minutes after
  the last run.
- `SensorWorker.enqueueSoon` (new): one delayed, unique, non-expedited run (`KEEP`), so everything that asks in
  the meantime shares it.
- The three call sites above now use it. An M-Pesa message still asks for a run at once.

**Unchanged, still immediate:** exact alarms (leave-by, bedtime, gym), geofences and their dwell check, a chat
line that `MessageIntake` read as something that matters (it asks for its own run), everything he taps, HOME
opening after five quiet minutes, and the 15-minute periodic run.

## What it costs him

A plain chat notification, an unlock, or starting to walk now shows up in her view of the day up to 5 minutes
later instead of within seconds. On 4 Nov he asked for place changes to be noticed faster; fences still fire at
once, but a place she only learns from a Wi-Fi print on unlock will be slower. That is the trade to watch.

## Tests

- `TickBatchTest` (4): the quiet after a run; the two-minute wait; an unknown or backwards clock; a message a
  minute for ten hours gives 100–120 runs, not 600.
- Local, JVM in UTC: assemble, full unit suite, device-test compile: ✅ BUILD SUCCESSFUL.
- There is no automated test that the three receivers call `enqueueSoon`; that is read from the diff.

## Expected, to be measured on the phone

From 46 runs an hour to at most 12 from background noise, plus the real events. The proof is the same
`batterystats` read after a day on this build: the job count and Skye's CPU time. **Not measured yet.**

## Still to do in milestone 1

The sieve in front of the model (rules → small classifier → Gemma), Health Connect, closing stale alert rows,
voice removal, and the Dell starting without a login.

## Results

- CI run 43287225338 at 5c50b5f: ✅ server and android green.
- **0.2.local.631** (code 1507389) installed over 628 at 22:19 EAT. Launcher role kept; reminder list identical.
- **Measured on the phone, 22:20 → 23:00** (`logcat`, WorkManager results for `SensorWorker`): **13 runs in 40
  minutes, about 20 an hour.** The day's average on 626/628 was 46 an hour. That is 58% fewer.
- Shape of the 13: one roughly every 5 minutes (the batch working), plus a burst of five inside 46 seconds at
  22:34. The burst is the immediate path, most likely him opening HOME or tapping something; reruns stack there.

**What this does not prove:** one 40-minute window, late evening, on the charger. It says nothing yet about CPU
time or milliamp-hours. The real test is `batterystats` after a full day off the charger: the job count (was 460
in ten hours) and Skye's CPU time (was 2 h 23 min).

**Next, from the burst:** five full runs in 46 seconds is still waste. A floor of one run per 30 seconds on the
immediate path, alarms excepted, is the follow-up.
