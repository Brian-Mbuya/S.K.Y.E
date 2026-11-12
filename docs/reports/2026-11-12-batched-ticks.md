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

Filled in after CI and the install.
