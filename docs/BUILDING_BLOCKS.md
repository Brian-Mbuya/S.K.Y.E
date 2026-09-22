# Building blocks — what to combine to get to JARVIS (2026-09-22)

Brian asked what already exists — libraries, APIs, algorithms, papers,
repos — that we can use or combine instead of inventing, and that make
Jarvis smarter *without* an LLM. This is the shortlist, grouped by what it
buys us, with the ones worth doing next marked ★. Everything here is
deterministic or small-model; the big LLM still waits on the P4.

## Sense the world better (fills data gaps, cheaply)

- **★ Android Activity Recognition Transition API** (`com.google.android.gms.location`)
  — still / walking / running / in-vehicle, as transition events. Turns
  "he left home" from a place-log guess into a real signal, and sharpens
  travel-time learning. Free, low battery.
- **★ Android Geofencing API** — arrival/exit events for named places instead
  of the 15-minute poll. Better "leave for class" and battery. Replaces the
  polling in `PlaceResolver` for known spots.
- **Health Connect** (`androidx.health.connect`) — sleep, steps, heart rate
  from any app that writes it. If the Oraimo Watch Max 5 syncs to Health
  Connect, this is how we read sleep/HR *for real* instead of the screen-log
  proxy in `RhythmAnalytics`.
- **Nearby / BLE scan** — presence of known devices (his laptop, earbuds) as
  a "where/what" hint. We already log bluetooth on/off in `Sensors.extras`.

## Predict, not just react (the JARVIS "anticipates" gap)

- **★ Markov / n-gram place models** — next place from the transition table,
  scored prequentially. The server already has this shape in
  `app/learning/mobility.py`; wire the phone's place log into it.
- **Papers**: *NextPlace* (Scellato et al., 2011, periodicity-based next-place),
  *Far Out* (Sadilek & Krumm, 2012, long-range location prediction),
  *Eigenbehaviors* (Eagle & Pentland, 2009, daily-rhythm decomposition from
  the Reality Mining data — directly relevant to "learn his routine").
- **Departure hazard / survival analysis** — "will he leave in the next 15 min"
  as a hazard rate; the server stub is `leave_within_15m`. Simple, no LLM.
- **River** (already a server dependency) — online learning over one user's
  stream (pure Python, no service). The place/departure predictors live here;
  it stays shadow-only until it beats the base rate.
- **Anomaly detection: rolling median + MAD** — we already median for drain and
  spend; MAD (median absolute deviation) is the robust "unusual today" test.

## Understand text without a big model (triage, parsing)

- **★ Duckling** (Facebook, Haskell/​HTTP) — dates, times, amounts, durations,
  far more robustly than our regex in `CaptureParser`/`ClassChanges`. Run it
  on the Dell; the phone keeps its regex offline fallback.
- **spaCy / Rasa NLU** — intent + entities for message triage ("is this about
  a class, fees, results?"). Heavier; only if the rules stop scaling.
- **TensorFlow Lite / MediaPipe text classification** — a tiny on-device
  importance classifier for notifications, trained on his own labels later.

## Voice & presence (v4, once the GPU is in)

- **Vosk** — fully offline speech-to-text (Kaldi), runs on a phone.
- **Picovoice Porcupine** — offline wake word ("Jarvis").
- **Piper / Coqui TTS** — offline, natural text-to-speech for the reply.
- Together: wake word → Vosk → our deterministic engines (or the local LLM)
  → Piper. No cloud, which is the whole point.

## The watch as the body's second screen (Oraimo Max 5)

- **Wear OS Data Layer + Tiles/Complications** if it runs Wear OS; otherwise
  **Nordic Android-BLE-Library** to talk to its GATT services directly.
- Everything watch-specific stays behind `watch/WatchProvider` (already the
  seam) — `OraimoWatch` becomes a real BLE implementation, nothing else moves.
- Target actions (already listed in `WatchAction`): acknowledge, snooze, mark
  done, start/stop gym, next task, find phone, quick-log, heart-rate in.

## The brain, when the P4 arrives

- **llama.cpp / Ollama** (Ollama already on the Dell) with a small model
  (Qwen2.5, Phi-3.5) as the reasoning layer, reading `JarvisContext.toJson()`
  — the boundary already exists. The deterministic spine keeps scheduling,
  alarms, money, permissions and the event store; the model never touches
  those (see `docs/JARVIS_TARGET.md`).

## Patterns worth stealing (not dependencies)

- **Home Assistant** — its automation/trigger/condition/action model is the
  cleanest deterministic-rules design to borrow for our intervention engine.
- **Tasker / MacroDroid** — a catalogue of "what a phone can automate," useful
  as an idea list for new signals and actions.

## What we already stand on

Room · DataStore · WorkManager · AlarmManager (exact + full-screen) ·
Retrofit · FastAPI · Postgres + pgvector · River. The gaps above are
additions to this, not replacements.

## Do-next order (biggest smart-per-effort, no LLM)

1. **Geofencing + Activity Recognition** → real leave/arrive, better travel times.
2. **Wire the phone place log into the River next-place / departure model** → anticipation.
3. **Health Connect** → real sleep/HR (and the watch path).
4. **Duckling on the Dell** → sturdier parsing of messages and captures.
