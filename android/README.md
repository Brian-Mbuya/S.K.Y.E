# android/

The Jarvis Android app — Kotlin + Jetpack Compose, offline-first (Room as the
source of truth).

## Status: skeleton (M4b, increment 1)

A minimal app that should **compile and run**, to prove the toolchain before we
add features. It has:

- Gradle (Kotlin DSL + version catalog), Compose (Material 3), single activity.
- **Room** (one `outbox_events` entity) — proves the KSP/annotation plumbing.
- **Retrofit + kotlinx.serialization + OkHttp**, runtime-configurable base URL.
- **DataStore** settings (base URL + JWT).
- One screen: enter the backend URL and **Check connection** (hits `/health`).

Not here yet (next increments): the outbox sync (WorkManager + `SyncEngine`),
Chat / Reminders / Pending-Actions screens, and **FCM** (deliberately omitted —
it needs `google-services.json`, which would fail the build until Firebase is
set up).

## Open & run

> Building needs Android Studio + the Android SDK (none of that is on the dev box
> where this was written, so this code has **not been compiler-checked** — expect
> to iterate on the first sync).

1. Open **Android Studio** → *Open* → select this `android/` folder.
2. Let it **Gradle sync**. If prompted, allow it to download Gradle 8.9 and set
   up the wrapper. It will also create `local.properties` (your SDK path).
3. Start an emulator (Pixel, API 34+) or plug in a phone.
4. **Run** ▶. The app opens on the connection screen.
5. Make sure the backend is up (`docker compose … up -d`), then tap
   **Check connection**:
   - Emulator: base URL `http://10.0.2.2:8000` (the default) reaches your PC's
     `localhost:8000`.
   - Real phone: use the Dell's Tailscale/LAN IP, e.g. `http://100.x.y.z:8000`.

A green `OK — ok, v0.1.0` means the app talks to the backend.

## If the build complains

Paste the Gradle/compile error back and I'll fix it. The most likely culprits
are version-catalog mismatches (AGP / Kotlin / KSP / Compose BOM) — Android
Studio's suggested fixes are usually right.
